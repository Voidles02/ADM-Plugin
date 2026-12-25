package com.tecnor.adm

import com.tecnor.adm.api.AuditSink
import com.tecnor.adm.api.EnderChestProviderRegistry
import com.tecnor.adm.api.Storage
import com.tecnor.adm.audit.AuditLogService
import com.tecnor.adm.audit.DatabaseAuditSink
import com.tecnor.adm.audit.FileAuditSink
import com.tecnor.adm.command.AdminService
import com.tecnor.adm.core.CoreListener
import com.tecnor.adm.core.HierarchyService
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.core.SchedulerHelper
import com.tecnor.adm.hud.HudManager
import com.tecnor.adm.integration.GrimCompatibility
import com.tecnor.adm.integration.LuckPermsIntegration
import com.tecnor.adm.integration.LuckPermsRoleSetup
import com.tecnor.adm.integration.QuizyCombatLogCompatibility
import com.tecnor.adm.integration.WorldGuardCompatibility
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CoreModule
import com.tecnor.adm.module.FeatureModule
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.module.ModuleStatus
import com.tecnor.adm.punishment.PunishmentEnforcement
import com.tecnor.adm.punishment.PunishmentService
import com.tecnor.adm.punishment.Punishments
import com.tecnor.adm.service.ChatService
import com.tecnor.adm.service.CombatLogService
import com.tecnor.adm.service.AnticheatService
import com.tecnor.adm.service.InformationService
import com.tecnor.adm.service.InventoryToolsService
import com.tecnor.adm.service.PlayerToolsService
import com.tecnor.adm.service.ReportsService
import com.tecnor.adm.service.StaffCommunicationsService
import com.tecnor.adm.service.TeleportService
import com.tecnor.adm.service.TpaService
import com.tecnor.adm.service.VanishService
import com.tecnor.adm.service.WorldControlService
import com.tecnor.adm.settings.ConfigService
import com.tecnor.adm.settings.SettingsLoader
import com.tecnor.adm.staff.StaffToolsService
import com.tecnor.adm.storage.LoginRecorder
import com.tecnor.adm.storage.EmbeddedStorage
import net.luckperms.api.LuckPermsProvider
import org.bukkit.event.HandlerList
import org.bukkit.plugin.ServicePriority
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.logging.Level

/**
 * ADM entry point. Lifecycle fields are server-thread confined.
 * Workers share only the thread-safe services and immutable snapshots documented in their classes.
 *
 * @author voidles02
 */
class ADMPlugin : JavaPlugin() {
    private var supportedServer = false
    private lateinit var executor: ExecutorService
    private lateinit var settings: ConfigService
    private lateinit var moduleManager: ModuleManager
    private lateinit var adminService: AdminService
    private lateinit var permissions: PermissionService
    private lateinit var hierarchy: HierarchyService
    private lateinit var enderChestProviders: EnderChestProviderRegistry
    private lateinit var storage: EmbeddedStorage
    private lateinit var audit: DatabaseAuditSink
    private lateinit var grimCompatibility: GrimCompatibility
    private var punishmentSync: com.tecnor.adm.punishment.PunishmentSync? = null

    override fun onEnable() {
        val folia = runCatching { Class.forName("io.papermc.paper.threadedregions.RegionizedServer"); true }.getOrDefault(false)
        val minecraft = server.minecraftVersion
        if (folia || !minecraft.startsWith("1.21.") || (minecraft.substringAfterLast('.').toIntOrNull() ?: 0) < 4) {
            logger.severe("ADM requires Paper 1.21.4–1.21.x; Spigot, Folia and other versions are unsupported. Disabling ADM.")
            server.pluginManager.disablePlugin(this)
            return
        }
        supportedServer = true
        val directory = dataFolder.toPath()
        val initial = try {
            com.tecnor.adm.settings.ConfigMigration.migrateAll(directory, logger)
            reloadConfig()
            SettingsLoader.load(directory)
        } catch (exception: Exception) {
            logger.severe("ADM startup settings are invalid (${exception.javaClass.simpleName}); using built-in defaults. Fix the YAML and use /adm reload. Values are omitted to protect secrets.")
            SettingsLoader.defaults()
        }

        settings = ConfigService(directory, initial, logger)
        moduleManager = ModuleManager(logger)
        val messages = MessageService(settings, logger)
        executor = java.util.concurrent.ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            java.util.concurrent.ArrayBlockingQueue(64), { runnable -> Thread(runnable, "ADM-io").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.AbortPolicy())
        adminService = AdminService(this, Stage0Identity.VERSION, settings, moduleManager, messages, executor)
        permissions = PermissionService(settings)
        hierarchy = HierarchyService()
        storage = EmbeddedStorage(this)
        if (initial.value("tab-complete.offline-names") == true) storage.submit { db ->
            db.prepareStatement("SELECT name FROM players ORDER BY last_login DESC LIMIT 50").use { statement ->
                statement.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
            }
        }.thenAccept { com.tecnor.adm.core.OfflineNames.names = it }
        server.servicesManager.register(Storage::class.java, storage, this, ServicePriority.Normal)
        server.pluginManager.registerEvents(LoginRecorder(storage, settings, hierarchy), this)
        adminService.setStorage(storage)
        val fileAudit = FileAuditSink(directory.resolve("audit"), logger, initial)
        audit = DatabaseAuditSink(storage, settings, fileAudit, this)
        server.servicesManager.register(AuditSink::class.java, audit, this, ServicePriority.Normal)
        grimCompatibility = GrimCompatibility(this)
        server.pluginManager.registerEvents(grimCompatibility, this)
        grimCompatibility.enable()
        val quizyCompatibility = QuizyCombatLogCompatibility(this) {
            buildList {
                add(initial.commands().name())
                addAll(initial.commands().aliases())
                add("ADM-Console")
                moduleManager.features().forEach { feature ->
                    feature.service.commands.forEach { command ->
                        add(command.name)
                        addAll(command.aliases)
                    }
                }
            }
        }
        server.pluginManager.registerEvents(quizyCompatibility, this)
        val scheduler = SchedulerHelper(this)
        if (server.pluginManager.isPluginEnabled("AuthMe")) runCatching { com.tecnor.adm.integration.AuthMeHook(this) }
            .onFailure { logger.warning("AuthMe integration unavailable; staff auto-recovery is withheld until the AuthMe API is available"); com.tecnor.adm.integration.AuthGate.authenticated = { false } }
        if (server.pluginManager.isPluginEnabled("LuckPerms")) {
            try {
                val provider = LuckPermsIntegration(this, scheduler)
                hierarchy.provider = provider
                LuckPermsRoleSetup(LuckPermsProvider.get(), logger).setup()
                for (player in server.onlinePlayers) provider.refresh(player.uniqueId)
            } catch (failure: Throwable) {
                hierarchy.provider?.close()
                hierarchy.provider = null
                logger.log(Level.WARNING, "LuckPerms integration unavailable; using ADM tier markers.", failure)
            }
        }
        val worldGuard = if (server.pluginManager.isPluginEnabled("WorldGuard")) {
            runCatching { WorldGuardCompatibility(this) }.onFailure {
                logger.log(Level.WARNING, "WorldGuard integration unavailable; relying on Bukkit teleport events.", it)
            }.getOrNull()
        } else null
        if (hierarchy.provider == null && server.pluginManager.isPluginEnabled("Vault")) runCatching {
            hierarchy.provider = com.tecnor.adm.integration.VaultRankProvider(this, settings)
        }.onFailure { logger.warning("Vault fallback unavailable; using ADM tier markers") }
        if (initial.modules().getOrDefault("vanish", true)) {
            val overlaps = listOf("SuperVanish", "PremiumVanish", "Essentials").filter(server.pluginManager::isPluginEnabled)
            if (overlaps.isNotEmpty()) logger.warning("Vanish overlap detected: ${overlaps.joinToString()}. Disable one vanish system to avoid conflicting visibility.")
        }
        server.pluginManager.registerEvents(CoreListener(this, permissions, hierarchy), this)
        moduleManager.register(CoreModule(this, initial.commands(), moduleManager, adminService, messages))
        val playerTools = PlayerToolsService(this, moduleManager, permissions, hierarchy)
        moduleManager.register(FeatureModule(this, moduleManager, messages, playerTools))
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            TeleportService(this, moduleManager, permissions, messages, scheduler, worldGuard)))
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            TpaService(this, moduleManager, permissions, settings, messages, scheduler, worldGuard, executor)))
        val information = InformationService(this, moduleManager, permissions, settings)
        moduleManager.register(FeatureModule(this, moduleManager, messages, information))
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            AnticheatService(this, moduleManager, permissions, grimCompatibility)))
        moduleManager.register(FeatureModule(this, moduleManager, messages, ChatService(this, moduleManager, permissions, settings, messages, hierarchy)))
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            CombatLogService(this, moduleManager, permissions, settings, messages)))
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            WorldControlService(this, moduleManager, permissions, messages)))
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            com.tecnor.adm.service.GriefLogService(this, moduleManager, permissions, storage, messages, audit)))
        enderChestProviders = EnderChestProviderRegistry()
        val inventories = InventoryToolsService(this, moduleManager, permissions, messages, enderChestProviders, executor, hierarchy)
        moduleManager.register(FeatureModule(this, moduleManager, messages, inventories))
        val vanish = VanishService(this, moduleManager, permissions, settings, messages)
        moduleManager.register(FeatureModule(this, moduleManager, messages, vanish))
        val punishments = Punishments(storage)
        val screens = com.tecnor.adm.service.ScreenService(this, moduleManager, permissions, settings, messages, storage.serverId)
        moduleManager.register(FeatureModule(this, moduleManager, messages, screens))
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            com.tecnor.adm.service.ImportService(this, moduleManager, permissions, settings, messages, punishments)))
        punishmentSync = com.tecnor.adm.punishment.PunishmentSync(this, storage, punishments, messages, screens).also { it.start() }
        punishments.changeNotifier = { scheduler.main(Runnable { punishmentSync?.signal() }) }
        if (initial.modules().getOrDefault("punishments", true)) {
            server.pluginManager.registerEvents(PunishmentEnforcement(punishments, settings, messages, screens), this)
        }
        val punishmentService = PunishmentService(this, moduleManager, permissions, hierarchy, settings, messages, punishments)
        val support = com.tecnor.adm.service.SupportService(this, moduleManager, permissions, settings, storage, messages, executor, punishmentService)
        moduleManager.register(FeatureModule(this, moduleManager, messages, support))
        adminService.helpHandler = { support.execute(it, "help", "") }
        moduleManager.register(FeatureModule(this, moduleManager, messages, com.tecnor.adm.service.UpdateService(this, moduleManager, permissions, settings, messages)))
        moduleManager.register(FeatureModule(this, moduleManager, messages, punishmentService))
        val webhooks = com.tecnor.adm.service.WebhookService(this, moduleManager, permissions, settings)
        audit.observer = webhooks::enqueue
        moduleManager.register(FeatureModule(this, moduleManager, messages, webhooks))
        moduleManager.register(FeatureModule(this, moduleManager, messages, com.tecnor.adm.service.BanListService(this, moduleManager, permissions, storage, messages)))
        moduleManager.register(FeatureModule(this, moduleManager, messages, com.tecnor.adm.service.AppealsService(this, moduleManager, permissions, messages, punishments, punishmentService)))
        moduleManager.register(FeatureModule(this, moduleManager, messages, com.tecnor.adm.service.PrivateMessageService(this, moduleManager, permissions, settings, messages, punishments)))
        moduleManager.register(FeatureModule(this, moduleManager, messages, com.tecnor.adm.service.ChatFilterService(this, moduleManager, permissions, settings, messages, hierarchy, punishmentService)))
        if (server.pluginManager.isPluginEnabled("PlaceholderAPI")) runCatching {
            moduleManager.register(FeatureModule(this, moduleManager, messages,
                com.tecnor.adm.integration.CachedPlaceholders(this, moduleManager, permissions, punishments, vanish)))
        }.onFailure { logger.warning("PlaceholderAPI integration unavailable; ADM will continue without placeholders") }
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            StaffCommunicationsService(this, moduleManager, permissions, settings, messages, hierarchy)))
        moduleManager.register(FeatureModule(this, moduleManager, messages,
            StaffToolsService(this, moduleManager, permissions, settings, messages, hierarchy, storage, vanish, inventories, information, playerTools)))
        moduleManager.register(FeatureModule(this, moduleManager, messages, ReportsService(this, moduleManager, permissions, storage, settings, messages)))
        val auditLog = AuditLogService(this, moduleManager, permissions, storage, settings, messages)
        moduleManager.register(FeatureModule(this, moduleManager, messages, auditLog))
        adminService.setAuditLog(auditLog)
        val hud = HudManager(this, moduleManager, messages, storage, adminService, enderChestProviders)
        moduleManager.register(FeatureModule(this, moduleManager, messages, hud))
        moduleManager.enableConfigured(initial)
        hud.registry.register(this, "banlist") { com.tecnor.adm.hud.BanListScreen() }
        hud.registry.register(this, "appeals") { com.tecnor.adm.hud.AppealsScreen() }
        quizyCompatibility.enable()
        logStartupSummary()
        storage.ready.thenAccept { available -> scheduler.main(Runnable {
            if (!available) {
                for (module in listOf("punishments", "staff-tools", "reports", "audit", "grief-log")) {
                    if (moduleManager.isEnabled(module)) moduleManager.fail(module, IllegalStateException("Embedded database connection unavailable: ${storage.health.lastError}"))
                }
            }
        }) }
    }

    private fun logStartupSummary() {
        val statuses = moduleManager.statuses().values
        val enabled = statuses.count { it == ModuleStatus.ENABLED }
        val disabled = statuses.count { it == ModuleStatus.DISABLED }
        val failed = statuses.count { it == ModuleStatus.FAILED }
        val barWidth = 16
        val filled = if (statuses.isEmpty()) 0 else enabled * barWidth / statuses.size
        val moduleBar = "█".repeat(filled) + "░".repeat(barWidth - filled)
        val version = pluginMeta.version.takeUnless { it.isBlank() || it.contains('$') }
            ?: javaClass.getPackage()?.implementationVersion
            ?: Stage0Identity.VERSION
        val minecraftVersion = server.minecraftVersion
        val players = "${server.onlinePlayers.size}/${server.maxPlayers}"
        val optionalPlugins = listOf(
            "voicechat" to "Voice Chat",
            "BetterTeams" to "BetterTeams",
            "BetterStasis" to "BetterStasis",
            "FakeSeed" to "FakeSeed"
        ).filter { (pluginName, _) -> server.pluginManager.isPluginEnabled(pluginName) }
            .joinToString("  ·  ") { (_, displayName) -> displayName }
        val bannerRows = listOf(
            "  VERSION   $version",
            "  SERVER    Minecraft $minecraftVersion  ·  Java ${Runtime.version().feature()}",
            "  MODULES   [$moduleBar]  $enabled/${statuses.size} enabled",
            "  HEALTH    $failed failed  ·  $disabled disabled",
            "  PLAYERS   $players online",
            "  STORAGE   ${storage.backend}  ·  ${storage.health.state}  ·  pending ${storage.pendingTasks}",
            "  ID        ${storage.serverId}  ·  sync lag ${storage.syncLagMs}ms",
            "  MEMORY    ${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1_048_576} MiB used / ${Runtime.getRuntime().maxMemory() / 1_048_576} MiB max (whole JVM)",
            "  OPTIONAL  ${optionalPlugins.ifEmpty { "No optional integrations detected" }}"
        )
        val contentWidth = maxOf(64, bannerRows.maxOf { it.length })
        val border = "─".repeat(contentWidth)
        fun row(text: String) = "│${text.padEnd(contentWidth)}│"
        fun centered(text: String): String {
            val value = text.take(contentWidth)
            val left = (contentWidth - value.length) / 2
            return " ".repeat(left) + value + " ".repeat(contentWidth - left - value.length)
        }

        logger.info("╭$border╮")
        logger.info(row(centered("ADM  ·  ADVANCED ADMIN MANAGEMENT")))
        logger.info("├$border┤")
        bannerRows.forEach { logger.info(row(it)) }
        logger.info("╰$border╯")
    }

    override fun onDisable() {
        if (!supportedServer) return
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        if (::adminService.isInitialized) adminService.stop()
        punishmentSync?.close()
        if (::moduleManager.isInitialized) moduleManager.disableAll()
        if (::storage.isInitialized) {
            storage.closeWithin(TimeUnit.NANOSECONDS.toMillis((deadline - System.nanoTime()).coerceAtLeast(0)))
            server.servicesManager.unregister(storage)
        }
        if (::audit.isInitialized) {
            server.servicesManager.unregister(audit)
            audit.closeWithin(TimeUnit.NANOSECONDS.toMillis((deadline - System.nanoTime()).coerceAtLeast(0)))
        }
        if (::grimCompatibility.isInitialized) grimCompatibility.close()
        HandlerList.unregisterAll(this)
        server.scheduler.cancelTasks(this)
        if (::hierarchy.isInitialized) hierarchy.provider?.close()
        com.tecnor.adm.integration.AuthGate.close()
        if (::permissions.isInitialized) permissions.clear()
        com.tecnor.adm.core.OfflineNames.names = emptyList()
        if (::executor.isInitialized) {
            executor.shutdown()
            try {
                if (!executor.awaitTermination((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)) {
                    executor.shutdownNow()
                    logger.warning("ADM executor did not stop within the five-second shutdown budget.")
                }
            } catch (_: InterruptedException) {
                executor.shutdownNow()
                Thread.currentThread().interrupt()
            }
        }
    }

    fun settings() = settings
    fun modules() = moduleManager
    fun luckPermsHooked() = ::hierarchy.isInitialized && hierarchy.provider?.javaClass?.simpleName == "LuckPermsIntegration"
}
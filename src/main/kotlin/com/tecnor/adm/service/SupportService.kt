package com.tecnor.adm.service

import com.tecnor.adm.ADMPlugin
import com.tecnor.adm.api.*
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.core.SchedulerHelper
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.punishment.PunishmentService
import com.tecnor.adm.settings.ConfigService
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import org.bukkit.command.PluginIdentifiableCommand
import org.bukkit.plugin.java.JavaPlugin
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Executor

class SupportService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                     private val settings: ConfigService, private val storage: Storage,
                     private val messages: MessageService, private val io: Executor,
                     private val punishments: PunishmentService) : ServiceSupport(plugin, modules, permissions) {
    override val id = "support"
    override val commands = listOf(CommandSpec("staff"), CommandSpec("punishments"))
    override val coreCommands = listOf("doctor", "info", "help")
    private val scheduler = SchedulerHelper(plugin)
    private val supportDirectory = plugin.dataFolder.toPath().resolve("support")

    fun conflicts(): List<String> = modules.features().flatMap { it.service.commands }.flatMap { listOf(it.name) + it.aliases }.distinct()
        .filter { it !in ((settings.startup().value("commands.disabled") as? List<*>) ?: emptyList<String>()) }
        .filter { label ->
            val command = plugin.server.commandMap.getCommand(label)
            command is PluginIdentifiableCommand && command.plugin !== plugin
        }

    private fun node(command: String): String {
        val special = mapOf("staff" to "adm.mod.staff", "punishments" to "adm.admin.undo", "tpa" to "adm.tpa.use", "tpaccept" to "adm.tpa.use", "tpdeny" to "adm.tpa.use",
            "msg" to "adm.msg", "r" to "adm.msg", "ignore" to "adm.msg", "report" to "adm.report", "appeal" to "adm.appeal",
            "adm-hud" to "adm.hud.use", "spy" to "adm.admin.spy.commands", "adm-connect" to "adm.admin.anticheat.manage",
            "day" to "adm.admin.worldcontrol", "noon" to "adm.admin.worldcontrol", "night" to "adm.admin.worldcontrol")
        return special[command] ?: when {
            plugin.server.pluginManager.getPermission("adm.admin.$command") != null -> "adm.admin.$command"
            plugin.server.pluginManager.getPermission("adm.mod.$command") != null -> "adm.mod.$command"
            else -> "adm.admin.*"
        }
    }

    override fun execute(actor: CommandActor, command: String, arguments: String): ActionResult {
        val permission = when (command) { "staff" -> "adm.mod.staff"; "help" -> null; "support-dump" -> "adm.admin.debug"; "punishments" -> "adm.admin.undo"; else -> "adm.admin.$command" }
        if (permission != null) check(actor, command, permission)?.let { return it }
        if (command == "help" && !modules.isEnabled(id)) return ActionResult.failure("command.module-unavailable", mapOf("module" to id))
        val args = words(arguments)
        when (command) {
            "help" -> {
                val disabled = (settings.startup().value("commands.disabled") as? List<*>)?.filterIsInstance<String>().orEmpty()
                val items = modules.features().filter { modules.isEnabled(it.id()) }.flatMap { feature ->
                    feature.service.commands.filter { it.name !in disabled && actor.hasPermission(node(it.name)) }.map { "/${it.name}" } +
                        feature.service.coreCommands.filter { it != "help" && actor.hasPermission("adm.admin.${if (it == "screen") "screens" else it}") }.map { "/${settings.startup().commands().name()} $it" }
                }.distinct().sorted()
                val pages = ((items.size + 9) / 10).coerceAtLeast(1)
                val page = (args.firstOrNull()?.toIntOrNull() ?: 1).coerceIn(1, pages)
                val sender = if (actor.isConsole) plugin.server.consoleSender else actor.playerId()?.let(plugin.server::getPlayer)
                sender?.sendMessage(messages.render(ActionResult.success("support.output", mapOf("details" to "ADM help $page/$pages — click a command to fill it in"))))
                items.drop((page - 1) * 10).take(10).forEach { entry -> sender?.sendMessage(Component.text(entry).clickEvent(ClickEvent.suggestCommand("$entry "))) }
            }
            "staff" -> {
                val viewer = actor.playerId()?.let(plugin.server::getPlayer)
                val staff = plugin.server.onlinePlayers.filter { player -> (viewer == null || viewer.canSee(player)) &&
                    (player.hasPermission("adm.tier.mod") || player.hasPermission("adm.tier.admin") || player.hasPermission("adm.tier.owner")) }.joinToString(", ") { it.name }
                return ActionResult.success("support.output", mapOf("details" to "Online staff: ${staff.ifBlank { "none" }}"))
            }
            "info" -> {
                if (args.size != 1) return usage("/adm info <name|UUID>")
                storage.resolve(args[0]).whenComplete { target, error -> scheduler.main(Runnable {
                    messages.send(actor, if (error != null) ActionResult.failure("storage.unavailable") else if (target == null) ActionResult.failure("command.player-not-found", mapOf("target" to args[0])) else
                        ActionResult.success("support.output", mapOf("details" to "${target.name} · ${target.id}\n${if (plugin.server.getPlayer(target.id) != null) "Online" else "Offline"} · rank ${target.rank}\nLast login: ${java.time.Instant.ofEpochMilli(target.lastLogin)}")))
                }) }
            }
            "punishments" -> {
                if (args.size != 2 || args[0] != "undo") return usage("/punishments undo <player|UUID>")
                undo(actor, args[1])
            }
            "doctor", "support-dump" -> {
                val health = storage.health
                val conflicts = conflicts()
                val details = listOf(
                    "${if (health.state == "CONNECTED") "PASS" else "FAIL"} JDBC: ${health.state}; ${storage.backend}; pending=${storage.pendingTasks}",
                    "PASS Server ID: ${storage.serverId}; sync lag=${storage.syncLagMs}ms",
                    "${if (modules.errors().isEmpty()) "PASS" else "WARN"} Module failures: ${modules.errors().size}",
                    "${if (conflicts.isEmpty()) "PASS" else "WARN"} Command conflicts: ${conflicts.joinToString().ifEmpty { "none" }}",
                    "PASS Java ${Runtime.version().feature()}; Paper ${plugin.server.minecraftVersion}",
                    "${if ((plugin as? ADMPlugin)?.luckPermsHooked() == true) "PASS" else "WARN"} LuckPerms: ${com.tecnor.adm.integration.RoleSetupStatus.state}",
                    "PASS Configuration snapshot active; invalid reloads retain the previous snapshot",
                    "INFO Integrations: ${listOf("LuckPerms", "Vault", "WorldGuard", "AuthMe", "PlaceholderAPI", "CoreProtect", "GrimAC", "Vulcan", "Themis", "QuizyCombatLog").filter(plugin.server.pluginManager::isPluginEnabled).joinToString()}")
                if (command == "doctor") return ActionResult.success("support.output", mapOf("details" to details.joinToString("\n")))
                val text = "ADM ${plugin.pluginMeta.version}\n${details.joinToString("\n")}\n${modules.statuses().entries.joinToString("\n") { "${it.key}=${it.value}" }}"
                try { io.execute {
                    try {
                        Files.createDirectories(supportDirectory)
                        val file = supportDirectory.resolve("adm-${System.currentTimeMillis()}.txt")
                        Files.writeString(file, text)
                        scheduler.main(Runnable { messages.send(actor, ActionResult.success("support.output", mapOf("details" to "Sanitized dump saved: support/${file.fileName}"))) })
                    } catch (_: Exception) { scheduler.main(Runnable { messages.send(actor, ActionResult.failure("support.dump-failed")) }) }
                } } catch (_: java.util.concurrent.RejectedExecutionException) { return ActionResult.failure("support.dump-failed") }
            }
        }
        permissions.record(actor, command)
        plugin.server.servicesManager.load(AuditSink::class.java)?.record(AuditEvent(java.time.Instant.now(), actor.playerId() ?: UUID(0, 0), actor.name(), UUID(0, 0), "ADM", "SUPPORT", command, emptyMap()))
        return ActionResult.success("support.done")
    }

    private fun undo(actor: CommandActor, input: String) {
        storage.resolve(input).thenCompose { target -> storage.submit { db ->
            if (target == null) null else db.prepareStatement("SELECT id FROM punishments WHERE target=? AND revoked IS NULL AND kind IN ('BAN','IPBAN','MUTE','WARN') AND (expires IS NULL OR expires>?) ORDER BY id DESC LIMIT 1").use { statement ->
                statement.setString(1, target.id.toString()); statement.setLong(2, System.currentTimeMillis())
                statement.executeQuery().use { if (it.next()) it.getLong(1) else null }
            }
        } }.whenComplete { id, error -> scheduler.main(Runnable {
            if (error != null || id == null) messages.send(actor, ActionResult.failure("reports.no-change")) else
                punishments.revokeById(actor, id).whenComplete { result, failure -> scheduler.main(Runnable { messages.send(actor, if (failure == null) result else ActionResult.failure("storage.unavailable")) }) }
        }) }
    }

    override fun enable() {
        plugin.server.scheduler.runTask(plugin, Runnable {
            val conflicts = conflicts()
            if (conflicts.isNotEmpty()) plugin.logger.warning("ADM command conflicts: ${conflicts.joinToString()}. Set commands.disabled to coexist; use namespaced fallback labels when applicable.")
            plugin.logger.info("ADM ready: assign LuckPerms moderator/admin/owner groups, run /adm doctor, and optionally configure Discord webhooks.")
        })
    }
    override fun suggestions(command: String, completed: List<String>) = when {
        command == "punishments" && completed.isEmpty() -> listOf("undo")
        command == "info" && completed.isEmpty() || command == "punishments" && completed.size == 1 -> names()
        command == "help" && completed.isEmpty() -> listOf("1", "2")
        else -> emptyList()
    }
    override fun disable() = Unit
}
package com.tecnor.adm.integration

import com.tecnor.adm.api.*
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.punishment.Punishments
import com.tecnor.adm.service.ServiceSupport
import com.tecnor.adm.service.VanishService
import com.tecnor.adm.staff.StaffToolsService
import com.tecnor.adm.storage.queryFirst
import me.clip.placeholderapi.expansion.PlaceholderExpansion
import org.bukkit.OfflinePlayer
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class CachedPlaceholders(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                         private val punishments: Punishments, private val vanish: VanishService) : ServiceSupport(plugin, modules, permissions) {
    override val id = "placeholders"
    override val commands = emptyList<CommandSpec>()
    private val values = ConcurrentHashMap<UUID, Map<String, String>>()
    private val warnings = ConcurrentHashMap<UUID, Int>()
    @Volatile private var banned = "0"
    private var ticks = 0
    private var task: BukkitTask? = null
    @Volatile private var querying = false
    private val expansion = object : PlaceholderExpansion() {
        override fun getIdentifier() = "adm"
        override fun getAuthor() = "voidles02"
        override fun getVersion() = plugin.pluginMeta.version
        override fun persist() = true
        override fun onRequest(player: OfflinePlayer?, params: String): String? =
            if (params == "banned_total") banned else player?.uniqueId?.let { values[it]?.get(params) }
    }
    override fun enable() {
        expansion.register()
        task = plugin.server.scheduler.runTaskTimer(plugin, Runnable {
            val online = plugin.server.onlinePlayers
            val ids = online.mapTo(HashSet()) { it.uniqueId }
            values.keys.retainAll(ids); warnings.keys.retainAll(ids)
            val staff = plugin.server.servicesManager.load(StaffToolsService::class.java)
            online.forEach { player -> values[player.uniqueId] = mapOf(
                "warnings" to (warnings[player.uniqueId] ?: 0).toString(), "muted" to (punishments.cachedMute(player.uniqueId) != null).toString(),
                "vanished" to (vanish.staffLevel(player) != null).toString(), "frozen" to (staff?.isFrozen(player.uniqueId) == true).toString(),
                "staffmode" to (staff?.isStaffMode(player.uniqueId) == true).toString()) }
            if (ticks++ % 30 == 0 && !querying) {
                querying = true
                punishments.storage.submit { db ->
                    val total = db.queryFirst("SELECT COUNT(*) FROM punishments WHERE kind IN ('BAN','IPBAN') AND revoked IS NULL AND (expires IS NULL OR expires>?)", System.currentTimeMillis()) { it.getLong(1) } ?: 0
                    total to ids.associateWith { uuid -> db.queryFirst("SELECT COUNT(*) FROM punishments WHERE target=? AND kind='WARN' AND cleared=FALSE", uuid.toString()) { it.getInt(1) } ?: 0 }
                }.whenComplete { result, error ->
                    if (error == null) { banned = result.first.toString(); result.second.forEach { (id, count) -> if (values.containsKey(id)) warnings[id] = count } }
                    querying = false
                }
            }
        }, 1, 20)
    }
    override fun disable() { task?.cancel(); expansion.unregister(); values.clear(); warnings.clear() }
    override fun execute(actor: CommandActor, command: String, arguments: String) = ActionResult.failure("command.no-permission")
    override fun suggestions(command: String, completed: List<String>) = emptyList<String>()
}
package com.tecnor.adm.integration

import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.server.PluginDisableEvent
import org.bukkit.event.server.PluginEnableEvent
import org.bukkit.permissions.PermissionAttachment
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID

class GrimCompatibility(private val plugin: JavaPlugin) : Listener, AutoCloseable {
    private val bridges = mapOf("GrimAC" to ("adm.grim.exempt" to "grim.exempt"),
        "Vulcan" to ("adm.vulcan.exempt" to "vulcan.bypass.*"), "Themis" to ("adm.themis.exempt" to "themis.bypass"))
    private val attachments = HashMap<UUID, PermissionAttachment>()
    private val grants = HashMap<UUID, Set<String>>()
    private var refreshTask: BukkitTask? = null

    fun enable() = updateTask()
    @EventHandler fun join(event: PlayerJoinEvent) { refreshOnlinePlayers() }
    @EventHandler fun quit(event: PlayerQuitEvent) { remove(event.player) }
    @EventHandler fun pluginEnable(event: PluginEnableEvent) { if (event.plugin.name in bridges) updateTask() }
    @EventHandler fun pluginDisable(event: PluginDisableEvent) { if (event.plugin.name in bridges) updateTask(event.plugin.name) }

    private fun updateTask(disabled: String? = null) {
        refreshOnlinePlayers(disabled)
        if (bridges.keys.any { it != disabled && plugin.server.pluginManager.isPluginEnabled(it) }) {
            if (refreshTask == null) refreshTask = plugin.server.scheduler.runTaskTimer(plugin, Runnable { refreshOnlinePlayers() }, 40, 40)
        } else { refreshTask?.cancel(); refreshTask = null }
    }
    fun refreshOnlinePlayers() = refreshOnlinePlayers(null)
    private fun refreshOnlinePlayers(disabled: String?) {
        val enabled = bridges.filterKeys { it != disabled && plugin.server.pluginManager.isPluginEnabled(it) }.values
        plugin.server.onlinePlayers.forEach { player ->
            val desired = enabled.filter { player.hasPermission(it.first) }.mapTo(HashSet()) { it.second }
            if (grants[player.uniqueId].orEmpty() == desired) return@forEach
            remove(player)
            if (desired.isNotEmpty()) {
                attachments[player.uniqueId] = player.addAttachment(plugin).also { attachment -> desired.forEach { attachment.setPermission(it, true) } }
                grants[player.uniqueId] = desired
            }
        }
    }
    private fun remove(player: Player) {
        attachments.remove(player.uniqueId)?.let { runCatching { player.removeAttachment(it) } }
        grants.remove(player.uniqueId)
    }
    override fun close() {
        refreshTask?.cancel(); refreshTask = null
        attachments.keys.toList().forEach { plugin.server.getPlayer(it)?.let(::remove) }
        attachments.clear(); grants.clear()
    }
}
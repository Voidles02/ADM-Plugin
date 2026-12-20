package com.tecnor.adm.service

import com.tecnor.adm.api.*
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.punishment.*
import com.tecnor.adm.settings.ConfigService
import com.tecnor.adm.settings.SettingsSnapshot
import net.kyori.adventure.text.Component
import net.kyori.adventure.title.Title
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.ServicePriority
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.time.Instant
import java.util.UUID

class ScreenService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                    private val settings: ConfigService, private val messages: MessageService,
                    private val serverId: String) : ServiceSupport(plugin, modules, permissions), Listener {
    override val id = "screens"
    override val commands = emptyList<CommandSpec>()
    override val coreCommands = listOf("screen")
    private data class Pending(val player: Player, val punishment: Punishment, val task: BukkitTask)
    private val pending = mutableMapOf<UUID, Pending>()
    private val confirmations = mutableMapOf<UUID, Pair<String, Long>>()

    fun render(punishment: Punishment, playerName: String): Component = try {
        val snapshot = settings.current()
        require(snapshot.modules().getOrDefault("screens", true)) { "Custom screens disabled" }
        val type = if (punishment.kind == "BAN" && punishment.expires != null) "tempban" else punishment.kind.lowercase()
        val template = snapshot.value("screens.templates.$type") as? String ?: error("Missing screen")
        val values = ScreenRenderer.values(punishment, playerName, serverId,
            snapshot.value("screens.show-staff-name") != false, snapshot.value("screens.show-punishment-id") != false,
            snapshot.integer("screens.max-reason-length", 200), snapshot.value("screens.date-format") as? String ?: "yyyy-MM-dd HH:mm:ss z",
            snapshot.value("screens.timezone") as? String ?: "UTC",
            listOfNotNull(snapshot.value("screens.appeal-text") as? String, snapshot.value("screens.appeal-url") as? String).filter { it.isNotBlank() }.joinToString(" "))
        val rendered = ScreenRenderer.render(template, values)
        (snapshot.value("screens.font") as? String)?.takeIf { it.isNotBlank() }?.let { rendered.font(net.kyori.adventure.key.Key.key(it)) } ?: rendered
    } catch (_: Exception) {
        Component.text("ADM: ${punishment.kind}\n${punishment.reason.take(200)}\nScope: ${punishment.scope}\nID: ${punishment.id}")
    }

    fun kick(player: Player, punishment: Punishment, allowDelay: Boolean = true) {
        pending.remove(player.uniqueId)?.task?.cancel()
        val snapshot = settings.current()
        val delay = if (allowDelay && snapshot.modules().getOrDefault("screens", true) && snapshot.value("screens.pre-kick.enabled") == true) snapshot.integer("screens.pre-kick.delay-ticks", 0).coerceIn(0, 60) else 0
        if (delay == 0) { player.kick(render(punishment, player.name)); return }
        player.showTitle(Title.title(Component.text("ADM"), Component.text(punishment.reason.take(100))))
        runCatching { Sound.valueOf(snapshot.value("screens.pre-kick.sound") as? String ?: "BLOCK_NOTE_BLOCK_BASS") }.getOrNull()
            ?.let { player.playSound(player.location, it, 0.5f, 1f) }
        val task = plugin.server.scheduler.runTaskLater(plugin, Runnable {
            pending.remove(player.uniqueId)
            if (player.isOnline) player.kick(render(punishment, player.name))
        }, delay.toLong())
        pending[player.uniqueId] = Pending(player, punishment, task)
    }

    override fun execute(actor: CommandActor, command: String, arguments: String): ActionResult {
        check(actor, command, "adm.admin.screens")?.let { return it }
        val args = words(arguments)
        if (args.size !in 2..3 || args[0] !in listOf("preview", "test") || args[1] !in ScreenRenderer.types) return usage("/adm screen <preview|test> <ban|tempban|ipban|kick> [player|confirm]")
        val now = System.currentTimeMillis()
        val player = actor.playerId()?.let(plugin.server::getPlayer)
        val example = Punishment(0, actor.playerId() ?: UUID(0, 0), if (args[1] == "tempban") "BAN" else args[1].uppercase(),
            "Example punishment — preview only", now, if (args[1] == "tempban") now + 3_600_000 else null, null, actor.name())
        if (args[0] == "preview") {
            val targetName = args.getOrNull(2)?.take(64) ?: actor.name()
            if (player != null) player.sendMessage(render(example, targetName)) else plugin.server.consoleSender.sendMessage(render(example, targetName))
        } else {
            if (player == null) return ActionResult.failure("command.player-only")
            confirmations.entries.removeIf { it.value.second < now }
            if (args.getOrNull(2) != "confirm" || confirmations[player.uniqueId]?.let { it.first == args[1] && it.second > now } != true) {
                confirmations[player.uniqueId] = args[1] to now + 30_000
                return usage("/adm screen test ${args[1]} confirm (within 30s; kicks only you)")
            }
            confirmations.remove(player.uniqueId)
            kick(player, example, false)
        }
        permissions.record(actor, command)
        plugin.server.servicesManager.load(AuditSink::class.java)?.record(AuditEvent(Instant.now(), actor.playerId() ?: UUID(0, 0), actor.name(), actor.playerId() ?: UUID(0, 0), actor.name(), "SCREEN", "SCREEN_${args[0].uppercase()}", mapOf("type" to args[1])))
        return ActionResult.success("screens.done")
    }
    override fun enable() { plugin.server.servicesManager.register(ScreenService::class.java, this, plugin, ServicePriority.Normal) }
    override fun suggestions(command: String, completed: List<String>) = when (completed.size) { 0 -> listOf("preview", "test"); 1 -> ScreenRenderer.types; else -> listOf("confirm") }
    @EventHandler fun quit(event: PlayerQuitEvent) { pending.remove(event.player.uniqueId)?.task?.cancel(); confirmations.remove(event.player.uniqueId) }
    override fun onReload(snapshot: SettingsSnapshot) {
        pending.values.toList().forEach { it.task.cancel(); if (it.player.isOnline) it.player.kick(render(it.punishment, it.player.name)) }
        pending.clear(); confirmations.clear()
    }
    override fun disable() { pending.values.forEach { it.task.cancel() }; pending.clear(); confirmations.clear(); plugin.server.servicesManager.unregister(this) }
}
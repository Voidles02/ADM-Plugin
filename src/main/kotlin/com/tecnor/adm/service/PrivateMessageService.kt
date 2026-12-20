package com.tecnor.adm.service

import com.tecnor.adm.api.*
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.punishment.Punishments
import com.tecnor.adm.settings.ConfigService
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID

class PrivateMessageService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                            private val settings: ConfigService, private val messages: MessageService,
                            private val punishments: Punishments) : ServiceSupport(plugin, modules, permissions), Listener {
    override val id = "private-messages"
    override val commands = listOf(CommandSpec("msg", listOf("tell")), CommandSpec("r", listOf("reply")), CommandSpec("ignore"))
    private val replies = mutableMapOf<UUID, UUID>()
    private val ignores = mutableMapOf<UUID, MutableSet<UUID>>()

    override fun execute(actor: CommandActor, command: String, arguments: String): ActionResult {
        check(actor, command, "adm.msg")?.let { return it }
        val args = arguments.trim().split(Regex("\\s+"), limit = 2)
        val own = actor.playerId()
        if (command == "ignore") {
            if (settings.current().value("private-messages.ignore-enabled") == false || own == null) return ActionResult.failure("command.player-only")
            val target = args.firstOrNull()?.let(plugin.server::getPlayerExact) ?: return usage("/ignore <player>")
            val set = ignores.getOrPut(own) { mutableSetOf() }
            val enabled = if (set.remove(target.uniqueId)) false else { if (set.size >= 100) return ActionResult.failure("staff.busy"); set.add(target.uniqueId); true }
            return done(actor, command, "pm.ignore", mapOf("target" to target.name, "state" to enabled.toString()))
        }
        if (own != null) punishments.cachedMute(own)?.let { return ActionResult.failure("punishment.muted", mapOf("reason" to it.reason)) }
        val target = if (command == "r") own?.let { replies[it] }?.let(plugin.server::getPlayer) else args.firstOrNull()?.let(plugin.server::getPlayerExact)
        val player = own?.let(plugin.server::getPlayer)
        if (target == null || player != null && !player.canSee(target)) return ActionResult.failure("command.player-not-found", mapOf("target" to (args.firstOrNull() ?: "reply")))
        val text = (if (command == "r") arguments else args.getOrNull(1)).orEmpty().trim().take(1000)
        if (text.isEmpty()) return usage(if (command == "r") "/r <message>" else "/msg <player> <message>")
        if (own != null && own in ignores[target.uniqueId].orEmpty()) return ActionResult.failure("pm.unavailable")
        val values = mapOf("staff" to actor.name(), "target" to target.name, "message" to text)
        target.sendMessage(messages.render(ActionResult.success("pm.received", values)))
        if (own != null) { replies[own] = target.uniqueId; replies[target.uniqueId] = own }
        // Existing social-spy observes command execution, never duplicates the message delivery here.
        permissions.record(actor, command)
        plugin.server.servicesManager.load(AuditSink::class.java)?.record(AuditEvent(java.time.Instant.now(), own ?: UUID(0, 0), actor.name(), target.uniqueId, target.name, "CHAT", "PRIVATE_MESSAGE", emptyMap()))
        return ActionResult.success("pm.sent", values)
    }
    override fun suggestions(command: String, completed: List<String>) = if (command in listOf("msg", "ignore") && completed.isEmpty()) names() else emptyList()
    @EventHandler fun quit(event: PlayerQuitEvent) {
        val id = event.player.uniqueId
        replies.remove(id); replies.values.removeIf { it == id }
        ignores.remove(id); ignores.values.forEach { it.remove(id) }
    }
    override fun disable() { replies.clear(); ignores.clear() }
}
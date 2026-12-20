package com.tecnor.adm.service

import com.tecnor.adm.api.*
import com.tecnor.adm.core.HierarchyService
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.punishment.PunishmentService
import com.tecnor.adm.settings.ConfigService
import com.tecnor.adm.settings.SettingsSnapshot
import io.papermc.paper.event.player.ChatEvent
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.plugin.java.JavaPlugin
import java.text.Normalizer

@Suppress("DEPRECATION")
class ChatFilterService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                        private val settings: ConfigService, private val messages: MessageService,
                        private val hierarchy: HierarchyService, private val punishmentService: PunishmentService) : ServiceSupport(plugin, modules, permissions), Listener {
    override val id = "chat-filter"
    override val commands = emptyList<CommandSpec>()
    private var patterns = emptyList<Regex>()
    override fun enable() { onReload(settings.current()) }
    override fun onReload(snapshot: SettingsSnapshot) {
        val candidate = (snapshot.value("chat-filter.regex") as? List<*>)?.filterIsInstance<String>().orEmpty().map { Regex(it, RegexOption.IGNORE_CASE) } +
            (snapshot.value("chat-filter.words") as? List<*>)?.filterIsInstance<String>().orEmpty().map { Regex(Regex.escape(normalize(it)), RegexOption.IGNORE_CASE) }
        patterns = candidate
    }
    private fun normalize(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase()
        .replace(Regex("\\p{M}+"), "").map { when (it) { '0' -> 'o'; '1', '!' -> 'i'; '3' -> 'e'; '4', '@' -> 'a'; '5', '$' -> 's'; '7' -> 't'; else -> it } }.joinToString("")
        .replace(Regex("[\\p{Cf}._-]"), "")

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun chat(event: ChatEvent) {
        if (patterns.isEmpty() || event.player.hasPermission("adm.bypass.chatfilter")) return
        val text = PlainTextComponentSerializer.plainText().serialize(event.message()).take(512)
        if (patterns.none { it.containsMatchIn(normalize(text)) }) return
        val action = settings.current().value("chat-filter.action") as? String ?: "cancel"
        if (action == "censor") event.message(Component.text("[filtered]")) else event.isCancelled = true
        messages.send(CommandActor.from(event.player), ActionResult.failure("filter.blocked"))
        val alert = messages.render(ActionResult.success("filter.alert", mapOf("target" to event.player.name)))
        plugin.server.onlinePlayers.filter { it.hasPermission("adm.mod.notify") }.forEach { it.sendMessage(alert) }
        if (action in listOf("warn", "auto-mute") && hierarchy.rank(event.player) == 0 && !event.player.hasPermission("adm.immune")) {
            val actor = CommandActor.from(plugin.server.consoleSender)
            val result = if (action == "warn") punishmentService.execute(actor, "warn", "${event.player.uniqueId} Chat filter") else
                punishmentService.execute(actor, "tempmute", "${event.player.uniqueId} ${settings.current().value("chat-filter.mute-duration") as? String ?: "5m"} Chat filter")
            messages.send(actor, result)
        }
    }
    override fun disable() { patterns = emptyList() }
    override fun execute(actor: CommandActor, command: String, arguments: String) = ActionResult.failure("command.no-permission")
    override fun suggestions(command: String, completed: List<String>) = emptyList<String>()
}
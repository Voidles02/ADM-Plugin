package com.tecnor.adm.service

import com.google.gson.JsonParser
import com.tecnor.adm.api.*
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.core.SchedulerHelper
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.settings.ConfigService
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.plugin.java.JavaPlugin
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture

class UpdateService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                    private val settings: ConfigService, private val messages: MessageService) : ServiceSupport(plugin, modules, permissions), Listener {
    override val id = "updates"
    override val commands = emptyList<CommandSpec>()
    private val currentVersion = plugin.pluginMeta.version
    @Volatile private var available: String? = null
    private var request: CompletableFuture<*>? = null
    private var active = false
    override fun enable() {
        active = true
        if (settings.current().value("updates.enabled") != true) return
        val uri = runCatching { URI.create(settings.current().value("updates.url") as? String ?: "") }.getOrNull() ?: return
        if (uri.scheme != "https" || uri.host !in setOf("api.modrinth.com", "api.github.com")) return
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build()
        request = client.sendAsync(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).header("User-Agent", "ADM/$currentVersion").GET().build(), HttpResponse.BodyHandlers.ofString())
            .thenAccept { response ->
                if (response.statusCode() == 200 && response.body().length < 1_048_576) runCatching {
                    val json = JsonParser.parseString(response.body())
                    val version = (if (json.isJsonArray) json.asJsonArray.firstOrNull()?.asJsonObject?.get("version_number") else json.asJsonObject.get("tag_name"))?.asString?.removePrefix("v")?.take(64)
                    if (version != null && version != currentVersion) SchedulerHelper(plugin).main(Runnable {
                        if (active) { available = version; plugin.logger.info("ADM release available: $version (installed $currentVersion); review release notes before updating") }
                    })
                }
            }.exceptionally { null }
    }
    @EventHandler fun join(event: PlayerJoinEvent) {
        if (event.player.hasPermission("adm.admin.update")) available?.let { messages.send(CommandActor.from(event.player), ActionResult.success("updates.available", mapOf("version" to it))) }
    }
    override fun disable() { active = false; request?.cancel(true); available = null }
    override fun execute(actor: CommandActor, command: String, arguments: String) = ActionResult.failure("command.no-permission")
    override fun suggestions(command: String, completed: List<String>) = emptyList<String>()
}
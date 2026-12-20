package com.tecnor.adm.service

import com.google.gson.Gson
import com.tecnor.adm.api.AuditEvent
import com.tecnor.adm.api.ActionResult
import com.tecnor.adm.api.CommandActor
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.settings.ConfigService
import org.bukkit.plugin.java.JavaPlugin
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class WebhookService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                     private val settings: ConfigService) : ServiceSupport(plugin, modules, permissions) {
    override val id = "webhooks"
    override val commands = emptyList<CommandSpec>()
    private data class Delivery(val url: URI, val body: String, val attempts: Int = 0, val due: Long = 0)
    private val queue = ArrayBlockingQueue<Delivery>(128)
    private var worker: java.util.concurrent.ScheduledExecutorService? = null
    private val client by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build() }
    @Volatile private var running = false
    private val gson = Gson()

    fun enqueue(event: AuditEvent) {
        val snapshot = settings.current()
        if (!running || snapshot.value("webhooks.events.${event.action.lowercase()}") != true) return
        val uri = runCatching { URI.create(snapshot.value("webhooks.url") as? String ?: "") }.getOrNull() ?: return
        if (uri.scheme != "https" || uri.host !in setOf("discord.com", "discordapp.com") || !uri.path.startsWith("/api/webhooks/")) return
        fun safe(text: String) = text.replace(Regex("\\b(?:[0-9]{1,3}\\.){3}[0-9]{1,3}\\b"), "[redacted]")
            .replace(Regex("(?i)(?<![a-z0-9])[a-f0-9]*:[a-f0-9:]+(?![a-z0-9])"), "[redacted]").take(900)
        val fields = listOf("Staff" to event.actorName, "Target" to event.targetName, "Reason" to event.details["reason"].orEmpty(),
            "Duration" to event.details["duration"].orEmpty(), "Scope" to (event.details["scope"] ?: "global"))
        val body = gson.toJson(mapOf("allowed_mentions" to mapOf("parse" to emptyList<String>()), "embeds" to listOf(mapOf(
            "title" to "ADM ${event.action.take(32)}", "color" to 3975637,
            "fields" to fields.map { (name, value) -> mapOf("name" to name, "value" to safe(value).ifBlank { "—" }, "inline" to false) },
            "timestamp" to event.timestamp.toString()))))
        if (!queue.offer(Delivery(uri, body))) plugin.logger.warning("ADM webhook queue full; dropped one notification, punishment unaffected")
    }

    override fun enable() {
        running = true
        worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "ADM-webhooks").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({
                val delivery = queue.poll() ?: return@scheduleWithFixedDelay
                if (delivery.due > System.currentTimeMillis()) { queue.offer(delivery); return@scheduleWithFixedDelay }
                try {
                    val request = HttpRequest.newBuilder(delivery.url).timeout(Duration.ofSeconds(4)).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(delivery.body)).build()
                    val response = client.send(request, HttpResponse.BodyHandlers.discarding())
                    if (response.statusCode() == 429 || response.statusCode() >= 500) {
                        val wait = response.headers().firstValue("Retry-After").orElse("2").toDoubleOrNull()?.times(1000)?.toLong()?.coerceIn(1000, 60_000) ?: 2000
                        if (delivery.attempts < 3) queue.offer(delivery.copy(attempts = delivery.attempts + 1, due = System.currentTimeMillis() + wait))
                    } else if (response.statusCode() !in 200..299) plugin.logger.warning("ADM webhook rejected (${response.statusCode()}); URL and payload omitted")
                } catch (_: Exception) {
                    if (delivery.attempts < 3) queue.offer(delivery.copy(attempts = delivery.attempts + 1, due = System.currentTimeMillis() + 4000))
                }
            }, 0, 600, TimeUnit.MILLISECONDS)
        }
    }
    override fun disable() { running = false; worker?.shutdownNow(); queue.clear() }
    override fun execute(actor: CommandActor, command: String, arguments: String) = ActionResult.failure("command.no-permission")
    override fun suggestions(command: String, completed: List<String>) = emptyList<String>()
}
package com.tecnor.adm.service

import com.tecnor.adm.api.*
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.core.SchedulerHelper
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.punishment.Punishments
import com.tecnor.adm.punishment.PunishmentService
import com.tecnor.adm.storage.*
import org.bukkit.plugin.java.JavaPlugin
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture

class AppealsService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                     private val messages: MessageService, private val punishments: Punishments,
                     private val punishmentService: PunishmentService) : ServiceSupport(plugin, modules, permissions) {
    override val id = "appeals"
    override val commands = listOf(CommandSpec("appeal"), CommandSpec("appeals"))
    data class Appeal(val id: Long, val target: UUID, val name: String, val punishment: Long, val message: String, val status: String, val claimant: String?)
    private val storage = punishments.storage
    private val scheduler = SchedulerHelper(plugin)

    fun page(actor: CommandActor, requested: Int, size: Int): CompletableFuture<ServicePage<Appeal>> {
        check(actor, "appeals", "adm.mod.appeals")?.let { return CompletableFuture.failedFuture(ServiceDenied(it)) }
        return storage.submit { db -> db.transaction {
            val limit = size.coerceIn(1, 45)
            val count = db.queryFirst("SELECT COUNT(*) FROM appeals") { it.getInt(1) } ?: 0
            val pages = ((count + limit - 1) / limit).coerceAtLeast(1)
            val page = requested.coerceIn(1, pages)
            val rows = db.query("SELECT * FROM appeals ORDER BY id DESC LIMIT ? OFFSET ?", limit, (page - 1) * limit) {
                Appeal(it.getLong("id"), UUID.fromString(it.getString("target")), it.getString("target_name"), it.getLong("punishment"), it.getString("message"), it.getString("status"), it.getString("claimed_by"))
            }
            ServicePage(page, pages, rows)
        } }
    }

    override fun execute(actor: CommandActor, command: String, arguments: String): ActionResult {
        check(actor, command, if (command == "appeal") "adm.appeal" else "adm.mod.appeals")?.let { return it }
        val args = words(arguments)
        if (command == "appeal") {
            val uuid = actor.playerId() ?: return ActionResult.failure("command.player-only")
            val mute = punishments.cachedMute(uuid) ?: return ActionResult.failure("appeals.not-muted")
            if (arguments.isBlank()) return usage("/appeal <message>")
            val message = arguments.take(1000)
            val future = storage.submit { db -> db.transaction {
                if (db.queryFirst("SELECT id FROM appeals WHERE target=? AND punishment=? AND status IN ('OPEN','CLAIMED')", uuid.toString(), mute.id) { it.getLong(1) } != null) false else {
                    db.update("INSERT INTO appeals(target,target_name,punishment,message,created,status) VALUES(?,?,?,?,?,'OPEN')", uuid.toString(), actor.name(), mute.id, message, System.currentTimeMillis())
                    true
                }
            } }
            future.whenComplete { changed, error -> scheduler.main(Runnable {
                messages.send(actor, if (error != null) ActionResult.failure("storage.unavailable") else ActionResult.success("appeals.result", mapOf("result" to if (changed) "Appeal submitted" else "An appeal is already open")))
                if (error == null && changed) audit(actor, uuid, "APPEAL_SUBMIT")
            }) }
        } else if (args.isEmpty() || args.size == 1 && args[0].toIntOrNull() != null) {
            page(actor, args.firstOrNull()?.toIntOrNull() ?: 1, 10).whenComplete { result, error -> scheduler.main(Runnable {
                messages.send(actor, if (error != null) ActionResult.failure("storage.unavailable") else ActionResult.success("appeals.result",
                    mapOf("result" to "Appeals ${result.page}/${result.pages}\n${result.rows.joinToString("\n") { "#${it.id} ${it.name} [${it.status}] ${it.message}" }}")))
            }) }
        } else {
            if (args.size < 2 || args[0] !in listOf("claim", "accept", "deny")) return usage("/appeals [page|claim <id>|accept <id>|deny <id> <reason>]")
            val entry = args[1].toLongOrNull() ?: return usage("/appeals <claim|accept|deny> <id> [reason]")
            if (args[0] == "deny" && args.size < 3) return usage("/appeals deny <id> <reason>")
            act(actor, entry, args[0], args.drop(2).joinToString(" ").take(1000)).whenComplete { result, _ -> scheduler.main(Runnable { messages.send(actor, result ?: ActionResult.failure("storage.unavailable")) }) }
        }
        permissions.record(actor, command)
        return ActionResult.success("storage.working")
    }

    fun act(actor: CommandActor, id: Long, action: String, reason: String = ""): CompletableFuture<ActionResult> {
        check(actor, "appeals", "adm.mod.appeals")?.let { return CompletableFuture.completedFuture(it) }
        val output = CompletableFuture<ActionResult>()
        storage.submit { db -> db.transaction {
            if (action == "claim") {
                if (db.update("UPDATE appeals SET status='CLAIMED',claimed_by=? WHERE id=? AND status='OPEN'", actor.name(), id) == 1) null else -1L
            } else {
                val locked = db.update("UPDATE appeals SET status='PROCESSING',processing_since=? WHERE id=? AND status='CLAIMED' AND claimed_by=?", System.currentTimeMillis(), id, actor.name())
                if (locked == 1) db.queryFirst("SELECT punishment FROM appeals WHERE id=?", id) { it.getLong(1) } else -1L
            }
        } }.whenComplete { punishment, error -> scheduler.main(Runnable {
            if (error != null) { output.complete(ActionResult.failure("storage.unavailable")); return@Runnable }
            if (action == "claim") {
                output.complete(if (punishment == null) ActionResult.success("appeals.result", mapOf("result" to "Appeal claimed")) else ActionResult.failure("reports.no-change"))
                if (punishment == null) audit(actor, UUID(0, 0), "APPEAL_CLAIM")
                return@Runnable
            }
            if (punishment == null || punishment < 0) { output.complete(ActionResult.failure("reports.no-change")); return@Runnable }
            val operation = if (action == "accept") punishmentService.revokeById(actor, punishment) else CompletableFuture.completedFuture(ActionResult.success("appeals.result"))
            operation.whenComplete { result, failure ->
                val success = failure == null && result?.success() == true
                storage.submit { it.update("UPDATE appeals SET status=?,resolution=? WHERE id=? AND status='PROCESSING' AND claimed_by=?",
                    if (success) if (action == "accept") "ACCEPTED" else "DENIED" else "CLAIMED", reason, id, actor.name()) }
                    .whenComplete { changed, problem -> scheduler.main(Runnable {
                        audit(actor, UUID(0, 0), "APPEAL_${action.uppercase()}")
                        output.complete(if (problem != null || changed != 1) ActionResult.failure("storage.unavailable") else if (!success) result ?: ActionResult.failure("storage.unavailable") else ActionResult.success("appeals.result", mapOf("result" to "Appeal #$id $action")))
                    }) }
            }
        }) }
        return output
    }

    private fun audit(actor: CommandActor, target: UUID, action: String) {
        plugin.server.servicesManager.load(AuditSink::class.java)?.record(AuditEvent(Instant.now(), actor.playerId() ?: UUID(0, 0), actor.name(), target, "appeal", "APPEAL", action, emptyMap()))
    }
    override fun suggestions(command: String, completed: List<String>) = if (command == "appeals" && completed.isEmpty()) listOf("1", "claim", "accept", "deny") else emptyList()
    override fun disable() = Unit
}
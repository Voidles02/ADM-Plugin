package com.tecnor.adm.service

import com.tecnor.adm.api.*
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.core.SchedulerHelper
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.storage.query
import com.tecnor.adm.storage.transaction
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.CompletableFuture

class BanListService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                     private val storage: Storage, private val messages: MessageService) : ServiceSupport(plugin, modules, permissions) {
    override val id = "banlist"
    override val commands = listOf(CommandSpec("banlist"))
    private val scheduler = SchedulerHelper(plugin)

    fun page(actor: CommandActor, kind: String, requested: Int, size: Int): CompletableFuture<ServicePage<String>> {
        check(actor, "banlist", "adm.admin.banlist")?.let { return CompletableFuture.failedFuture(ServiceDenied(it)) }
        val type = mapOf("bans" to "BAN", "ipbans" to "IPBAN", "mutes" to "MUTE")[kind]
            ?: return CompletableFuture.failedFuture(IllegalArgumentException("Invalid type"))
        val world = actor.playerId()?.let(plugin.server::getPlayer)?.world?.name.orEmpty()
        return storage.submit { db -> db.transaction {
            val where = "kind=? AND revoked IS NULL AND (expires IS NULL OR expires>?) AND (scope='global' OR scope=? OR scope=?)"
           val values = arrayOf<Any>(type, System.currentTimeMillis(), "server:${storage.serverId}", "world:$world")
            val count = db.query("SELECT COUNT(*) FROM punishments WHERE $where", *values) { it.getInt(1) }.first()
            val limit = size.coerceIn(1, 45)
            val pages = ((count + limit - 1) / limit).coerceAtLeast(1)
            val page = requested.coerceIn(1, pages)
            val rows = db.query("SELECT id,target_name,reason,scope FROM punishments WHERE $where ORDER BY id DESC LIMIT ? OFFSET ?", *values, limit, (page - 1) * limit) {
                "#${it.getLong(1)} ${if (type == "IPBAN") "IP ban" else it.getString(2)} [${it.getString(4)}] | ${it.getString(3)}"
            }
            ServicePage(page, pages, rows)
        } }
    }

    override fun execute(actor: CommandActor, command: String, arguments: String): ActionResult {
        val args = words(arguments)
        val kind = args.getOrNull(0) ?: "bans"
        if (args.size > 2 || kind !in listOf("bans", "ipbans", "mutes")) return usage("/banlist [bans|ipbans|mutes] [page]")
        val page = args.getOrNull(1)?.toIntOrNull() ?: 1
        page(actor, kind, page, 10).whenComplete { result, error -> scheduler.main(Runnable {
            messages.send(actor, if (error != null) (error.cause as? ServiceDenied)?.result ?: (error as? ServiceDenied)?.result ?: ActionResult.failure("storage.unavailable") else
                ActionResult.success("storage.page", mapOf("type" to kind, "target" to storage.serverId, "page" to result.page.toString(), "pages" to result.pages.toString(), "rows" to result.rows.joinToString("\n").ifEmpty { "No entries" })))
        }) }
        permissions.record(actor, command)
        return ActionResult.success("storage.working")
    }
    override fun suggestions(command: String, completed: List<String>) = if (completed.isEmpty()) listOf("bans", "ipbans", "mutes") else listOf("1")
    override fun disable() = Unit
}
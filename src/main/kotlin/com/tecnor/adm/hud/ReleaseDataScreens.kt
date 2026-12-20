package com.tecnor.adm.hud

import com.tecnor.adm.api.*
import com.tecnor.adm.service.AppealsService
import com.tecnor.adm.service.BanListService
import org.bukkit.Material
import org.bukkit.entity.Player
import java.util.concurrent.CompletableFuture

class BanListScreen : DataScreen<String>() {
    override val id = "banlist"
    override val title = "Active punishments"
    private var kind = "bans"
    override fun allowed(viewer: Player) = viewer.hasPermission("adm.admin.banlist")
    override fun fetch(manager: HudManager, session: HudSession, viewer: Player, size: Int) =
        (manager.service("banlist") as? BanListService)?.page(CommandActor.from(viewer), kind, page + 1, size)
            ?: CompletableFuture.failedFuture(ServiceDenied(ActionResult.failure("storage.unavailable")))
    override fun entry(manager: HudManager, session: HudSession, viewer: Player, slot: Int, row: String) =
        HudButton(slot, "banlist-row", manager.escape(row.take(80)), Material.PAPER, "adm.admin.banlist", listOf("<gray>${manager.escape(row)}</gray>")) { _, _, _, _ -> }
    override fun controls(manager: HudManager, session: HudSession, viewer: Player) = listOf(
        HudButton(manager.contentSlots(session).last(), "type", "Type: $kind", Material.HOPPER) { m, s, p, _ ->
            val types = listOf("bans", "ipbans", "mutes"); kind = types[(types.indexOf(kind) + 1) % 3]; page = 0; opened(m, s, p)
        })
}

class AppealsScreen : DataScreen<AppealsService.Appeal>() {
    override val id = "appeals"
    override val title = "Punishment appeals"
    override fun allowed(viewer: Player) = viewer.hasPermission("adm.mod.appeals")
    override fun fetch(manager: HudManager, session: HudSession, viewer: Player, size: Int) =
        (manager.service("appeals") as? AppealsService)?.page(CommandActor.from(viewer), page + 1, size)
            ?: CompletableFuture.failedFuture(ServiceDenied(ActionResult.failure("storage.unavailable")))
    override fun entry(manager: HudManager, session: HudSession, viewer: Player, slot: Int, row: AppealsService.Appeal) =
        HudButton(slot, "appeal-row", "#${row.id} ${manager.escape(row.name)} [${row.status}]", Material.WRITABLE_BOOK, "adm.mod.appeals",
            listOf("<gray>${manager.escape(row.message)}</gray>", "<gray>Claimed: ${manager.escape(row.claimant ?: "none")}</gray>",
                "<gray>Left: claim; shift-left: accept; right: deny with reason</gray>")) { m, s, p, click ->
            val service = m.service("appeals") as? AppealsService ?: return@HudButton
            fun act(action: String, reason: String = "") { m.watch(s, service.act(CommandActor.from(p), row.id, action, reason)) { result, _ ->
                m.messages.send(CommandActor.from(p), result ?: ActionResult.failure("storage.unavailable")); opened(m, s, p)
            } }
            if (click.isRightClick) m.ask(s, p) { reason -> if (reason.isNotBlank()) act("deny", reason.take(1000)) }
            else if (click.isShiftClick) m.ask(s, p) { confirm -> if (confirm == "confirm") act("accept") }
            else act("claim")
        }
}
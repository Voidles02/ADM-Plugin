package com.tecnor.adm.service

import com.tecnor.adm.api.ActionResult
import com.tecnor.adm.api.AuditEvent
import com.tecnor.adm.api.AuditSink
import com.tecnor.adm.api.CommandActor
import com.tecnor.adm.api.ScopedStorage
import com.tecnor.adm.api.Storage
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.core.SchedulerHelper
import com.tecnor.adm.grief.ClaimedChange
import com.tecnor.adm.grief.GriefEntry
import com.tecnor.adm.grief.GriefFilter
import com.tecnor.adm.grief.GriefHistory
import com.tecnor.adm.grief.GriefPosition
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.CommandSpec
import com.tecnor.adm.module.ModuleManager
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.block.DoubleChest
import org.bukkit.block.TileState
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.type.Bed
import org.bukkit.entity.Player
import org.bukkit.entity.TNTPrimed
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.inventory.InventoryOpenEvent
import org.bukkit.event.inventory.InventoryPickupItemEvent
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicLong

class GriefLogService(
    plugin: JavaPlugin,
    modules: ModuleManager,
    permissions: PermissionService,
    storage: Storage,
    private val messages: MessageService,
    private val audit: AuditSink
) : ServiceSupport(plugin, modules, permissions), Listener {
    override val id = "grief-log"
    override val commands = listOf(CommandSpec("admgrief"))
    private val store = ScopedStorage(storage, id)
    private val history = GriefHistory(store)
    private val scheduler = SchedulerHelper(plugin)
    private val buffer = ArrayList<GriefEntry>()
    private val outstandingBytes = AtomicLong()
    private val inspectors = mutableSetOf<UUID>()
    private val pendingContainers = mutableMapOf<GriefPosition, PendingContainer>()
    private val confirmations = mutableMapOf<UUID, Confirmation>()
    private var rollback: RollbackRun? = null
    private var flushTask: BukkitTask? = null
    private var lastWarning = 0L
    @Volatile private var historyUnreliable = false

    private data class PendingContainer(
        val inventory: Inventory,
        val before: List<ItemStack?>,
        val actorId: UUID,
        val actorName: String,
        val material: Material,
        var ambiguous: Boolean = false
    )
    private data class Confirmation(val player: String, val duration: String, val radius: Int, val center: GriefPosition, val expires: Long)
    private data class RollbackRun(val touched: MutableSet<GriefPosition> = mutableSetOf())

    override fun enable() {
        flushTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable { flush() }, 20L, 20L)
    }

    override fun disable() {
        flushTask?.cancel()
        flushTask = null
        pendingContainers.toMap().forEach { (position, pending) -> finishContainer(position, pending) }
        flush()
        inspectors.clear()
        confirmations.clear()
        pendingContainers.clear()
        rollback = null
    }

    override fun suggestions(command: String, completed: List<String>): List<String> = when {
        completed.isEmpty() -> listOf("inspect", "search", "rollback")
        completed.size == 1 && completed[0].equals("search", true) -> listOf("*") + names()
        completed.size == 1 && completed[0].equals("rollback", true) -> names()
        completed.size == 2 -> listOf("1h", "1d", "7d")
        completed.size == 3 -> listOf("10", "25", "50")
        completed.size == 4 && completed[0].equals("rollback", true) -> listOf("confirm")
        else -> emptyList()
    }

    override fun execute(actor: CommandActor, command: String, arguments: String): ActionResult {
        val args = words(arguments)
        val action = args.firstOrNull()?.lowercase() ?: return usage("/admgrief <inspect|search|rollback>")
        val permission = when (action) {
            "inspect" -> "adm.admin.grief.inspect"
            "search" -> "adm.admin.grief.search"
            "rollback" -> "adm.admin.grief.rollback"
            else -> return usage("/admgrief <inspect|search|rollback>")
        }
        check(actor, command, permission)?.let { return it }
        val player = actor.playerId()?.let(Bukkit::getPlayer) ?: return ActionResult.failure("command.player-only")
        if (store.health.state != "CONNECTED") return ActionResult.failure("storage.unavailable")
        if (action == "inspect") {
            if (args.size != 1) return usage("/admgrief inspect")
            val enabled = if (inspectors.remove(player.uniqueId)) false else inspectors.add(player.uniqueId)
            return output("Inspection ${if (enabled) "enabled: left or right click a block." else "disabled."}")
        }
        val syntax = if (action == "search") "/admgrief search <player|*> <time> <radius> [page]"
            else "/admgrief rollback <player> <time> <radius> [confirm]"
        if (args.size !in 4..5) return usage(syntax)
        val target = args[1]
        if (target.length !in 1..64 || (action == "rollback" && target == "*")) return usage(syntax)
        val duration = parseDuration(args[2]) ?: return error("Time must be 1s to 30d, for example 30m, 2h or 7d.")
        val radius = args[3].toIntOrNull()?.takeIf { it in 1..100 } ?: return error("Radius must be between 1 and 100 blocks.")
        val center = position(player.location.block)
        if (action == "search") {
            val page = if (args.size == 5) args[4].toIntOrNull()?.takeIf { it in 1..1000 } ?: return usage(syntax) else 1
            val filter = GriefFilter(center, target, System.currentTimeMillis() - duration, radius)
            flush().thenCompose { history.search(filter, page) }.whenComplete { entries, failure -> scheduler.main(Runnable {
                if (!modules.isEnabled(id) || !actor.hasPermission(permission)) return@Runnable
                if (failure != null) messages.send(actor, error("History search failed; check database health."))
                else showEntries(actor, "Search page $page (newest first)", entries)
            }) }
            return output("Searching recorded history...")
        }
        if (args.size == 4) {
            if (historyUnreliable) return error("Rollback is disabled because history writes were lost this session. Review server logs and backups.")
            confirmations[player.uniqueId] = Confirmation(target.lowercase(), args[2].lowercase(), radius, center, System.currentTimeMillis() + 30_000)
            return output("Rollback can duplicate dropped or taken items. Back up first, secure the area, then repeat this command with confirm within 30 seconds without moving to another block.")
        }
        val confirmation = confirmations.remove(player.uniqueId)
        if (!args[4].equals("confirm", true) || confirmation == null || confirmation.expires < System.currentTimeMillis() ||
            confirmation.player != target.lowercase() || confirmation.duration != args[2].lowercase() || confirmation.radius != radius || confirmation.center != center) {
            return error("Confirmation expired or parameters/location changed; request the rollback again.")
        }
        if (rollback != null) return error("Another rollback is already running.")
        if (historyUnreliable) return error("Rollback is disabled because history writes were lost this session. Review server logs and backups.")
        if (pendingContainers.isNotEmpty()) return error("Container changes are still being recorded; try again shortly.")
        val run = RollbackRun()
        rollback = run
        val filter = GriefFilter(center, target, System.currentTimeMillis() - duration, radius)
        flush().thenCompose { history.claim(filter) }.whenComplete { selection, failure ->
            if (!scheduler.main(Runnable {
                if (rollback !== run) {
                    if (selection != null && selection.changes.isNotEmpty()) history.release(selection.changes.map { it.entry.id })
                    return@Runnable
                }
                if (failure != null) {
                    rollback = null
                    messages.send(actor, error("Rollback selection failed; check database health."))
                } else if (selection.tooMany) {
                    rollback = null
                    messages.send(actor, error("More than 200 changes matched; narrow the time or radius."))
                } else if (!modules.isEnabled(id) || !actor.hasPermission(permission) || historyUnreliable) {
                    history.release(selection.changes.map { it.entry.id })
                    rollback = null
                    if (historyUnreliable) messages.send(actor, error("Rollback cancelled because history writes failed; review the server log."))
                } else {
                    applyRollback(actor, filter, run, selection.changes)
                }
            })) {
                if (selection != null && selection.changes.isNotEmpty()) history.release(selection.changes.map { it.entry.id })
                plugin.logger.severe("ADM rollback could not return to the server thread; claimed history requires manual review.")
            }
        }
        return output("Selecting and securing rollback history...")
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun inspectBlock(event: PlayerInteractEvent) {
        if (event.player.uniqueId !in inspectors) return
        if (event.action != Action.LEFT_CLICK_BLOCK && event.action != Action.RIGHT_CLICK_BLOCK) return
        if (event.hand == EquipmentSlot.OFF_HAND) return
        val block = event.clickedBlock ?: return
        event.isCancelled = true
        val actor = CommandActor.from(event.player)
        if (!actor.hasPermission("adm.admin.grief.inspect")) {
            inspectors.remove(event.player.uniqueId)
            return
        }
        val positions = listOfNotNull(position(block), containerInventory(block)?.let { containerPosition(it) }).distinct()
        flush().thenCompose { history.inspect(positions) }.whenComplete { entries, failure -> scheduler.main(Runnable {
            if (!modules.isEnabled(id) || !actor.hasPermission("adm.admin.grief.inspect")) return@Runnable
            if (failure != null) messages.send(actor, error("Inspection failed; check database health."))
            else showEntries(actor, "History at ${block.x}, ${block.y}, ${block.z}", entries)
        }) }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun interactBlock(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_BLOCK || event.hand == EquipmentSlot.OFF_HAND) return
        val block = event.clickedBlock ?: return
        record(event.player, block, "INTERACT", null, null, "Right-clicked ${block.type}", false)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun breakBlock(event: BlockBreakEvent) {
        val state = event.block.state
        val before = state.blockData
        val restorable = state !is TileState && simple(before)
        record(event.player, event.block, "BREAK", before.asString, "minecraft:air", "${state.type} broken", restorable)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun placeBlock(event: BlockPlaceEvent) {
        val before = event.blockReplacedState
        val after = event.blockPlaced.state
        val restorable = event !is BlockMultiPlaceEvent && before.type.isAir && before !is TileState && after !is TileState && simple(after.blockData)
        record(event.player, event.blockPlaced, "PLACE", before.blockData.asString, after.blockData.asString, "${after.type} placed", restorable)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun explodeEntity(event: EntityExplodeEvent) {
        val player = (event.entity as? TNTPrimed)?.source as? Player
        event.blockList().forEach { explosionBlock(it, player) }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun explodeBlock(event: BlockExplodeEvent) {
        event.blockList().forEach { explosionBlock(it, null) }
    }

    private fun explosionBlock(block: Block, player: Player?) {
        val state = block.state
        val position = position(block)
        rollback?.touched?.add(position)
        enqueue(GriefEntry(position = position, worldName = block.world.name, actorId = player?.uniqueId?.toString() ?: UUID(0, 0).toString(),
            actorName = player?.name ?: "[environment]", kind = "EXPLODE", created = System.currentTimeMillis(),
            beforeState = state.blockData.asString, afterState = "minecraft:air", detail = "${state.type} destroyed by explosion",
            restorable = state !is TileState && simple(state.blockData)))
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun openContainer(event: InventoryOpenEvent) {
        val player = event.player as? Player ?: return
        val position = containerPosition(event.inventory) ?: return
        val block = block(position) ?: return
        record(player, block, "OPEN", null, null, "Opened ${block.type}", false)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun clickContainer(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        captureContainer(player, event.view.topInventory)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun dragContainer(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        captureContainer(player, event.view.topInventory)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun moveItems(event: InventoryMoveItemEvent) {
        markAutomation(event.source)
        markAutomation(event.destination)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun pickupItems(event: InventoryPickupItemEvent) {
        markAutomation(event.inventory)
    }

    private fun markAutomation(inventory: Inventory) {
        val position = containerPosition(inventory) ?: return
        rollback?.touched?.add(position)
        pendingContainers[position]?.ambiguous = true
    }

    @EventHandler
    fun quit(event: PlayerQuitEvent) {
        inspectors.remove(event.player.uniqueId)
        confirmations.remove(event.player.uniqueId)
    }

    private fun captureContainer(player: Player, inventory: Inventory) {
        val position = containerPosition(inventory) ?: return
        rollback?.touched?.add(position)
        val existing = pendingContainers[position]
        if (existing != null) {
            if (existing.actorId != player.uniqueId || existing.inventory != inventory) existing.ambiguous = true
            return
        }
        if (pendingContainers.size >= 128) {
            historyUnreliable = true
            warn("Too many simultaneous container transactions; some container changes were not recorded.")
            return
        }
        val block = block(position) ?: return
        val pending = PendingContainer(inventory, copyItems(inventory), player.uniqueId, player.name, block.type)
        pendingContainers[position] = pending
        Bukkit.getScheduler().runTask(plugin, Runnable { finishContainer(position, pending) })
    }

    private fun finishContainer(position: GriefPosition, pending: PendingContainer) {
            if (pendingContainers.remove(position) !== pending) return
            val currentBlock = block(position) ?: return
            val currentInventory = containerInventory(currentBlock)
            if (currentBlock.type != pending.material || currentInventory == null || containerPosition(currentInventory) != position) return
            val after = copyItems(currentInventory)
            if (pending.before == after) return
            val detail = itemDetail(pending.before, after)
            if (pending.ambiguous || pending.before.size != after.size) {
                enqueue(GriefEntry(position = position, worldName = currentBlock.world.name, actorId = pending.actorId.toString(), actorName = pending.actorName,
                    kind = "CONTAINER", created = System.currentTimeMillis(), detail = "Ambiguous same-tick activity; $detail", restorable = false))
                return
            }
            try {
                val beforeBytes = encode(pending.before)
                val afterBytes = encode(after)
                enqueue(GriefEntry(position = position, worldName = currentBlock.world.name, actorId = pending.actorId.toString(), actorName = pending.actorName,
                    kind = "CONTAINER", created = System.currentTimeMillis(), beforeState = pending.material.name, afterState = pending.material.name,
                    beforeItems = beforeBytes, afterItems = afterBytes, detail = detail, restorable = true))
            } catch (failure: Exception) {
                warn("A container change could not be serialized and is not rollbackable: ${failure.javaClass.simpleName}")
                enqueue(GriefEntry(position = position, worldName = currentBlock.world.name, actorId = pending.actorId.toString(), actorName = pending.actorName,
                    kind = "CONTAINER", created = System.currentTimeMillis(), detail = "Snapshot failed; $detail", restorable = false))
            }
    }

    private fun record(player: Player, block: Block, kind: String, before: String?, after: String?, detail: String, restorable: Boolean) {
        val position = position(block)
        if (kind == "BREAK" || kind == "PLACE") rollback?.touched?.add(position)
        enqueue(GriefEntry(position = position, worldName = block.world.name, actorId = player.uniqueId.toString(), actorName = player.name,
            kind = kind, created = System.currentTimeMillis(), beforeState = before, afterState = after, detail = detail, restorable = restorable))
    }

    private fun enqueue(entry: GriefEntry) {
        val bytes = entrySize(entry)
        if (buffer.size >= 8192 || outstandingBytes.get() + bytes > 16_777_216L) {
            historyUnreliable = true
            warn("Grief history buffer is full; events are being lost. Check database health and server load.")
            return
        }
        outstandingBytes.addAndGet(bytes)
        buffer.add(entry)
    }

    private fun entrySize(entry: GriefEntry): Long = 512L + (entry.beforeItems?.size ?: 0) + (entry.afterItems?.size ?: 0) + entry.detail.length * 2L

    private fun flush(): CompletableFuture<Unit> {
        if (buffer.isEmpty()) return CompletableFuture.completedFuture(Unit)
        val batch = buffer.toList()
        buffer.clear()
        return history.append(batch).whenComplete { _, failure ->
            outstandingBytes.addAndGet(-batch.sumOf(::entrySize))
            if (failure != null) {
                historyUnreliable = true
                plugin.logger.severe("ADM lost ${batch.size} grief-history records due to a storage failure; rollback is disabled this session. Check database health and backups.")
            }
        }
    }

    private fun applyRollback(actor: CommandActor, filter: GriefFilter, run: RollbackRun, changes: List<ClaimedChange>) {
        val completed = mutableSetOf<Long>()
        val skipped = mutableListOf<Long>()
        val uncertain = mutableListOf<Long>()
        for (change in changes) {
            val entry = change.entry
            val safe = change.newer.all { it in completed } && entry.position !in run.touched && entry.position !in pendingContainers
            if (!safe) {
                skipped.add(entry.id)
                continue
            }
            try {
                if (restore(entry)) completed.add(entry.id) else skipped.add(entry.id)
            } catch (failure: Exception) {
                uncertain.add(entry.id)
                plugin.logger.severe("Grief rollback #${entry.id} had an uncertain outcome and remains claimed: ${failure.javaClass.simpleName}")
            }
        }
        rollback = null
        val detail = "Rollback ${filter.player} radius ${filter.radius} at ${filter.center.world} ${filter.center.x},${filter.center.y},${filter.center.z}: ${completed.size} applied, ${skipped.size} skipped, ${uncertain.size} uncertain (manual review)"
        plugin.logger.info("${actor.name()}: $detail")
        audit.record(AuditEvent(Instant.now(), actor.playerId() ?: UUID(0, 0), actor.name(), UUID(0, 0), filter.player,
            "world", "grief-rollback", mapOf("details" to detail)))
        if (skipped.isEmpty()) messages.send(actor, output("$detail. Check for duplicated items and save/backup the world."))
        else history.release(skipped).whenComplete { _, failure -> scheduler.main(Runnable {
            if (failure != null) messages.send(actor, error("$detail. Some skipped records could not be released; inspect database health."))
            else messages.send(actor, output("$detail. Skipped records were not changed; check for duplicated items."))
        }) }
    }

    private fun restore(entry: GriefEntry): Boolean {
        val block = block(entry.position) ?: return false
        if (entry.kind == "CONTAINER") {
            if (block.type.name != entry.afterState) return false
            val inventory = containerInventory(block) ?: return false
            if (containerPosition(inventory) != entry.position || inventory.viewers.isNotEmpty()) return false
            val before = decode(entry.beforeItems ?: return false)
            val after = decode(entry.afterItems ?: return false)
            if (copyItems(inventory) != after || before.size != inventory.size) return false
            inventory.contents = before.toTypedArray()
            return true
        }
        if (block.state is TileState || block.blockData.asString != entry.afterState) return false
        val data = Bukkit.createBlockData(entry.beforeState ?: return false)
        if (!simple(data)) return false
        block.setBlockData(data, false)
        return true
    }

    private fun showEntries(actor: CommandActor, title: String, entries: List<GriefEntry>) {
        val rows = entries.joinToString("\n") { entry ->
            "#${entry.id} ${Instant.ofEpochMilli(entry.created)} ${entry.actorName} ${entry.kind} ${entry.worldName} ${entry.position.x},${entry.position.y},${entry.position.z}: ${entry.detail}${if (entry.rolledBack) " [rolled back or claimed]" else if (!entry.restorable) " [inspection only]" else ""}"
        }.ifEmpty { "No recorded entries." }
        messages.send(actor, output("$title\n$rows"))
    }

    private fun output(details: String) = ActionResult.success("grief.output", mapOf("details" to details))
    private fun error(details: String) = ActionResult.failure("grief.error", mapOf("details" to details))
    private fun position(block: Block) = GriefPosition(block.world.uid.toString(), block.x, block.y, block.z)
    private fun block(position: GriefPosition): Block? {
        val world = Bukkit.getWorld(UUID.fromString(position.world)) ?: return null
        if (!world.isChunkLoaded(position.x shr 4, position.z shr 4)) return null
        return world.getBlockAt(position.x, position.y, position.z)
    }
    private fun simple(data: org.bukkit.block.data.BlockData) = data !is Bisected && data !is Bed
    private fun containerInventory(block: Block): Inventory? = (block.state as? Container)?.inventory
    private fun containerPosition(inventory: Inventory): GriefPosition? {
        val holder = inventory.holder
        val block = when (holder) {
            is DoubleChest -> (holder.leftSide as? Container)?.block
            is Container -> holder.block
            else -> null
        } ?: return null
        if (block.type !in setOf(Material.CHEST, Material.TRAPPED_CHEST, Material.BARREL)) return null
        return position(block)
    }
    private fun copyItems(inventory: Inventory) = inventory.contents.map { it?.takeUnless { item -> item.type.isAir }?.clone() }
    private fun itemDetail(before: List<ItemStack?>, after: List<ItemStack?>): String = before.indices.filter { it >= after.size || before[it] != after[it] }
        .take(12).joinToString(", ") { slot ->
            fun item(value: ItemStack?) = value?.let { "${it.type} x${it.amount}" } ?: "empty"
            "slot $slot ${item(before[slot])} -> ${item(after.getOrNull(slot))}"
        }.ifEmpty { "Container contents changed" }.take(1000)

    private fun encode(items: List<ItemStack?>): ByteArray = ByteArrayOutputStream().use { output ->
        DataOutputStream(output).use { data ->
            data.writeInt(items.size)
            items.forEach { item ->
                val bytes = item?.serializeAsBytes() ?: byteArrayOf()
                require(bytes.size <= 1_048_576)
                data.writeInt(bytes.size)
                data.write(bytes)
            }
        }
        output.toByteArray().also { require(it.size <= 131_072) }
    }
    private fun decode(bytes: ByteArray): List<ItemStack?> = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        require(bytes.size <= 131_072)
        val size = input.readInt()
        require(size in 0..54)
        List(size) {
            val length = input.readInt()
            require(length in 0..1_048_576)
            if (length == 0) null else ItemStack.deserializeBytes(ByteArray(length).also(input::readFully))
        }
    }
    private fun parseDuration(input: String): Long? {
        val match = Regex("^(\\d{1,7})([smhd])$", RegexOption.IGNORE_CASE).matchEntire(input) ?: return null
        val amount = match.groupValues[1].toLongOrNull() ?: return null
        val unit = when (match.groupValues[2].lowercase()) { "s" -> 1000L; "m" -> 60_000L; "h" -> 3_600_000L; else -> 86_400_000L }
        return (amount * unit).takeIf { it in 1000L..2_592_000_000L }
    }
    private fun warn(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastWarning >= 60_000) {
            lastWarning = now
            plugin.logger.severe(message)
        }
    }
}
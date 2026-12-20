package com.tecnor.adm.inventory

import com.tecnor.adm.api.Storage
import com.tecnor.adm.storage.queryFirst
import com.tecnor.adm.storage.update
import com.tecnor.adm.storage.transaction
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

class OfflineInventoryStore(private val storage: Storage) {
    data class Snapshot(val inventory: MutableList<ItemStack?>, val enderChest: MutableList<ItemStack?>,
                        val timestamp: Long, val originalInventory: ByteArray, val originalEnder: ByteArray)
    data class Encoded(val inventory: ByteArray, val ender: ByteArray, val timestamp: Long)
    data class Pending(val before: ByteArray, val after: ByteArray, val staff: String, val created: Long)
    private val snapshots = storage.localTable("inventory_snapshots")
    private val edits = storage.localTable("inventory_edits")

    fun capture(player: Player) {
        val id = player.uniqueId.toString()
        val inventory = encode(player.inventory.contents.toList())
        val ender = encode(player.enderChest.contents.toList())
        val now = System.currentTimeMillis()
        storage.submit { db -> db.transaction {
            if (db.update("UPDATE $snapshots SET inventory=?,ender_chest=?,created=? WHERE uuid=?", inventory, ender, now, id) == 0)
                db.update("INSERT INTO $snapshots(uuid,inventory,ender_chest,created) VALUES(?,?,?,?)", id, inventory, ender, now)
        } }
    }

    fun load(id: UUID) = storage.submit { db ->
        db.queryFirst("SELECT inventory,ender_chest,created FROM $snapshots WHERE uuid=?", id.toString()) {
            Encoded(it.getBytes(1), it.getBytes(2), it.getLong(3))
        }
    }

    fun decode(value: Encoded) = Snapshot(decodeItems(value.inventory), decodeItems(value.ender), value.timestamp, value.inventory, value.ender)

    fun saveEdited(id: UUID, snapshot: Snapshot, staff: String) {
        val before = pack(snapshot.originalInventory, snapshot.originalEnder)
        val after = pack(encode(snapshot.inventory), encode(snapshot.enderChest))
        if (before.contentEquals(after)) return
        val now = System.currentTimeMillis()
        storage.submit { db -> db.transaction {
            if (db.update("UPDATE $edits SET before_data=?,after_data=?,staff=?,created=? WHERE uuid=?", before, after, staff, now, id.toString()) == 0)
                db.update("INSERT INTO $edits(uuid,before_data,after_data,staff,created) VALUES(?,?,?,?,?)", id.toString(), before, after, staff, now)
        } }
    }

    fun pending(id: UUID) = storage.submit { db -> db.queryFirst("SELECT before_data,after_data,staff,created FROM $edits WHERE uuid=?", id.toString()) {
        Pending(it.getBytes(1), it.getBytes(2), it.getString(3), it.getLong(4))
    } }

    fun complete(id: UUID, edit: Pending) = storage.submit { it.update("DELETE FROM $edits WHERE uuid=? AND created=? AND before_data=? AND after_data=?", id.toString(), edit.created, edit.before, edit.after) }

    fun apply(player: Player, pending: Pending): List<Int> {
        val before = unpack(pending.before).flatMap(::decodeItems)
        val after = unpack(pending.after).flatMap(::decodeItems)
        require(before.size == 68 && after.size == 68) { "Unexpected inventory snapshot shape" }
        val current = player.inventory.contents.toList() + player.enderChest.contents.toList()
        require(current.size == 68) { "Unsupported inventory size" }
        val changed = before.indices.filter { before[it] != after[it] }
        // Reject the whole swap batch on conflict: partial application could duplicate a moved item.
        val conflicts = changed.filter { current[it] != before[it] && current[it] != after[it] }
        if (conflicts.isNotEmpty()) return conflicts
        val allBefore = changed.all { current[it] == before[it] }
        val allAfter = changed.all { current[it] == after[it] }
        if (!allBefore && !allAfter) return changed
        if (allBefore) {
            changed.forEach { slot ->
                if (slot < 41) player.inventory.setItem(slot, after[slot]?.clone())
                else player.enderChest.setItem(slot - 41, after[slot]?.clone())
            }
            player.saveData()
        }
        return emptyList()
    }

    private fun pack(first: ByteArray, second: ByteArray) = ByteArrayOutputStream().use { output ->
        DataOutputStream(output).use { it.writeInt(first.size); it.write(first); it.writeInt(second.size); it.write(second) }
        output.toByteArray()
    }
    private fun unpack(bytes: ByteArray) = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        List(2) { val length = input.readInt(); require(length in 0..8_388_608); ByteArray(length).also(input::readFully) }
    }
    private fun encode(items: List<ItemStack?>) = ByteArrayOutputStream().use { output ->
        DataOutputStream(output).use { data ->
            data.writeInt(items.size)
            items.forEach { item -> val bytes = item?.takeUnless { it.type.isAir }?.serializeAsBytes() ?: byteArrayOf(); data.writeInt(bytes.size); data.write(bytes) }
        }
        output.toByteArray()
    }
    private fun decodeItems(bytes: ByteArray): MutableList<ItemStack?> = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        val count = input.readInt()
        require(count in 0..68)
        MutableList(count) {
            val length = input.readInt()
            require(length in 0..1_048_576)
            if (length == 0) null else ItemStack.deserializeBytes(ByteArray(length).also(input::readFully))
        }
    }
}
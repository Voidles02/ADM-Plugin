package com.tecnor.adm.grief

import com.tecnor.adm.api.Storage
import com.tecnor.adm.storage.query
import com.tecnor.adm.storage.transaction
import com.tecnor.adm.storage.update
import java.sql.ResultSet

data class GriefPosition(val world: String, val x: Int, val y: Int, val z: Int)

data class GriefEntry(
    val id: Long = 0,
    val position: GriefPosition,
    val worldName: String,
    val actorId: String,
    val actorName: String,
    val kind: String,
    val created: Long,
    val beforeState: String? = null,
    val afterState: String? = null,
    val beforeItems: ByteArray? = null,
    val afterItems: ByteArray? = null,
    val detail: String,
    val restorable: Boolean = false,
    val rolledBack: Boolean = false
)

data class GriefFilter(val center: GriefPosition, val player: String, val since: Long, val radius: Int)
data class ClaimedChange(val entry: GriefEntry, val newer: List<Long>)
data class RollbackSelection(val tooMany: Boolean, val changes: List<ClaimedChange>)

class GriefHistory(private val storage: Storage) {
    private val summaryColumns = "id,world_id,world_name,x,y,z,actor_id,actor_name,kind,created,before_state,after_state,NULL AS before_items,NULL AS after_items,detail,restorable,rolled_back"

    fun append(entries: List<GriefEntry>) = storage.submit { db -> db.transaction {
        db.prepareStatement("INSERT INTO grief_history(server_id,world_id,world_name,x,y,z,actor_id,actor_name,kind,created,before_state,after_state,before_items,after_items,detail,restorable,rolled_back) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use { statement ->
            for (entry in entries) {
                val values = listOf(storage.serverId, entry.position.world, entry.worldName, entry.position.x, entry.position.y,
                    entry.position.z, entry.actorId, entry.actorName, entry.kind, entry.created, entry.beforeState, entry.afterState,
                    entry.beforeItems, entry.afterItems, entry.detail.take(1000), entry.restorable, false)
                values.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
                statement.addBatch()
            }
            statement.executeBatch()
        }
        Unit
    } }

    fun inspect(positions: List<GriefPosition>) = storage.submit { db ->
        val clauses = positions.joinToString(" OR ") { "(world_id=? AND x=? AND y=? AND z=?)" }
        val params = mutableListOf<Any?>(storage.serverId)
        positions.forEach { params.addAll(listOf(it.world, it.x, it.y, it.z)) }
        db.query("SELECT $summaryColumns FROM grief_history WHERE server_id=? AND ($clauses) ORDER BY id DESC LIMIT 20", *params.toTypedArray(), read = ::read)
    }

    fun search(filter: GriefFilter, page: Int) = storage.submit { db ->
        val (where, params) = conditions(filter)
        db.query("SELECT $summaryColumns FROM grief_history WHERE $where ORDER BY id DESC LIMIT 10 OFFSET ?",
            *(params + (page - 1) * 10).toTypedArray(), read = ::read)
    }

    fun claim(filter: GriefFilter) = storage.submit { db -> db.transaction {
        val (where, params) = conditions(filter)
        val entries = db.query("SELECT * FROM grief_history WHERE $where AND restorable=TRUE AND rolled_back=FALSE ORDER BY id DESC LIMIT 201",
            *params.toTypedArray(), read = ::read)
        if (entries.size > 200) return@transaction RollbackSelection(true, emptyList())
        val changes = entries.map { entry ->
            val p = entry.position
            val newer = db.query("SELECT id FROM grief_history WHERE server_id=? AND world_id=? AND x=? AND y=? AND z=? AND id>? AND rolled_back=FALSE AND kind IN ('BREAK','PLACE','EXPLODE','CONTAINER') ORDER BY id DESC LIMIT 201",
                storage.serverId, p.world, p.x, p.y, p.z, entry.id) { it.getLong(1) }
            ClaimedChange(entry, newer)
        }
        entries.forEach { entry ->
            check(db.update("UPDATE grief_history SET rolled_back=TRUE WHERE id=? AND server_id=? AND rolled_back=FALSE", entry.id, storage.serverId) == 1) {
                "Rollback history was claimed concurrently"
            }
        }
        RollbackSelection(false, changes)
    } }

    fun release(ids: List<Long>) = storage.submit { db -> db.transaction {
        ids.forEach { db.update("UPDATE grief_history SET rolled_back=FALSE WHERE id=? AND server_id=?", it, storage.serverId) }
    } }

    private fun conditions(filter: GriefFilter): Pair<String, List<Any?>> {
        val p = filter.center
        val radius = filter.radius
        val params = mutableListOf<Any?>(storage.serverId, p.world, filter.since,
            p.x - radius, p.x + radius, p.y - radius, p.y + radius, p.z - radius, p.z + radius,
            p.x, p.x, p.y, p.y, p.z, p.z, radius * radius)
        var where = "server_id=? AND world_id=? AND created>=? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND z BETWEEN ? AND ? AND ((CAST(x AS BIGINT)-?)*(CAST(x AS BIGINT)-?)+(CAST(y AS BIGINT)-?)*(CAST(y AS BIGINT)-?)+(CAST(z AS BIGINT)-?)*(CAST(z AS BIGINT)-?))<=?"
        if (filter.player != "*") {
            where += " AND (LOWER(actor_name)=LOWER(?) OR actor_id=?)"
            params.add(filter.player)
            params.add(filter.player)
        }
        return where to params
    }

    private fun read(row: ResultSet) = GriefEntry(
        id = row.getLong("id"),
        position = GriefPosition(row.getString("world_id"), row.getInt("x"), row.getInt("y"), row.getInt("z")),
        worldName = row.getString("world_name"), actorId = row.getString("actor_id"), actorName = row.getString("actor_name"),
        kind = row.getString("kind"), created = row.getLong("created"), beforeState = row.getString("before_state"),
        afterState = row.getString("after_state"), beforeItems = row.getBytes("before_items"), afterItems = row.getBytes("after_items"),
        detail = row.getString("detail"), restorable = row.getBoolean("restorable"), rolledBack = row.getBoolean("rolled_back")
    )
}
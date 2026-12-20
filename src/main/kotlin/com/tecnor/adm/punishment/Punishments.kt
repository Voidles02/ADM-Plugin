package com.tecnor.adm.punishment

import com.tecnor.adm.api.CommandActor
import com.tecnor.adm.api.Storage
import com.tecnor.adm.api.StoredPlayer
import com.tecnor.adm.storage.query
import com.tecnor.adm.storage.transaction
import com.tecnor.adm.storage.update
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Statement
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Punishment(val id: Long, val target: UUID, val kind: String, val reason: String,
                      val created: Long, val expires: Long?, val revoked: Long?, val staff: String, val scope: String = "global") {
    fun active(now: Long = System.currentTimeMillis()) = revoked == null && (expires == null || expires > now)
}

fun ResultSet.punishment() = Punishment(getLong("id"), UUID.fromString(getString("target")), getString("kind"),
    getString("reason"), getLong("created"), getObject("expires")?.let { getLong("expires") },
    getObject("revoked")?.let { getLong("revoked") }, getString("staff_name"), getString("scope"))

fun durationMillis(input: String): Long? {
    if (input.length !in 2..64) return null
    val parts = Regex("([1-9][0-9]*)([smhdw])").findAll(input).toList()
    if (parts.joinToString("") { it.value } != input || parts.isEmpty()) return null
    return runCatching {
        parts.fold(0L) { total, part ->
            val unit = when (part.groupValues[2]) {
                "s" -> 1000L
                "m" -> 60_000L
                "h" -> 3_600_000L
                "d" -> 86_400_000L
                else -> 604_800_000L
            }
            Math.addExact(total, Math.multiplyExact(part.groupValues[1].toLong(), unit))
        }
    }.getOrNull()
}

fun escalationFor(count: Int, rules: List<Escalation>) = rules.firstOrNull { it.count == count }

data class Escalation(val count: Int, val kind: String, val duration: Long)

class Punishments(val storage: Storage) {
    val mutes = ConcurrentHashMap<UUID, Punishment>()
    val worlds = ConcurrentHashMap<UUID, String>()
    val muteSets = ConcurrentHashMap<UUID, List<Punishment>>()
    @Volatile var changeNotifier: (() -> Unit)? = null

    fun cachedMute(id: UUID): Punishment? = muteSets[id].orEmpty().firstOrNull {
        it.active() && scopeMatches(it.scope, storage.serverId, worlds[id])
    } ?: mutes[id]?.takeIf { it.active() && scopeMatches(it.scope, storage.serverId, worlds[id]) }

    fun cache(id: UUID, rows: List<Punishment>) {
        muteSets[id] = rows
        val current = rows.firstOrNull { it.active() && scopeMatches(it.scope, storage.serverId, worlds[id]) }
        if (current == null) mutes.remove(id) else mutes[id] = current
    }

    fun allMutes(db: Connection, id: UUID) = db.query("SELECT * FROM punishments WHERE target=? AND kind='MUTE' AND revoked IS NULL AND (expires IS NULL OR expires>?) ORDER BY id DESC LIMIT 256",
        id.toString(), System.currentTimeMillis()) { it.punishment() }

    fun changed(db: Connection) {
        db.update("INSERT INTO adm_sync(server_id,created) VALUES(?,?)", storage.serverId, System.currentTimeMillis())
        changeNotifier?.invoke()
    }

    fun active(db: Connection, id: UUID, kind: String, world: String? = worlds[id]): Punishment? = db.query(
        "SELECT * FROM punishments WHERE target=? AND kind=? AND revoked IS NULL AND (expires IS NULL OR expires>?) AND (scope='global' OR scope=? OR scope=?) ORDER BY id DESC LIMIT 1",
        id.toString(), kind, System.currentTimeMillis(), "server:${storage.serverId}", "world:${world.orEmpty()}") { it.punishment() }.firstOrNull()

    fun apply(target: StoredPlayer, actor: CommandActor, kind: String, reason: String, duration: Long?,
              escalations: List<Escalation>, scope: String = "global") = storage.submit { db -> db.transaction {
        val actions = mutableListOf<Punishment>()
        fun add(type: String, time: Long?) {
            val now = System.currentTimeMillis()
            val expires = time?.let { Math.addExact(now, it) }
            if (type in listOf("MUTE", "BAN", "IPBAN")) {
                db.update("UPDATE punishments SET revoked=? WHERE target=? AND kind=? AND scope=? AND revoked IS NULL", now, target.id.toString(), type, scope)
            }
            val id = db.prepareStatement(
                "INSERT INTO punishments(target,target_name,ip,kind,reason,staff,staff_name,created,expires,scope) VALUES(?,?,?,?,?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS
            ).use { statement ->
                listOf(target.id.toString(), target.name, if (type == "IPBAN") target.ip else null, type, reason,
                    actor.playerId()?.toString() ?: "CONSOLE", actor.name(), now, expires, scope).forEachIndexed { index, value ->
                    statement.setObject(index + 1, value)
                }
                statement.executeUpdate()
                statement.generatedKeys.use { keys ->
                    check(keys.next()) { "Punishment insert did not return an ID" }
                    keys.getLong(1)
                }
            }
            actions.add(db.query("SELECT * FROM punishments WHERE id=?", id) { it.punishment() }.first())
        }
        add(kind, duration)
        if (kind == "WARN") {
            val count = db.query("SELECT COUNT(*) FROM punishments WHERE target=? AND kind='WARN' AND scope=? AND cleared=FALSE", target.id.toString(), scope) { it.getInt(1) }.first()
            escalationFor(count, escalations)?.takeUnless { scope.startsWith("world:") && it.kind == "BAN" }?.let { add(it.kind, it.duration) }
        }
        changed(db)
        actions
    } }
}
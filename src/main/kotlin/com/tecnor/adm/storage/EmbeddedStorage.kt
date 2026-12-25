package com.tecnor.adm.storage

import com.tecnor.adm.api.Storage
import com.tecnor.adm.api.StorageHealth
import com.tecnor.adm.api.StoredPlayer
import com.tecnor.adm.api.StorageTaskScope
import org.bukkit.plugin.java.JavaPlugin
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.logging.Level

class EmbeddedStorage(private val plugin: JavaPlugin) : Storage {
    override val backend = plugin.config.getString("storage.type", "h2")!!.lowercase()
    override val serverId = plugin.config.getString("server-id") ?: "local"
    @Volatile var lastSyncAt = 0L
    override val syncLagMs get() = if (backend == "mysql") if (lastSyncAt == 0L) -1L else System.currentTimeMillis() - lastSyncAt else 0L
    override fun localTable(name: String): String {
        require(name in setOf("frozen", "staff_snapshots", "inventory_snapshots", "inventory_edits"))
        return if (backend == "mysql") "${name}_${serverId.replace('-', '_')}" else name
    }
    private val jdbcUrl = if (backend == "mysql") plugin.config.getString("storage.mysql.url", "jdbc:mysql://localhost:3306/adm?connectTimeout=3000&socketTimeout=5000")!! else ""
    private val username = plugin.config.getString("storage.mysql.username", "adm")!!
    private val password = plugin.config.getString("storage.mysql.password", "")!!
    @Volatile override var health = StorageHealth("STARTING")
        private set
    @Volatile private var connectionAvailable = false
    private var connection: Connection? = null
    private val pending = ConcurrentHashMap<String, Int>()
    private val failureLogs = LinkedHashMap<String, Pair<Long, Int>>()
    override val pendingTasks: Int get() = pending.values.sum()
    override fun pendingByModule(): Map<String, Int> = pending.toMap()

    private fun admitted(module: String) { pending.compute(module) { _, count -> (count ?: 0) + 1 } }
    private fun finished(module: String) { pending.computeIfPresent(module) { _, count -> if (count <= 1) null else count - 1 } }
    private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(128),
        { task -> Thread({
            try { task.run() } finally {
                connectionAvailable = false
                runCatching { connection?.close() }
            }
        }, "ADM-database").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    val ready = CompletableFuture<Boolean>()

    init {
        admitted("storage")
        executor.execute {
            val start = System.nanoTime()
            try {
                val directory = plugin.dataFolder.toPath()
                Files.createDirectories(directory)
                require(backend in setOf("h2", "mysql")) { "storage.type must be h2 or mysql" }
                require(serverId.matches(Regex("[a-zA-Z0-9_-]{1,36}"))) { "server-id must have 1-36 letters, numbers, hyphens or underscores" }
                val driver = if (backend == "mysql") "com.mysql.cj.jdbc.Driver" else "org.h2.Driver"
                try {
                    Class.forName(driver, true, javaClass.classLoader)
                } catch (missing: ClassNotFoundException) {
                    plugin.logger.severe("ADM cannot start storage: $driver is missing. Check the Paper library loader and Maven Central connectivity.")
                    throw missing
                }
                val databasePath = directory.resolve("adm").toAbsolutePath().normalize()
                val database = if (backend == "mysql") DriverManager.getConnection(jdbcUrl, username, password) else DriverManager.getConnection(
                    "jdbc:h2:file:$databasePath;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=3000;CACHE_SIZE=2048;WRITE_DELAY=0")
                connection = database
                if (backend == "mysql") {
                    check(database.queryFirst("SELECT GET_LOCK('adm_schema_migration',3)") { it.getInt(1) } == 1) { "Another ADM migration is running; retry startup" }
                    try { migrateMysql(database); migrateShared(database) }
                    finally { database.queryFirst("SELECT RELEASE_LOCK('adm_schema_migration')") { it.getInt(1) } }
                } else { migrate(database); migrateShared(database) }
                database.update("CREATE TEMPORARY TABLE adm_startup_probe(probe_value INTEGER NOT NULL)")
                database.transaction {
                    database.update("INSERT INTO adm_startup_probe(probe_value) VALUES(1)")
                    check(database.update("UPDATE adm_startup_probe SET probe_value=2 WHERE probe_value=1") == 1)
                    check(database.queryFirst("SELECT probe_value FROM adm_startup_probe") { it.getInt(1) } == 2)
                    database.update("DELETE FROM adm_startup_probe")
                }
                database.update("DROP TABLE adm_startup_probe")
                connectionAvailable = true
                plugin.logger.info("ADM $backend connected; server-id=$serverId; migrations and JDBC read/write self-check passed")
                success(start)
                ready.complete(true)
            } catch (failure: Throwable) {
                failed(failure)
                connectionAvailable = false
                runCatching { connection?.close() }
                connection = null
                ready.complete(false)
            } finally {
                finished("storage")
            }
        }
    }

    private fun migrate(db: Connection) {
        db.update("CREATE TABLE IF NOT EXISTS adm_schema(version INTEGER NOT NULL)")
        val storedVersion = db.queryFirst("SELECT version FROM adm_schema") { it.getInt(1) }
        if (storedVersion == null) db.update("INSERT INTO adm_schema(version) VALUES(0)")
        var version = storedVersion ?: 0
        require(version <= 9) { "Database schema $version is newer than this ADM version" }
        if (version < 1) db.transaction {
            db.update("CREATE TABLE IF NOT EXISTS players(uuid VARCHAR(36) PRIMARY KEY, name VARCHAR(16) NOT NULL, ip VARCHAR(45) NOT NULL, first_login BIGINT NOT NULL, last_login BIGINT NOT NULL, player_rank INTEGER NOT NULL DEFAULT 0, immune BOOLEAN NOT NULL DEFAULT FALSE)")
            db.update("CREATE TABLE IF NOT EXISTS names(name VARCHAR_IGNORECASE(16) NOT NULL, uuid VARCHAR(36) NOT NULL REFERENCES players(uuid), first_seen BIGINT NOT NULL, last_seen BIGINT NOT NULL, PRIMARY KEY(name,uuid))")
            db.update("CREATE INDEX IF NOT EXISTS names_lookup ON names(name,last_seen DESC)")
            db.update("CREATE INDEX IF NOT EXISTS players_ip ON players(ip)")
            db.update("CREATE TABLE IF NOT EXISTS punishments(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, target VARCHAR(36) NOT NULL, target_name VARCHAR(255) NOT NULL, ip VARCHAR(45), kind VARCHAR(16) NOT NULL, reason TEXT NOT NULL, staff VARCHAR(36) NOT NULL, staff_name VARCHAR(255) NOT NULL, created BIGINT NOT NULL, expires BIGINT, revoked BIGINT, cleared BOOLEAN NOT NULL DEFAULT FALSE)")
            db.update("CREATE INDEX IF NOT EXISTS punishment_target ON punishments(target,created DESC)")
            db.update("CREATE INDEX IF NOT EXISTS punishment_ip ON punishments(ip,kind)")
            db.update("UPDATE adm_schema SET version=1")
        }
        version = maxOf(version, 1)
        if (version < 2) db.transaction {
            db.update("CREATE TABLE IF NOT EXISTS frozen(uuid VARCHAR(36) PRIMARY KEY, staff VARCHAR(36) NOT NULL, created BIGINT NOT NULL)")
            db.update("CREATE TABLE IF NOT EXISTS staff_snapshots(uuid VARCHAR(36) PRIMARY KEY, data BLOB NOT NULL, created BIGINT NOT NULL)")
            db.update("UPDATE adm_schema SET version=2")
        }
        version = maxOf(version, 2)
        if (version < 3) db.transaction {
            db.update("CREATE TABLE IF NOT EXISTS reports(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, reporter VARCHAR(36) NOT NULL, reporter_name VARCHAR(16) NOT NULL, target VARCHAR(36) NOT NULL, target_name VARCHAR(16) NOT NULL, reason TEXT NOT NULL, created BIGINT NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'OPEN', claimed_by VARCHAR(255), closed_by VARCHAR(255))")
            db.update("CREATE INDEX IF NOT EXISTS report_order ON reports(created DESC,id DESC)")
            db.update("CREATE TABLE IF NOT EXISTS audit(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, staff VARCHAR(36) NOT NULL, staff_name VARCHAR_IGNORECASE(255) NOT NULL, target VARCHAR(36) NOT NULL, target_name VARCHAR_IGNORECASE(255) NOT NULL, action VARCHAR_IGNORECASE(255) NOT NULL, details TEXT NOT NULL, created BIGINT NOT NULL, source VARCHAR(32) NOT NULL)")
            db.update("CREATE INDEX IF NOT EXISTS audit_time ON audit(created DESC,id DESC)")
            db.update("CREATE INDEX IF NOT EXISTS audit_staff ON audit(staff_name,created DESC)")
            db.update("CREATE INDEX IF NOT EXISTS audit_target ON audit(target_name,created DESC)")
            db.update("CREATE INDEX IF NOT EXISTS audit_action ON audit(action,created DESC)")
            db.update("UPDATE adm_schema SET version=3")
        }
        version = maxOf(version, 3)
        if (version < 4) db.transaction {
            db.update("CREATE TABLE IF NOT EXISTS hud_preferences(uuid VARCHAR(36) PRIMARY KEY,sounds BOOLEAN NOT NULL DEFAULT TRUE,confirmations BOOLEAN NOT NULL DEFAULT TRUE,compact BOOLEAN NOT NULL DEFAULT FALSE)")
            db.update("UPDATE adm_schema SET version=4")
        }
    }

    private fun migrateMysql(db: Connection) {
        db.update("CREATE TABLE IF NOT EXISTS adm_schema(version INTEGER NOT NULL)")
        val version = db.queryFirst("SELECT version FROM adm_schema") { it.getInt(1) }
        require((version ?: 0) <= 9) { "Database schema is newer than this ADM version" }
        if (version == null) db.update("INSERT INTO adm_schema(version) VALUES(4)")
        val identity = "BIGINT AUTO_INCREMENT PRIMARY KEY"
        db.update("CREATE TABLE IF NOT EXISTS players(uuid VARCHAR(36) PRIMARY KEY,name VARCHAR(64) NOT NULL,ip VARCHAR(45) NOT NULL,first_login BIGINT NOT NULL,last_login BIGINT NOT NULL,player_rank INTEGER NOT NULL DEFAULT 0,immune BOOLEAN NOT NULL DEFAULT FALSE,INDEX players_ip(ip))")
        db.update("CREATE TABLE IF NOT EXISTS names(name VARCHAR(64) NOT NULL,uuid VARCHAR(36) NOT NULL,first_seen BIGINT NOT NULL,last_seen BIGINT NOT NULL,PRIMARY KEY(name,uuid),INDEX names_lookup(name,last_seen))")
        db.update("CREATE TABLE IF NOT EXISTS punishments(id $identity,target VARCHAR(36) NOT NULL,target_name VARCHAR(255) NOT NULL,ip VARCHAR(45),kind VARCHAR(16) NOT NULL,reason TEXT NOT NULL,staff VARCHAR(36) NOT NULL,staff_name VARCHAR(255) NOT NULL,created BIGINT NOT NULL,expires BIGINT,revoked BIGINT,cleared BOOLEAN NOT NULL DEFAULT FALSE,INDEX punishment_target(target,created),INDEX punishment_ip(ip,kind))")
        db.update("CREATE TABLE IF NOT EXISTS ${localTable("frozen")}(uuid VARCHAR(36) PRIMARY KEY,staff VARCHAR(36) NOT NULL,created BIGINT NOT NULL)")
        db.update("CREATE TABLE IF NOT EXISTS ${localTable("staff_snapshots")}(uuid VARCHAR(36) PRIMARY KEY,data LONGBLOB NOT NULL,created BIGINT NOT NULL)")
        db.update("CREATE TABLE IF NOT EXISTS reports(id $identity,reporter VARCHAR(36) NOT NULL,reporter_name VARCHAR(64) NOT NULL,target VARCHAR(36) NOT NULL,target_name VARCHAR(64) NOT NULL,reason TEXT NOT NULL,created BIGINT NOT NULL,status VARCHAR(16) NOT NULL DEFAULT 'OPEN',claimed_by VARCHAR(255),closed_by VARCHAR(255),INDEX report_order(created,id))")
        db.update("CREATE TABLE IF NOT EXISTS audit(id $identity,staff VARCHAR(36) NOT NULL,staff_name VARCHAR(255) NOT NULL,target VARCHAR(36) NOT NULL,target_name VARCHAR(255) NOT NULL,action VARCHAR(255) NOT NULL,details TEXT NOT NULL,created BIGINT NOT NULL,source VARCHAR(32) NOT NULL,INDEX audit_time(created,id),INDEX audit_staff(staff_name,created),INDEX audit_target(target_name,created),INDEX audit_action(action,created))")
        db.update("CREATE TABLE IF NOT EXISTS hud_preferences(uuid VARCHAR(36) PRIMARY KEY,sounds BOOLEAN NOT NULL DEFAULT TRUE,confirmations BOOLEAN NOT NULL DEFAULT TRUE,compact BOOLEAN NOT NULL DEFAULT FALSE)")
    }

    private fun migrateShared(db: Connection) {
        val identity = if (backend == "mysql") "BIGINT AUTO_INCREMENT PRIMARY KEY" else "BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY"
        db.update("CREATE TABLE IF NOT EXISTS adm_sync(id $identity,server_id VARCHAR(36) NOT NULL,created BIGINT NOT NULL)")
        if (backend == "h2") {
            db.update("ALTER TABLE players ALTER COLUMN name VARCHAR(64)")
            db.update("ALTER TABLE names ALTER COLUMN name VARCHAR_IGNORECASE(64)")
            db.update("ALTER TABLE reports ALTER COLUMN reporter_name VARCHAR(64)")
            db.update("ALTER TABLE reports ALTER COLUMN target_name VARCHAR(64)")
        }
        db.update("UPDATE adm_schema SET version=5 WHERE version<5")
        ensureColumn(db, "punishments", "scope", "VARCHAR(80) NOT NULL DEFAULT 'global'")
        ensureColumn(db, "punishments", "import_key", "VARCHAR(190)")
        ensureColumn(db, "punishments", "origin", "VARCHAR(32) NOT NULL DEFAULT 'command'")
        ensureIndex(db, "punishments", "punishment_scope", "target,kind,scope,revoked")
        ensureIndex(db, "punishments", "punishment_active", "kind,revoked,expires")
        ensureIndex(db, "punishments", "punishment_import", "import_key", true)
        ensureIndex(db, "adm_sync", "sync_created", "created")
        db.update("UPDATE adm_schema SET version=6 WHERE version<6")
        val blob = if (backend == "mysql") "LONGBLOB" else "BLOB"
        db.update("CREATE TABLE IF NOT EXISTS ${localTable("inventory_snapshots")}(uuid VARCHAR(36) PRIMARY KEY,inventory $blob NOT NULL,ender_chest $blob NOT NULL,created BIGINT NOT NULL)")
        db.update("CREATE TABLE IF NOT EXISTS ${localTable("inventory_edits")}(uuid VARCHAR(36) PRIMARY KEY,before_data $blob NOT NULL,after_data $blob NOT NULL,staff VARCHAR(255) NOT NULL,created BIGINT NOT NULL)")
        db.update("UPDATE adm_schema SET version=7 WHERE version<7")
        db.update("CREATE TABLE IF NOT EXISTS appeals(id $identity,target VARCHAR(36) NOT NULL,target_name VARCHAR(255) NOT NULL,punishment BIGINT NOT NULL,message TEXT NOT NULL,created BIGINT NOT NULL,status VARCHAR(16) NOT NULL,claimed_by VARCHAR(255),resolution TEXT)")
        ensureColumn(db, "appeals", "processing_since", "BIGINT NOT NULL DEFAULT 0")
        ensureIndex(db, "appeals", "appeal_order", "created,id")
        db.update("UPDATE appeals SET status='ACCEPTED' WHERE status='PROCESSING' AND punishment IN (SELECT id FROM punishments WHERE revoked IS NOT NULL)")
        db.update("UPDATE appeals SET status='CLAIMED' WHERE status='PROCESSING' AND processing_since<?", System.currentTimeMillis() - 300_000)
        db.update("UPDATE adm_schema SET version=8 WHERE version<8")
        db.update("CREATE TABLE IF NOT EXISTS grief_history(id $identity,server_id VARCHAR(36) NOT NULL,world_id VARCHAR(36) NOT NULL,world_name VARCHAR(128) NOT NULL,x INTEGER NOT NULL,y INTEGER NOT NULL,z INTEGER NOT NULL,actor_id VARCHAR(36) NOT NULL,actor_name VARCHAR(64) NOT NULL,kind VARCHAR(20) NOT NULL,created BIGINT NOT NULL,before_state TEXT,after_state TEXT,before_items $blob,after_items $blob,detail VARCHAR(1000) NOT NULL,restorable BOOLEAN NOT NULL,rolled_back BOOLEAN NOT NULL DEFAULT FALSE)")
        ensureIndex(db, "grief_history", "grief_area", "server_id,world_id,x,y,z,id")
        ensureIndex(db, "grief_history", "grief_time", "server_id,world_id,created,id")
        ensureIndex(db, "grief_history", "grief_actor", "server_id,actor_id,created,id")
        db.update("UPDATE adm_schema SET version=9 WHERE version<9")
    }

    private fun hasColumn(db: Connection, table: String, column: String) = db.metaData.getColumns(db.catalog, null,
        if (backend == "h2") table.uppercase() else table, if (backend == "h2") column.uppercase() else column).use { it.next() }

    private fun ensureColumn(db: Connection, table: String, column: String, definition: String) {
        if (hasColumn(db, table, column)) return
        try { db.update("ALTER TABLE $table ADD COLUMN $column $definition") }
        catch (failure: java.sql.SQLException) { if (!hasColumn(db, table, column)) throw failure }
    }

    private fun ensureIndex(db: Connection, table: String, name: String, columns: String, unique: Boolean = false) {
        fun exists() = db.metaData.getIndexInfo(db.catalog, null, if (backend == "h2") table.uppercase() else table, false, false).use { rows ->
            var found = false
            while (rows.next()) if (rows.getString("INDEX_NAME").equals(name, true)) found = true
            found
        }
        if (exists()) return
        try { db.update("CREATE ${if (unique) "UNIQUE " else ""}INDEX $name ON $table($columns)") }
        catch (failure: java.sql.SQLException) { if (!exists()) throw failure }
    }

    override fun <T> submit(work: (Connection) -> T): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        if (ready.isDone && !connectionAvailable) {
            future.completeExceptionally(IllegalStateException("Embedded storage is unavailable: ${health.lastError.ifBlank { health.state }}"))
            return future
        }
        val module = StorageTaskScope.current()
        val source = com.tecnor.adm.api.ActionOrigin.current()
        val task = DatabaseTask(module, source, work, future)
        admitted(module)
        try {
            executor.execute(task)
        } catch (failure: RejectedExecutionException) {
            failed(failure)
            task.reject(failure)
        }
        return future
    }

    private inner class DatabaseTask<T>(
        private val module: String,
        private val source: String,
        work: (Connection) -> T,
        private val future: CompletableFuture<T>
    ) : Runnable {
        private var work: ((Connection) -> T)? = work
        private val start = System.nanoTime()

        override fun run() {
            val operation = work ?: return
            work = null
            StorageTaskScope.within(module) {
                com.tecnor.adm.api.ActionOrigin.within(source) {
                    if (connectionAvailable) {
                        try {
                            val db = connection ?: error("Embedded database connection unavailable")
                            val result = operation(db)
                            success(start)
                            future.complete(result)
                        } catch (failure: Throwable) {
                            failed(failure)
                            if (runCatching { connection?.isClosed != false }.getOrDefault(true)) connectionAvailable = false
                            future.completeExceptionally(failure)
                        } finally { finished(module) }
                    } else {
                        future.completeExceptionally(IllegalStateException("Embedded storage is unavailable: ${health.lastError.ifBlank { health.state }}"))
                        finished(module)
                    }
                }
            }
        }

        fun reject(failure: Throwable) {
            work = null
            finished(module)
            future.completeExceptionally(failure)
        }
    }

    override fun resolve(input: String): CompletableFuture<StoredPlayer?> = submit { db ->
        val id = runCatching { UUID.fromString(input).toString() }.getOrNull()
        if (id != null) db.queryFirst("SELECT * FROM players WHERE uuid=?", id) { it.storedPlayer() }
        else db.queryFirst("SELECT p.* FROM names n JOIN players p ON n.uuid=p.uuid WHERE LOWER(n.name)=LOWER(?) ORDER BY n.last_seen DESC LIMIT 1", input) { it.storedPlayer() }
    }

    private fun success(start: Long) {
        health = StorageHealth("CONNECTED", System.currentTimeMillis(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), health.lastError)
    }

    private fun failed(failure: Throwable) {
        health = health.copy(state = "FAILED", lastError = failure.javaClass.simpleName)
        val signature = "${failure.javaClass.name}:${failure.message.orEmpty()}"
        val now = System.currentTimeMillis()
        val suppressed = synchronized(failureLogs) {
            val previous = failureLogs[signature]
            if (previous == null || now - previous.first >= 60_000) {
                failureLogs[signature] = now to 0
                while (failureLogs.size > 64) failureLogs.remove(failureLogs.keys.first())
                previous?.second ?: 0
            } else {
                failureLogs[signature] = previous.first to previous.second + 1
                null
            }
        }
        if (suppressed != null) {
            val detail = if (suppressed == 0) "" else " ($suppressed identical failures suppressed in the last minute)"
            plugin.logger.severe("ADM database operation failed$detail: ${failure.javaClass.simpleName}. Check backend availability and schema; credentials are not logged.")
        }
    }

    override fun reportFailure(failure: Throwable) { failed(failure) }

    override fun close() { closeWithin(5000) }

    fun closeWithin(milliseconds: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds.coerceAtLeast(0))
        executor.shutdown()
        try {
            if (!executor.awaitTermination((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)) {
                plugin.logger.severe("ADM database did not flush within the shutdown deadline")
                rejectQueuedTasks()
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            rejectQueuedTasks()
        }
        health = health.copy(state = "CLOSED")
        pending.clear()
    }

    private fun rejectQueuedTasks() {
        val failure = RejectedExecutionException("ADM database closed before queued work could run")
        executor.shutdownNow().forEach { task ->
            if (task is EmbeddedStorage.DatabaseTask<*>) task.reject(failure)
        }
    }
}
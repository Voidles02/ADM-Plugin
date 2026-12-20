package com.tecnor.adm.service

import com.tecnor.adm.api.*
import com.tecnor.adm.core.PermissionService
import com.tecnor.adm.core.SchedulerHelper
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.module.ModuleManager
import com.tecnor.adm.punishment.*
import com.tecnor.adm.settings.ConfigService
import com.tecnor.adm.storage.*
import org.bukkit.plugin.java.JavaPlugin
import java.nio.file.Files
import java.sql.DriverManager
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class ImportService(plugin: JavaPlugin, modules: ModuleManager, permissions: PermissionService,
                    private val settings: ConfigService, private val messages: MessageService,
                    private val punishments: Punishments) : ServiceSupport(plugin, modules, permissions) {
    override val id = "imports"
    override val commands = emptyList<com.tecnor.adm.module.CommandSpec>()
    override val coreCommands = listOf("import")
    private val busy = AtomicBoolean()
    private val scheduler = SchedulerHelper(plugin)
    private val root = plugin.server.worldContainer.toPath().toAbsolutePath().normalize()

    override fun execute(actor: CommandActor, command: String, arguments: String): ActionResult {
        check(actor, command, "adm.admin.import")?.let { return it }
        val args = words(arguments)
        if (args.size !in 1..2 || args[0] !in listOf("vanilla", "litebans", "legacy-adm") || args.getOrNull(1) !in listOf(null, "dry-run", "apply"))
            return usage("/adm import <vanilla|litebans|legacy-adm> [dry-run|apply]")
        if (args[0] == "legacy-adm") return ActionResult.failure("imports.legacy-unsafe")
        if (!busy.compareAndSet(false, true)) return ActionResult.failure("imports.busy")
        val dry = args.getOrNull(1) != "apply"
        val snapshot = settings.current()
        punishments.storage.submit { db ->
            val records = if (args[0] == "vanilla") listOf("banned-players.json", "banned-ips.json").flatMap { filename ->
                val file = root.resolve(filename)
                if (!Files.isRegularFile(file)) emptyList() else {
                    require(Files.size(file) <= 16 * 1024 * 1024) { "Import file exceeds 16 MiB" }
                    parseVanillaImport(Files.readString(file), filename == "banned-ips.json")
                }
            } else {
                require(snapshot.value("import.litebans.enabled") == true) { "LiteBans import is disabled" }
                fun config(key: String) = snapshot.value("import.litebans.$key") as? String ?: error("Missing LiteBans mapping: $key")
                fun identifier(key: String) = config(key).also { require(it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))) { "Invalid JDBC column mapping" } }
                DriverManager.getConnection(config("url"), config("username"), config("password")).use { source ->
                    source.isReadOnly = true
                    val table = identifier("table")
                    val kind = (snapshot.value("import.litebans.kind") as? String ?: "BAN").uppercase()
                    require(kind in listOf("BAN", "MUTE", "WARN", "IPBAN")) { "Invalid mapped punishment kind" }
                    val columns = listOf("uuid", "name", "reason", "staff", "created", "expires", "id", "active").associateWith { identifier("columns.$it") }
                    val ipColumn = if (kind == "IPBAN") identifier("columns.ip") else null
                    source.createStatement().use { statement ->
                        statement.queryTimeout = 10
                        statement.maxRows = 100_001
                        statement.executeQuery("SELECT ${(columns.values + listOfNotNull(ipColumn)).joinToString(",")} FROM $table WHERE ${columns.getValue("active")}=TRUE").use { rows ->
                            buildList {
                                while (rows.next()) {
                                    require(size < 100_000) { "Import exceeds 100000 rows" }
                                    val uuid = UUID.fromString(rows.getString(columns.getValue("uuid")))
                                    val created = importTimestamp(rows.getString(columns.getValue("created"))) ?: 0L
                                    add(ImportRecord(uuid, rows.getString(columns.getValue("name")).take(255), ipColumn?.let { rows.getString(it) }, kind,
                                        rows.getString(columns.getValue("reason")).take(2000), rows.getString(columns.getValue("staff")).take(255),
                                        created, importTimestamp(rows.getString(columns.getValue("expires"))), "litebans:$kind:$table:${rows.getString(columns.getValue("id"))}"))
                                }
                            }
                        }
                    }
                }
            }
            var imported = 0
            var skipped = 0
            db.transaction {
                records.distinctBy { it.key }.forEach { row ->
                    val exists = db.queryFirst("SELECT id FROM punishments WHERE import_key=? OR (target=? AND kind=? AND scope='global' AND created>=?) LIMIT 1", row.key, row.target.toString(), row.kind, row.created) { it.getLong(1) }
                    if (exists != null || row.expires?.let { it <= System.currentTimeMillis() } == true) skipped++ else {
                        if (!dry) {
                            if (db.queryFirst("SELECT uuid FROM players WHERE uuid=?", row.target.toString()) { it.getString(1) } == null)
                                db.update("INSERT INTO players(uuid,name,ip,first_login,last_login) VALUES(?,?,?,?,?)", row.target.toString(), row.name.take(64), row.ip ?: "", row.created, 0)
                            db.update("INSERT INTO punishments(target,target_name,ip,kind,reason,staff,staff_name,created,expires,scope,origin,import_key) VALUES(?,?,?,?,?,?,?,?,?,'global','imported',?)",
                                row.target.toString(), row.name, row.ip, row.kind, row.reason, "IMPORT", row.staff, row.created, row.expires, row.key)
                        }
                        imported++
                    }
                }
                if (!dry && imported > 0) punishments.changed(db)
            }
            imported to skipped
        }.whenComplete { result, error ->
            busy.set(false)
            scheduler.main(Runnable {
                val summary = if (error == null) "${if (dry) "Dry run" else "Applied"}: ${result.first} imported; ${result.second} skipped" else "Import failed; check mappings, source and ADM storage. No credentials are logged."
                messages.send(actor, ActionResult.success("imports.result", mapOf("result" to summary)))
                plugin.server.servicesManager.load(AuditSink::class.java)?.record(AuditEvent(Instant.now(), actor.playerId() ?: UUID(0, 0), actor.name(), UUID(0, 0), "IMPORT", "IMPORT", args[0], mapOf("summary" to summary)))
            })
        }
        permissions.record(actor, command)
        return ActionResult.success("storage.working")
    }

    override fun suggestions(command: String, completed: List<String>) = when (completed.size) {
        0 -> listOf("vanilla", "litebans", "legacy-adm")
        1 -> listOf("dry-run", "apply")
        else -> emptyList()
    }
    override fun disable() = Unit
}
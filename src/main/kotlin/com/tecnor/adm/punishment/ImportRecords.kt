package com.tecnor.adm.punishment

import com.google.gson.JsonParser
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

data class ImportRecord(val target: UUID, val name: String, val ip: String?, val kind: String,
                        val reason: String, val staff: String, val created: Long, val expires: Long?, val key: String)

fun importTimestamp(input: String?): Long? {
    if (input.isNullOrBlank() || input.equals("forever", true) || input == "0") return null
    input.toLongOrNull()?.let { return if (it <= 0) null else if (it < 100_000_000_000L) Math.multiplyExact(it, 1000) else it }
    return runCatching { Instant.parse(input).toEpochMilli() }.getOrElse {
        runCatching { java.time.OffsetDateTime.parse(input, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss Z")).toInstant().toEpochMilli() }.getOrElse {
            LocalDateTime.parse(input, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")).toInstant(ZoneOffset.UTC).toEpochMilli()
        }
    }
}

fun parseVanillaImport(text: String, ips: Boolean): List<ImportRecord> {
    val array = JsonParser.parseString(text).asJsonArray
    require(array.size() <= 100_000) { "Import exceeds the 100000 row safety limit" }
    return array.map { value ->
        val row = value.asJsonObject
        fun string(key: String) = row.get(key)?.takeUnless { it.isJsonNull }?.asString
        val ip = if (ips) requireNotNull(string("ip")) else null
        val id = if (ips) UUID.nameUUIDFromBytes("vanilla-ip:$ip".toByteArray(Charsets.UTF_8)) else UUID.fromString(string("uuid"))
        val created = importTimestamp(string("created")) ?: 0L
        val kind = if (ips) "IPBAN" else "BAN"
        ImportRecord(id, (string("name") ?: "Imported IP ban").take(255), ip, kind,
            (string("reason") ?: "Imported ban").take(2000), (string("source") ?: "Import").take(255),
            created, importTimestamp(string("expires")), "vanilla:$kind:$id:$created")
    }
}
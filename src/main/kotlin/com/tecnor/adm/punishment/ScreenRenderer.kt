package com.tecnor.adm.punishment

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object ScreenRenderer {
    private val mini = MiniMessage.builder().strict(true).build()
    val types = listOf("ban", "tempban", "ipban", "kick")
    fun render(template: String, values: Map<String, String>): Component {
        val converted = values.keys.fold(template) { result, key -> result.replace("{$key}", "<adm_$key>") }
        return mini.deserialize(converted, *values.map { (key, value) -> Placeholder.unparsed("adm_$key", value) }.toTypedArray())
    }

    fun values(punishment: Punishment, player: String, server: String, showStaff: Boolean, showId: Boolean,
               maxReason: Int, dateFormat: String, timezone: String, appeal: String, now: Long = System.currentTimeMillis()): Map<String, String> {
        val formatter = DateTimeFormatter.ofPattern(dateFormat).withZone(ZoneId.of(timezone))
        fun date(value: Long?) = value?.let { formatter.format(Instant.ofEpochMilli(it)) } ?: "Never"
        return mapOf("player" to player, "reason" to punishment.reason.take(maxReason.coerceIn(1, 2000)),
            "staff" to if (showStaff) punishment.staff else "Staff team", "type" to punishment.kind,
            "duration" to (punishment.expires?.let { "${(it - punishment.created).coerceAtLeast(0) / 1000}s" } ?: "Permanent"),
            "expires" to date(punishment.expires), "remaining" to (punishment.expires?.let { "${((it - now).coerceAtLeast(0) + 999) / 1000}s" } ?: "Permanent"),
            "id" to if (showId) punishment.id.toString() else "Hidden", "scope" to punishment.scope,
            "server" to server, "appeal" to appeal, "date" to date(punishment.created))
    }
}
package com.tecnor.adm.integration

import org.bukkit.entity.Player
import java.util.UUID

object AuthGate {
    var authenticated: (Player) -> Boolean = { true }
    private val waiting = mutableMapOf<UUID, MutableList<() -> Unit>>()
    fun ready(player: Player) = runCatching { authenticated(player) }.getOrDefault(false)
    fun afterLogin(player: Player, action: () -> Unit) {
        if (ready(player)) action() else waiting.getOrPut(player.uniqueId) { mutableListOf() }.apply { if (size < 8) add(action) }
    }
    fun login(player: Player) { waiting.remove(player.uniqueId)?.forEach { if (player.isOnline) it() } }
    fun forget(id: UUID) { waiting.remove(id) }
    fun close() { waiting.clear(); authenticated = { true } }
}
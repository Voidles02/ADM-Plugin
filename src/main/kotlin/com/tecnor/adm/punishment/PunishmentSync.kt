package com.tecnor.adm.punishment

import com.tecnor.adm.api.ActionResult
import com.tecnor.adm.core.SchedulerHelper
import com.tecnor.adm.message.MessageService
import com.tecnor.adm.storage.EmbeddedStorage
import com.tecnor.adm.storage.query
import com.tecnor.adm.storage.queryFirst
import com.tecnor.adm.storage.update
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.plugin.messaging.PluginMessageListener
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class PunishmentSync(private val plugin: JavaPlugin, private val storage: EmbeddedStorage,
                      private val punishments: Punishments, private val messages: MessageService,
                      private val screens: com.tecnor.adm.service.ScreenService) : Listener, PluginMessageListener, AutoCloseable {
    private val scheduler = SchedulerHelper(plugin)
    private val busy = AtomicBoolean()
    private var task: BukkitTask? = null
    private var cursor = -1L
    private var stopped = false
    private var dirty = false
    private var nextIncoming = 0L
    private val messaging = plugin.config.getBoolean("storage.proxy-messaging", false)

    fun start() {
        if (storage.backend != "mysql") return
        plugin.server.pluginManager.registerEvents(this, plugin)
        if (messaging) {
            plugin.server.messenger.registerIncomingPluginChannel(plugin, "adm:sync", this)
            plugin.server.messenger.registerOutgoingPluginChannel(plugin, "adm:sync")
            plugin.server.messenger.registerIncomingPluginChannel(plugin, "BungeeCord", this)
            plugin.server.messenger.registerOutgoingPluginChannel(plugin, "BungeeCord")
        }
        val ticks = plugin.config.getInt("storage.sync-seconds", 5).coerceIn(1, 300) * 20L
        task = plugin.server.scheduler.runTaskTimer(plugin, Runnable { poll() }, 20L, ticks)
    }

    fun poll(force: Boolean = false) {
        if (stopped) return
        if (!busy.compareAndSet(false, true)) { if (force) dirty = true; return }
        val players = plugin.server.onlinePlayers.map { Triple(it.uniqueId, it.address?.address?.hostAddress ?: "", it.world.name) }
        storage.submit { db ->
            val latest = db.queryFirst("SELECT MAX(id) FROM adm_sync") { it.getLong(1) } ?: 0L
            val records = if (!force && latest == cursor) null else players.map { (id, ip, world) ->
                val ban = db.query("SELECT * FROM punishments WHERE (target=? AND kind='BAN' OR ip=? AND kind='IPBAN') AND revoked IS NULL AND (expires IS NULL OR expires>?) AND (scope='global' OR scope=?) ORDER BY id DESC LIMIT 1",
                    id.toString(), ip, System.currentTimeMillis(), "server:${storage.serverId}") { it.punishment() }.firstOrNull()
                Triple(id, ban, punishments.allMutes(db, id))
            }
            db.update("DELETE FROM adm_sync WHERE created<? AND id<?", System.currentTimeMillis() - 86_400_000L, latest)
            latest to records
        }.whenComplete { result, error ->
            if (!scheduler.main(Runnable {
                try {
                    if (stopped || error != null) return@Runnable
                    cursor = result.first
                    storage.lastSyncAt = System.currentTimeMillis()
                    result.second?.forEach { (id, ban, mute) ->
                        val player = plugin.server.getPlayer(id) ?: return@forEach
                        punishments.cache(id, mute)
                        if (ban != null) screens.kick(player, ban)
                    }
                } finally { busy.set(false); if (dirty && !stopped) { dirty = false; poll(true) } }
            })) busy.set(false)
        }
    }

    @EventHandler fun join(event: PlayerJoinEvent) { poll(true) }

    fun signal() {
        if (messaging && storage.backend == "mysql") plugin.server.onlinePlayers.firstOrNull()?.let { player ->
            player.sendPluginMessage(plugin, "adm:sync", byteArrayOf(1))
            val bytes = java.io.ByteArrayOutputStream().also { output -> java.io.DataOutputStream(output).use { data ->
                data.writeUTF("Forward"); data.writeUTF("ALL"); data.writeUTF("adm:sync"); data.writeShort(1); data.writeByte(1)
            } }.toByteArray()
            player.sendPluginMessage(plugin, "BungeeCord", bytes)
        }
        poll(true)
    }

    override fun onPluginMessageReceived(channel: String, player: org.bukkit.entity.Player, message: ByteArray) {
        // Payloads never authorize effects; the database is always the source of truth.
        val now = System.nanoTime()
        val valid = if (channel == "adm:sync") message.size <= 32 else channel == "BungeeCord" && message.size <= 128 && runCatching {
            java.io.DataInputStream(java.io.ByteArrayInputStream(message)).use { it.readUTF() == "adm:sync" && it.readUnsignedShort() == 1 && it.readByte() == 1.toByte() }
        }.getOrDefault(false)
        if (valid && now >= nextIncoming) {
            nextIncoming = now + 5_000_000_000L
            poll(true)
        }
    }

    override fun close() {
        stopped = true
        task?.cancel()
        org.bukkit.event.HandlerList.unregisterAll(this)
        if (messaging) {
            plugin.server.messenger.unregisterIncomingPluginChannel(plugin, "adm:sync", this)
            plugin.server.messenger.unregisterOutgoingPluginChannel(plugin, "adm:sync")
            plugin.server.messenger.unregisterIncomingPluginChannel(plugin, "BungeeCord", this)
            plugin.server.messenger.unregisterOutgoingPluginChannel(plugin, "BungeeCord")
        }
    }
}
package com.tecnor.adm.integration

import com.tecnor.adm.core.RankProvider
import com.tecnor.adm.core.StaffMetadata
import com.tecnor.adm.core.tierRank
import com.tecnor.adm.settings.ConfigService
import net.milkbowl.vault.chat.Chat
import net.milkbowl.vault.permission.Permission
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class VaultRankProvider(private val plugin: JavaPlugin, private val settings: ConfigService) : RankProvider {
    private val cache = ConcurrentHashMap<UUID, StaffMetadata>()
    private val task = plugin.server.scheduler.runTaskTimer(plugin, Runnable { plugin.server.onlinePlayers.forEach { refresh(it.uniqueId) } }, 1L, 40L)
    override fun metadata(id: UUID) = cache[id]
    override fun refresh(id: UUID) {
        val player = plugin.server.getPlayer(id) ?: return
        val chat = plugin.server.servicesManager.load(Chat::class.java)
        val permission = plugin.server.servicesManager.load(Permission::class.java)
        val group = permission?.getPrimaryGroup(player).orEmpty()
        val rank = (settings.current().value("vault.ranks.$group") as? Number)?.toInt()
            ?: tierRank(player.hasPermission("adm.tier.owner"), player.hasPermission("adm.tier.admin"), player.hasPermission("adm.tier.mod"))
        cache[id] = StaffMetadata(chat?.getPlayerPrefix(player).orEmpty(), chat?.getPlayerSuffix(player).orEmpty(), rank)
    }
    override fun forget(id: UUID) { cache.remove(id) }
    override fun close() { task.cancel(); cache.clear() }
}
package com.tecnor.adm.integration

import fr.xephi.authme.api.v3.AuthMeApi
import fr.xephi.authme.events.LoginEvent
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin

class AuthMeHook(plugin: JavaPlugin) : Listener {
    init {
        AuthGate.authenticated = { player -> AuthMeApi.getInstance()?.isAuthenticated(player) == true }
        plugin.server.pluginManager.registerEvents(this, plugin)
    }
    @EventHandler fun login(event: LoginEvent) { AuthGate.login(event.player) }
    @EventHandler fun quit(event: PlayerQuitEvent) { AuthGate.forget(event.player.uniqueId) }
}
package com.tecnor.adm.loader;

import org.bukkit.plugin.java.JavaPlugin;

public final class UnsupportedServerPlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        getLogger().severe("ADM requires Paper 1.21.4–1.21.x; Spigot and Folia are unsupported. Disabling ADM.");
        getServer().getPluginManager().disablePlugin(this);
    }
}
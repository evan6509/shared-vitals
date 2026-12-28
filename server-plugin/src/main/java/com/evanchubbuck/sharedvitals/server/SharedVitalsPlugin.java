package com.evanchubbuck.sharedvitals.server;

import org.bukkit.plugin.java.JavaPlugin;

public final class SharedVitalsPlugin extends JavaPlugin {
    private Sharing sharing;

    @Override public void onEnable() {
        sharing = new Sharing(Platform.create(this));
        getServer().getPluginManager().registerEvents(sharing, this);
        getServer().getOnlinePlayers().forEach(sharing::watch);
    }

    @Override public void onDisable() {
        if (sharing != null) sharing.close();
    }
}

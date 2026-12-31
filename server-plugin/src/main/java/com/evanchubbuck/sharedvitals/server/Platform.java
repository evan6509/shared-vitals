package com.evanchubbuck.sharedvitals.server;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

class Platform {
    final Plugin plugin;

    Platform(Plugin plugin) {
        this.plugin = plugin;
    }

    static Platform create(Plugin plugin) {
        try {
            Entity.class.getMethod("getScheduler");
        } catch (NoSuchMethodException spigot) {
            return new Platform(plugin);
        }
        try {
            return (Platform) Class.forName("com.evanchubbuck.sharedvitals.server.RegionPlatform")
                    .getDeclaredConstructor(Plugin.class).newInstance(plugin);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot start entity scheduling", e);
        }
    }

    Vitals read(Player player) {
        return Vitals.read(player);
    }

    boolean owns(Player player) {
        return true;
    }

    Runnable watch(Player player, Runnable tick, Runnable retired) {
        return plugin.getServer().getScheduler().runTaskTimer(plugin, tick, 1, 1)::cancel;
    }
}

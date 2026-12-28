package com.evanchubbuck.sharedvitals.server;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

final class RegionPlatform extends Platform {
    RegionPlatform(Plugin plugin) {
        super(plugin);
    }

    @Override boolean owns(Player player) {
        return plugin.getServer().isOwnedByCurrentRegion(player);
    }

    @Override Runnable watch(Player player, Runnable tick, Runnable retired) {
        var task = player.getScheduler().runAtFixedRate(plugin, ignored -> tick.run(), retired, 1, 1);
        if (task == null) {
            retired.run();
            return () -> {};
        }
        return task::cancel;
    }
}

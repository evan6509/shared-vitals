package com.evanchubbuck.sharedvitals;

import net.minecraft.world.entity.Entity;

final class DamageCooldown {
    static int get(Entity entity) {
        return entity.invulnerableTime;
    }

    static void reset(Entity entity) {
        entity.invulnerableTime = 0;
    }
}

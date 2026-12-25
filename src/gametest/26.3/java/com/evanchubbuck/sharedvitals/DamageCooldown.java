package com.evanchubbuck.sharedvitals;

import net.minecraft.world.entity.LivingEntity;

final class DamageCooldown {
    // 26.3 split the post-hit cooldown from Entity's separate invulnerability timer.
    static int get(LivingEntity entity) {
        return entity.damageCooldownTime;
    }

    static void reset(LivingEntity entity) {
        entity.damageCooldownTime = 0;
    }
}

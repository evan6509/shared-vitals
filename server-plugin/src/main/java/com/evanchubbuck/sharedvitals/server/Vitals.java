package com.evanchubbuck.sharedvitals.server;

import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;

import java.util.HashMap;
import java.util.Map;

/** A detached observation or a target. A null target means the life has ended. */
record Vitals(double health, double absorption, int food, float saturation, float exhaustion,
              Map<String, PotionEffect> effects) {
    static final String ABSORPTION = "minecraft:absorption";

    static Vitals read(Player player) {
        var active = player.getActivePotionEffects();
        Map<String, PotionEffect> effects = active.isEmpty() ? Map.of() : new HashMap<>();
        for (var effect : active) {
            if (!effect.getType().isInstant()) effects.put(effect.getType().getKey().toString(), effect);
        }
        return new Vitals(player.getHealth(), player.getAbsorptionAmount(), player.getFoodLevel(),
                player.getSaturation(), player.getExhaustion(), Map.copyOf(effects));
    }

    static boolean sameKind(PotionEffect a, PotionEffect b) {
        return a != null && b != null && a.getAmplifier() == b.getAmplifier()
                && a.isAmbient() == b.isAmbient() && a.hasParticles() == b.hasParticles()
                && a.hasIcon() == b.hasIcon() && a.isInfinite() == b.isInfinite();
    }

    static void applyEffects(Player player, Vitals observed, Map<String, PotionEffect> effects) {
        // Changing effects can change the health cap or refill absorption. Apply amounts last.
        observed.effects.forEach((key, old) -> {
            var wanted = effects.get(key);
            if (!sameKind(old, wanted) || old.getDuration() > wanted.getDuration() + 2) {
                player.removePotionEffect(old.getType());
            }
        });
        effects.forEach((key, wanted) -> {
            var old = observed.effects.get(key);
            // Even a one-tick extension can replace the grant that is about to expire locally.
            if (!sameKind(old, wanted) || Math.abs(old.getDuration() - wanted.getDuration()) > 2
                    || (key.equals(ABSORPTION) && wanted.getDuration() > old.getDuration())) {
                player.addPotionEffect(wanted);
            }
        });
    }

    void applyAmounts(Player player, Vitals observed) {
        double target = Math.min(health, player.getMaxHealth());
        if (player.getHealth() != target) player.setHealth(target);
        if (player.getAbsorptionAmount() != absorption) player.setAbsorptionAmount(absorption);
        if (observed.food != food) player.setFoodLevel(food);
        if (observed.saturation != saturation) player.setSaturation(saturation);
        if (observed.exhaustion != exhaustion) player.setExhaustion(exhaustion);
    }
}

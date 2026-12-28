package com.evanchubbuck.sharedvitals.server;

import org.bukkit.potion.PotionEffect;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** One serial order for changes from all regions. Never access a player or dispatch events under this lock. */
final class Pool {
    static final class Member {
        private boolean doomed;
    }

    private final LinkedHashMap<Member, Double> living = new LinkedHashMap<>();
    private final Map<String, PotionEffect> effects = new HashMap<>();
    private boolean initialized, dead;
    private double health, absorption;
    private int food;
    private float saturation, exhaustion;

    synchronized void leave(Member member) {
        living.remove(member);
        member.doomed = false;
    }

    synchronized boolean follower(Member member) {
        return living.containsKey(member) && living.firstEntry().getKey() != member;
    }

    synchronized void death(Member member) {
        // The first respawn can precede delivery of a previous death to another region.
        // A late death callback must never kill that new life.
        if (!member.doomed) {
            member.doomed = true;
            endLife();
        }
    }

    private void endLife() {
        dead = true;
        for (var member : living.keySet()) member.doomed = true;
        living.clear();
        effects.clear();
    }

    synchronized Vitals update(Member member, Vitals last, Vitals now, double maximum,
                               boolean respawn, boolean peacefulRefill) {
        if (respawn) {
            member.doomed = false;
            living.remove(member);
            if (dead) {
                reset(new Vitals(maximum, 0, 20, 5, 0, Map.of()));
            }
        }
        if (dead || member.doomed) {
            member.doomed = true;
            return null;
        }
        if (!initialized) reset(now);
        var previousMax = living.put(member, maximum);
        boolean leader = living.firstEntry().getKey() == member;
        if (previousMax != null && last != null) {
            // Each region may still be displaying an older total. Only merge what
            // actually changed since the last local write, including vanilla clamps.
            health += now.health() - Math.min(last.health(), maximum);
            double hearts = now.absorption() - last.absorption();
            if (hearts > 0) {
                absorption = Math.max(absorption, now.absorption());
            } else if (hearts < 0) {
                if (last.effects().containsKey("minecraft:absorption")
                        && !now.effects().containsKey("minecraft:absorption")) {
                    absorption = Math.min(absorption, now.absorption());
                } else {
                    // Two victims may both have spent the same golden hearts.
                    absorption += hearts;
                    health += Math.min(0, absorption);
                    absorption = Math.max(0, absorption);
                }
            }
            int eaten = now.food() - last.food();
            float gained = now.saturation() - last.saturation();
            if (!leader && peacefulRefill) {
                eaten = Math.min(0, eaten);
                gained = Math.min(0, gained);
            }
            food = Math.clamp(food + eaten, 0, 20);
            saturation = Math.clamp(saturation + gained, 0, food);
            exhaustion = Math.clamp(exhaustion + (now.exhaustion() - last.exhaustion()), 0, 40);
            mergeEffects(last.effects(), now.effects(), leader);
        }
        for (double cap : living.values()) health = Math.min(health, cap);
        if (health <= 0) {
            endLife();
            return null;
        }
        // Only one vanilla food tick spends accumulated exhaustion. Followers
        // start at zero, so their movement still contributes without repeated drains.
        return new Vitals(health, absorption, food, saturation, leader ? exhaustion : 0, Map.copyOf(effects));
    }

    private void reset(Vitals seed) {
        initialized = true;
        dead = false;
        health = seed.health();
        absorption = seed.absorption();
        food = seed.food();
        saturation = seed.saturation();
        exhaustion = seed.exhaustion();
        effects.clear();
        effects.putAll(seed.effects());
    }

    private void mergeEffects(Map<String, PotionEffect> last, Map<String, PotionEffect> now, boolean leader) {
        last.forEach((key, old) -> {
            var shared = effects.get(key);
            if (!now.containsKey(key) && Vitals.sameKind(shared, old)
                    && shared.getDuration() <= old.getDuration() + 2
                    && (leader || old.isInfinite() || old.getDuration() > 1)) {
                effects.remove(key);
            }
        });
        now.forEach((key, current) -> {
            var old = last.get(key);
            var shared = effects.get(key);
            if (!Vitals.sameKind(current, old) || current.getDuration() > old.getDuration()) {
                effects.put(key, current);
            } else if (leader && Vitals.sameKind(shared, old) && shared.getDuration() <= old.getDuration() + 2) {
                // An unchanged follower must not restore a removed effect or rewind its clock.
                effects.put(key, current);
            }
        });
    }
}

package com.evanchubbuck.sharedvitals.server;

import org.bukkit.potion.PotionEffect;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** One serial order for changes from all regions. Never access a player or dispatch events under this lock. */
final class Pool {
    static final class Member {
        private final UUID id;
        private boolean confirmed;
        private Long deliveryLife;

        Member(UUID id) { this.id = id; }
    }

    private final LinkedHashMap<Member, Double> living = new LinkedHashMap<>();
    private final TreeMap<Double, Integer> caps = new TreeMap<>();
    // Survives scheduler retirement. Never retain an entity for an offline obligation.
    private final Map<UUID, Long> pending = new HashMap<>();
    private long life;
    private Map<String, PotionEffect> effects = Map.of();
    private boolean initialized, dead;
    private double health, absorption;
    private int food;
    private float saturation, exhaustion;

    synchronized void leave(Member member) {
        var old = living.remove(member);
        if (old != null) removeCap(old);
    }

    private void removeCap(double value) {
        caps.compute(value, (key, count) -> count == 1 ? null : count - 1);
    }

    synchronized boolean suppressFoodHealing(Member member) {
        return living.containsKey(member) && (follower(member) || health >= caps.firstKey());
    }

    record Admission(long life, boolean dead, Map<String, PotionEffect> effects) {}

    synchronized Admission admission(Member member, boolean respawn) {
        return new Admission(life, dead, !initialized || pending.containsKey(member.id)
                || (dead && !respawn) ? null : effects);
    }

    synchronized boolean current(Admission admission) {
        return life == admission.life && dead == admission.dead
                && (admission.effects == null || effects == admission.effects);
    }

    synchronized boolean follower(Member member) {
        return living.containsKey(member) && living.firstEntry().getKey() != member;
    }

    synchronized void death(Member member) {
        // The first respawn can precede delivery of a previous death to another region.
        // A late death callback must never kill that new life.
        if (member.confirmed) return;
        member.confirmed = true;
        if (member.deliveryLife != null) {
            pending.remove(member.id, member.deliveryLife);
            member.deliveryLife = null;
            return;
        }
        // A victim can die locally before its scheduled delivery.
        if (pending.remove(member.id) == null && !dead) {
            endLife();
            pending.remove(member.id);
        }
    }

    private void endLife() {
        dead = true;
        for (var member : living.keySet()) pending.put(member.id, life);
        living.clear();
        caps.clear();
        effects = Map.of();
    }

    synchronized Vitals update(Member member, Vitals last, Vitals now, double maximum,
                               boolean respawn, boolean peacefulRefill) {
        if (respawn) {
            member.confirmed = false;
            leave(member);
            if (dead) {
                reset(new Vitals(maximum, 0, 20, 5, 0, Map.of()));
            }
        }
        if (dead || pending.containsKey(member.id)) {
            member.deliveryLife = pending.computeIfAbsent(member.id, ignored -> life);
            return null;
        }
        if (!initialized) reset(now);
        var previousMax = living.get(member);
        if (previousMax == null || previousMax != maximum) {
            if (previousMax != null) removeCap(previousMax);
            living.put(member, maximum);
            caps.merge(maximum, 1, Integer::sum);
        }
        boolean leader = living.firstEntry().getKey() == member;
        if (previousMax != null && last != null) {
            // Each region may still be displaying an older total. Only merge what
            // actually changed since the last local write, including vanilla clamps.
            health += now.health() - Math.min(last.health(), maximum);
            mergeEffects(last.effects(), now.effects(), leader);
            double hearts = now.absorption() - last.absorption();
            if (hearts > 0) {
                absorption = Math.max(absorption, now.absorption());
            } else if (hearts < 0) {
                if (last.effects().containsKey("minecraft:absorption")
                        && !now.effects().containsKey("minecraft:absorption")) {
                    // A follower's local expiry or a stale removal cannot spend a still-active effect.
                    if (!effects.containsKey("minecraft:absorption")) {
                        absorption = Math.min(absorption, now.absorption());
                    }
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
        }
        health = Math.min(health, caps.firstKey());
        if (health <= 0) {
            endLife();
            member.deliveryLife = life;
            return null;
        }
        // Only one vanilla food tick spends accumulated exhaustion. Followers
        // start at zero, so their movement still contributes without repeated drains.
        return new Vitals(health, absorption, food, saturation, leader ? exhaustion : 0, effects);
    }

    private void reset(Vitals seed) {
        initialized = true;
        dead = false;
        health = seed.health();
        absorption = seed.absorption();
        food = seed.food();
        saturation = seed.saturation();
        exhaustion = seed.exhaustion();
        life++;
        effects = Map.copyOf(seed.effects());
    }

    private void mergeEffects(Map<String, PotionEffect> last, Map<String, PotionEffect> now, boolean leader) {
        if (last.equals(now)) return;
        var merged = new HashMap<>(effects);
        last.forEach((key, old) -> {
            var shared = effects.get(key);
            if (!now.containsKey(key) && Vitals.sameKind(shared, old)
                    && shared.getDuration() <= old.getDuration() + 2
                    && (leader || old.isInfinite() || old.getDuration() > 1)) {
                merged.remove(key);
            }
        });
        now.forEach((key, current) -> {
            var old = last.get(key);
            var shared = effects.get(key);
            if (!Vitals.sameKind(current, old) || current.getDuration() > old.getDuration()) {
                merged.put(key, current);
            } else if (leader && Vitals.sameKind(shared, old) && shared.getDuration() <= old.getDuration() + 2) {
                // An unchanged follower must not restore a removed effect or rewind its clock.
                merged.put(key, current);
            }
        });
        if (!effects.equals(merged)) effects = Map.copyOf(merged);
    }
}

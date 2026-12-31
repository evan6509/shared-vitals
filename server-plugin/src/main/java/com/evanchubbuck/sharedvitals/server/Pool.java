package com.evanchubbuck.sharedvitals.server;

import org.bukkit.potion.PotionEffect;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static com.evanchubbuck.sharedvitals.server.Vitals.ABSORPTION;

/** One serial order for changes from all regions. Never access a player or dispatch events under this lock. */
final class Pool {
    private static final String HEALTH_BOOST = "minecraft:health_boost";

    static final class Member {
        private final UUID id;
        private Long deliveryLife;
        private long absorptionRevision;

        Member(UUID id) { this.id = id; }
    }

    private final LinkedHashMap<Member, Double> living = new LinkedHashMap<>();
    private final TreeMap<Double, Integer> caps = new TreeMap<>();
    // Survives scheduler retirement. Never retain an entity for an offline obligation.
    private final Map<UUID, Long> pending = new HashMap<>();
    private long life, absorptionRevision;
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
        if (member.deliveryLife != null) {
            pending.remove(member.id, member.deliveryLife);
            member.deliveryLife = null;
            return;
        }
        Long owed = pending.remove(member.id);
        if (owed != null && owed != life) return;
        if (!dead) {
            endLife();
            pending.remove(member.id); // The original victim has already died.
        }
    }

    private void endLife() {
        dead = true;
        for (var member : living.keySet()) pending.putIfAbsent(member.id, life);
        living.clear();
        caps.clear();
        effects = Map.of();
    }

    private static int boostLevel(Map<String, PotionEffect> effects) {
        var boost = effects.get(HEALTH_BOOST);
        return boost == null ? 0 : boost.getAmplifier() + 1;
    }

    private Double updateCap(Member member, double maximum) {
        var previousMax = living.get(member);
        if (previousMax == null || previousMax != maximum) {
            if (previousMax != null) removeCap(previousMax);
            living.put(member, maximum);
            caps.merge(maximum, 1, Integer::sum);
        }
        return previousMax;
    }

    synchronized void confirmMaximum(Member member, Vitals target, double maximum) {
        // A different region may have raised the boost again while this target was being applied.
        if (boostLevel(target.effects()) != boostLevel(effects)) return;
        var cached = living.get(member);
        if (cached != null && cached != maximum) {
            // Removing a private boost can lower a finite cap before the next damage sample.
            updateCap(member, maximum);
            health = Math.min(health, maximum);
        }
    }

    synchronized Vitals update(Member member, Vitals last, Vitals now, double maximum,
                               boolean respawn, boolean peacefulRefill) {
        if (respawn) {
            leave(member);
            if (dead && !pending.containsKey(member.id)) {
                reset(new Vitals(maximum, 0, 20, 5, 0, Map.of()));
            }
        }
        if (dead || pending.containsKey(member.id)) {
            member.deliveryLife = pending.computeIfAbsent(member.id, ignored -> life);
            return null;
        }
        if (!initialized) reset(now);
        int previousBoost = boostLevel(effects);
        var previousMax = updateCap(member, maximum);
        boolean leader = living.firstEntry().getKey() == member;
        if (previousMax != null && last != null) {
            // Each region may still be displaying an older total. Only merge what
            // actually changed since the last local write, including vanilla clamps.
            health += now.health() - Math.min(last.health(), maximum);
            long previousRevision = absorptionRevision;
            boolean currentGrant = member.absorptionRevision == previousRevision;
            mergeEffects(last.effects(), now.effects(), leader, currentGrant);
            double hearts = now.absorption() - last.absorption();
            boolean refreshed = previousRevision != absorptionRevision && now.effects().containsKey(ABSORPTION);
            if (refreshed) {
                // The old grant may already have expired elsewhere. Even a smaller replacement
                // is a new supply, so its difference from the old grant cannot deal damage.
                absorption = now.absorption();
            } else if (hearts > 0) {
                absorption = Math.max(absorption, now.absorption());
                absorptionRevision++;
            } else if (hearts < 0) {
                if (last.effects().containsKey(ABSORPTION) && !now.effects().containsKey(ABSORPTION)) {
                    // Ignore an older grant's expiry, or a follower expiring ahead of the leader.
                    if (currentGrant && !effects.containsKey(ABSORPTION)) {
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
        member.absorptionRevision = absorptionRevision;
        int boost = boostLevel(effects);
        if (boost > previousBoost) {
            // The old caps would discard healing received together with the boost. Validate
            // them on each region after it has applied the new effect.
            for (var owner : living.keySet()) {
                if (owner != member) updateCap(owner, Double.POSITIVE_INFINITY);
            }
        }
        if (boostLevel(now.effects()) < boost) updateCap(member, Double.POSITIVE_INFINITY);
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
        absorptionRevision++;
        dead = false;
        health = seed.health();
        absorption = seed.absorption();
        food = seed.food();
        saturation = seed.saturation();
        exhaustion = seed.exhaustion();
        life++;
        effects = Map.copyOf(seed.effects());
    }

    private void mergeEffects(Map<String, PotionEffect> last, Map<String, PotionEffect> now,
                              boolean leader, boolean currentGrant) {
        if (last.equals(now)) return;
        var merged = new HashMap<>(effects);
        last.forEach((key, old) -> {
            if (key.equals(ABSORPTION) && !currentGrant) return;
            var shared = effects.get(key);
            if (!now.containsKey(key) && Vitals.sameKind(shared, old)
                    && shared.getDuration() <= old.getDuration() + 2
                    && (leader || old.isInfinite() || old.getDuration() > 1)) {
                merged.remove(key);
                if (key.equals(ABSORPTION)) absorptionRevision++;
            }
        });
        now.forEach((key, current) -> {
            var old = last.get(key);
            var shared = effects.get(key);
            if (!Vitals.sameKind(current, old) || current.getDuration() > old.getDuration()) {
                merged.put(key, current);
                if (key.equals(ABSORPTION)) absorptionRevision++;
            } else if (leader && (currentGrant || !key.equals(ABSORPTION))
                    && Vitals.sameKind(shared, old) && shared.getDuration() <= old.getDuration() + 2) {
                // An unchanged follower must not restore a removed effect or rewind its clock.
                merged.put(key, current);
            }
        });
        if (!effects.equals(merged)) effects = Map.copyOf(merged);
    }
}

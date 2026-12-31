package com.evanchubbuck.sharedvitals.server;

import org.bukkit.potion.PotionEffect;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EffectsTest {
    private static final String ABSORPTION = "minecraft:absorption";
    private static final String SPEED = "minecraft:speed";
    private final Pool pool = new Pool();
    private final Pool.Member leader = new Pool.Member(UUID.randomUUID());
    private final Pool.Member other = new Pool.Member(UUID.randomUUID());

    private static PotionEffect effect(int ticks, int amplifier) {
        var effect = mock(PotionEffect.class);
        when(effect.getDuration()).thenReturn(ticks);
        when(effect.isInfinite()).thenReturn(ticks == -1);
        when(effect.getAmplifier()).thenReturn(amplifier);
        return effect;
    }

    private static Vitals sample(double hearts, Map<String, PotionEffect> effects) {
        return new Vitals(20, hearts, 20, 5, 0, effects);
    }

    private Vitals tick(Pool.Member member, Vitals last, Vitals now) {
        return pool.update(member, last, now, 20, false, false);
    }

    @Test void clockJoinUpgradeAndRemovalDoNotReplayStaleEffects() {
        var empty = sample(0, Map.of());
        var a = tick(leader, null, empty);
        var b = tick(other, null, empty);
        var initial = effect(100, 0);
        b = tick(other, b, sample(0, Map.of(SPEED, initial)));
        a = tick(leader, a, a);
        assertSame(initial, a.effects().get(SPEED));
        a = tick(leader, a, sample(0, Map.of(SPEED, effect(99, 0))));
        b = tick(other, b, sample(0, Map.of(SPEED, effect(97, 0))));
        assertEquals(99, b.effects().get(SPEED).getDuration());
        assertEquals(99, tick(new Pool.Member(UUID.randomUUID()), null, empty).effects().get(SPEED).getDuration());
        var stronger = effect(-1, 1);
        b = tick(other, b, sample(0, Map.of(SPEED, stronger)));
        a = tick(leader, a, sample(0, Map.of(SPEED, effect(98, 0))));
        assertSame(stronger, a.effects().get(SPEED));
        tick(other, b, empty);
        assertTrue(tick(leader, a, a).effects().isEmpty());
    }

    @Test void newerAbsorptionSurvivesStaleExpiryInEitherOrder() {
        for (boolean expiryFirst : new boolean[]{true, false}) {
            for (int amplifier : new int[]{0, 1, 2}) {
                var group = new Pool();
                var old = sample(8, Map.of(ABSORPTION, effect(1, 1)));
                var fresh = sample(4 * (amplifier + 1), Map.of(ABSORPTION, effect(200, amplifier)));
                var expired = sample(0, Map.of());
                var a = group.update(leader, null, old, 20, false, false);
                var b = group.update(other, null, old, 20, false, false);
                if (expiryFirst) group.update(leader, a, expired, 20, false, false);
                var result = group.update(other, b, fresh, 20, false, false);
                if (!expiryFirst) result = group.update(leader, a, expired, 20, false, false);
                assertEquals(fresh.absorption(), result.absorption());
                assertEquals(200, result.effects().get(ABSORPTION).getDuration());
                assertEquals(20, result.health());
            }
        }
    }

    @Test void shortRefreshReplacesTheLeadersExpiringAbsorption() {
        var old = sample(4, Map.of(ABSORPTION, effect(2, 0)));
        var a = tick(leader, null, old);
        var b = tick(other, null, old);
        var extended = effect(3, 0);
        tick(other, b, sample(4, Map.of(ABSORPTION, extended)));
        var observed = sample(4, Map.of(ABSORPTION, effect(1, 0)));
        var target = tick(leader, a, observed);
        var state = new PlayerState();
        Vitals.applyEffects(state.player, observed, target.effects());
        target.applyAmounts(state.player, observed);
        verify(state.player).addPotionEffect(extended);
        assertEquals(4, state.absorption);
        var remaining = tick(leader, target, sample(4, Map.of(ABSORPTION, effect(2, 0))));
        assertEquals(2, remaining.effects().get(ABSORPTION).getDuration());
        assertEquals(4, remaining.absorption());
    }

    @Test void existingTeammateDoesNotDiscardHealingBeforeApplyingBoost() {
        for (double applied : new double[]{24, 21}) {
            var group = new Pool();
            var empty = sample(0, Map.of());
            var a = group.update(leader, null, empty, 20, false, false);
            var b = group.update(other, null, empty, 20, false, false);
            var boosted = new Vitals(24, 0, 20, 5, 0, Map.of("minecraft:health_boost", effect(200, 0)));
            a = group.update(leader, a, boosted, 24, false, false);
            assertEquals(24, a.health());
            group.confirmMaximum(other, b, 20); // Delayed completion of the previous tick.
            a = group.update(leader, a, a, 24, false, false);
            assertEquals(24, a.health());
            b = group.update(other, b, empty, 20, false, false);
            assertEquals(24, b.health());
            group.confirmMaximum(other, b, applied);
            assertEquals(applied, group.update(leader, a, a, 24, false, false).health());
        }
    }

    @Test void privateBoostRemovalPreservesTheNextHit() {
        var a = tick(leader, null, sample(0, Map.of()));
        var privateBoost = sample(0, Map.of("minecraft:health_boost", effect(200, 0)));
        var target = tick(other, null, privateBoost);
        assertTrue(target.effects().isEmpty());
        pool.confirmMaximum(other, target, 16);
        var afterRemoval = new Vitals(16, 0, 20, 5, 0, Map.of());
        var damaged = new Vitals(14, 0, 20, 5, 0, Map.of());
        pool.update(other, afterRemoval, damaged, 16, false, false);
        assertEquals(14, tick(leader, a, a).health());
    }

    @Test void boostedJoinUsesActualPostEffectMaximum() {
        for (double applied : new double[]{24, 21}) {
            var group = new Pool();
            var boosted = new Vitals(24, 0, 20, 5, 0, Map.of("minecraft:health_boost", effect(200, 0)));
            var a = group.update(leader, null, boosted, 24, false, false);
            var b = group.update(other, null, sample(0, Map.of()), 20, false, false);
            assertEquals(24, b.health());
            group.confirmMaximum(other, b, applied);
            assertEquals(applied, group.update(leader, a, a, 24, false, false).health());
        }
    }

    @Test void simultaneousExpiryDoesNotDealDamageOrRefillHearts() {
        var full = sample(4, Map.of(ABSORPTION, effect(2, 0)));
        var a = tick(leader, null, full);
        var b = tick(other, null, full);
        a = tick(leader, a, sample(1, Map.of(ABSORPTION, effect(1, 0))));
        assertEquals(1, tick(new Pool.Member(UUID.randomUUID()), null, full).absorption());
        var empty = sample(0, Map.of());
        a = tick(leader, a, empty);
        b = tick(other, b, empty);
        assertEquals(0, a.absorption());
        assertEquals(0, b.absorption());
        assertEquals(20, b.health());
        assertTrue(b.effects().isEmpty());
    }

    @Test void followerExpiryKeepsRemainingHeartsUntilLeaderExpires() {
        var shortEffect = Map.of(ABSORPTION, effect(1, 0));
        var full = sample(4, shortEffect);
        var a = tick(leader, null, full);
        var b = tick(other, null, full);
        b = tick(other, b, sample(2, shortEffect));
        var empty = sample(0, Map.of());
        b = tick(other, b, empty);
        assertEquals(2, b.absorption());
        assertEquals(shortEffect, b.effects());
        a = tick(leader, a, empty);
        assertEquals(0, a.absorption());
        assertEquals(20, a.health());
        assertTrue(a.effects().isEmpty());
        b = tick(other, b, sample(4, Map.of(ABSORPTION, effect(50, 0))));
        assertEquals(0, tick(other, b, empty).absorption());
    }

    @Test void admissionCannotCommitAcrossEffectOrLifeChanges() {
        var base = sample(0, Map.of());
        var a = tick(leader, null, base);
        var beforeBoost = pool.admission(other, false);
        a = tick(leader, a, sample(0, Map.of("minecraft:health_boost", effect(100, 0))));
        assertFalse(pool.current(beforeBoost));
        var beforeDeath = pool.admission(other, false);
        pool.death(leader);
        assertFalse(pool.current(beforeDeath));
        var beforeReset = pool.admission(other, false);
        pool.update(leader, a, base, 20, true, false);
        assertFalse(pool.current(beforeReset));
    }

    @Test void equalMinimumCapsSurviveIncreasesAndRemoval() {
        var base = sample(0, Map.of());
        var a = tick(leader, null, base);
        pool.update(other, null, base, 10, false, false);
        var third = new Pool.Member(java.util.UUID.randomUUID());
        pool.update(third, null, base, 10, false, false);
        a = tick(leader, a, a);
        pool.update(other, null, base, 18, false, false);
        assertEquals(10, tick(leader, a, base).health());
        pool.leave(third);
        assertEquals(18, tick(leader, a, base).health());
        pool.leave(other);
        assertEquals(20, tick(leader, a, base).health());
    }
}

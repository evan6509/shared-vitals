package com.evanchubbuck.sharedvitals.server;

import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.IdentityHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharingTest {
    private final Map<Player, Runnable> tasks = new IdentityHashMap<>();
    private final Map<Player, PlayerState> registryFixtures = new IdentityHashMap<>();
    private final Sharing sharing = new Sharing(new Platform(mock(Plugin.class)) {
        @Override Vitals read(Player player) {
            var raw = super.read(player);
            var state = registryFixtures.get(player);
            if (state == null || state.boost == null) return raw;
            return new Vitals(raw.health(), raw.absorption(), raw.food(), raw.saturation(), raw.exhaustion(),
                    Map.of("minecraft:health_boost", state.boost));
        }

        @Override Runnable watch(Player player, Runnable tick, Runnable retired) {
            tasks.put(player, tick);
            return () -> tasks.remove(player);
        }
    });
    private final PlayerState a = new PlayerState(), b = new PlayerState();

    private void join(PlayerState state) {
        var event = new PlayerJoinEvent(state.player, null);
        state.onDeath = () -> state.die(sharing);
        sharing.join(event);
    }

    private void tick(PlayerState... players) {
        for (var state : players) tasks.get(state.player).run();
    }

    @Test void onePackagedJarAndOneApi() throws Exception {
        assertTrue(Sharing.class.getProtectionDomain().getCodeSource().getLocation().getPath().endsWith(".jar"));
        assertEquals(1, java.util.Collections.list(getClass().getClassLoader().getResources("org/bukkit/Server.class")).size());
        var platform = Platform.create(mock(Plugin.class));
        boolean spigot = System.getProperty("platform").startsWith("Spigot");
        assertEquals(spigot ? "Platform" : "RegionPlatform", platform.getClass().getSimpleName());
    }

    @Test void mergeConcurrentDamageHealingAndExhaustionWithoutFeedback() {
        a.absorption = 4;
        a.exhaustion = 3;
        a.food = 12;
        join(a);
        join(b);
        assertEquals(4, b.absorption);
        assertEquals(12, b.food);
        assertEquals(0, b.exhaustion);
        a.absorption = b.absorption = 0;
        a.health -= 2;
        b.health -= 3;
        b.food += 4;
        b.saturation += 3;
        a.exhaustion += .5f;
        b.exhaustion += 1;
        tick(a, b, a);
        assertEquals(11, a.health);
        assertEquals(11, b.health);
        assertEquals(16, a.food);
        assertEquals(8, a.saturation);
        assertEquals(4.5f, a.exhaustion);
        a.saturation--;
        a.exhaustion -= 4;
        b.health += 3;
        a.health += 1;
        tick(b, a, b, a, b);
        assertEquals(15, a.health);
        assertEquals(15, b.health);
        assertEquals(7, b.saturation);
        assertEquals(.5f, a.exhaustion);
        assertEquals(0, b.exhaustion);
    }

    @Test void exclusionRejoinQuitFlushAndCap() {
        a.health = 17;
        join(a);
        b.mode = GameMode.CREATIVE;
        join(b);
        assertEquals(20, b.health);
        b.mode = GameMode.ADVENTURE;
        b.max = 14;
        b.health = 8;
        tick(b, a);
        assertEquals(14, b.health);
        assertEquals(14, a.health);
        b.mode = GameMode.SPECTATOR;
        b.health = 3;
        tick(b);
        a.health = 16;
        tick(a);
        assertEquals(16, a.health);
        var stale = tasks.get(a.player);
        a.health = 11;
        var quit = new PlayerQuitEvent(a.player, null);
        sharing.quit(quit);
        assertTrue(tasks.containsKey(b.player));
        assertFalse(tasks.containsKey(a.player));
        a.health = 1;
        stale.run();
        b.mode = GameMode.SURVIVAL;
        tick(b);
        assertEquals(11, b.health);
        sharing.close();
        assertTrue(tasks.isEmpty());
    }

    @Test void realDeathLatePropagationAndFirstRespawnOnly() {
        a.food = 7;
        a.absorption = 2;
        join(a);
        join(b);
        a.die(sharing);
        var late = new PlayerState();
        join(late);
        assertEquals(1, late.deaths);
        a.respawn(sharing);
        tick(a);
        assertEquals(20, a.health);
        assertEquals(20, a.food);
        assertEquals(5, a.saturation);
        assertEquals(0, a.absorption);
        a.health = 13;
        tick(a, b, b, a);
        assertEquals(1, b.deaths);
        assertEquals(13, a.health);
        b.respawn(sharing);
        tick(b, a);
        assertEquals(13, b.health);
        assertEquals(0, b.absorption);
    }

    @Test void quitBeforeScheduledDeathCannotDodgeItByReconnecting() {
        join(a);
        join(b);
        a.die(sharing);
        sharing.quit(new PlayerQuitEvent(b.player, null));
        a.respawn(sharing);
        tick(a);
        a.health = 13;
        tick(a);
        var replacement = new PlayerState();
        replacement.id = b.id;
        join(replacement);
        tick(replacement, a);
        assertEquals(1, replacement.deaths);
        assertEquals(13, a.health);
        replacement.respawn(sharing);
        tick(replacement, a);
        assertEquals(13, replacement.health);
        sharing.quit(new PlayerQuitEvent(replacement.player, null));
        var again = new PlayerState();
        again.id = b.id;
        join(again);
        assertEquals(0, again.deaths);
        assertEquals(13, again.health);
    }

    @Test void secondDeathBeforeFirstLivingSampleEndsNewLife() {
        join(a);
        join(b);
        a.die(sharing);
        a.respawn(sharing);
        tick(a, b);
        assertEquals(1, b.deaths);
        b.respawn(sharing);
        b.die(sharing);
        tick(a);
        assertEquals(1, a.deaths);
    }

    @Test void firstDeathAfterSpectatorRespawnEndsTheCurrentLife() {
        join(a);
        join(b);
        a.die(sharing);
        tick(b);
        b.respawn(sharing);
        b.mode = GameMode.SPECTATOR;
        tick(b);
        a.respawn(sharing);
        tick(a);
        b.mode = GameMode.SURVIVAL;
        tick(b);
        b.die(sharing);
        tick(a);
        assertEquals(1, a.deaths);
    }

    @Test void combinedNonlethalHitsKillExactlyOnce() {
        join(a);
        join(b);
        a.health = 7;
        b.health = 8;
        tick(a, b, a, b, a);
        assertEquals(1, a.deaths);
        assertEquals(1, b.deaths);
    }

    @Test void onePeriodicSourceAndNormalDirectChanges() {
        join(a);
        join(b);
        for (var cause : EntityDamageEvent.DamageCause.values()) {
            var event = mock(EntityDamageEvent.class);
            when(event.getEntity()).thenReturn(b.player);
            when(event.getCause()).thenReturn(cause);
            sharing.damage(event);
            boolean periodic = switch (cause) {
                case POISON, WITHER, STARVATION -> true;
                default -> false;
            };
            verify(event, times(periodic ? 1 : 0)).setCancelled(true);
        }
        for (var reason : EntityRegainHealthEvent.RegainReason.values()) {
            var event = new EntityRegainHealthEvent(b.player, 1, reason);
            sharing.heal(event);
            assertEquals(switch (reason) {
                case REGEN, SATIATED, MAGIC_REGEN -> true;
                default -> false;
            }, event.isCancelled());
        }
        for (var reason : EntityExhaustionEvent.ExhaustionReason.values()) {
            var event = new EntityExhaustionEvent(b.player, reason, 1);
            sharing.exhaustion(event);
            assertEquals(switch (reason) {
                case REGEN, HUNGER_EFFECT -> true;
                default -> false;
            }, event.isCancelled());
        }
        b.health = 18;
        a.mode = GameMode.SPECTATOR;
        tick(a, b);
        var heal = new EntityRegainHealthEvent(b.player, 1, EntityRegainHealthEvent.RegainReason.SATIATED);
        sharing.heal(heal);
        assertFalse(heal.isCancelled());
    }

    @Test void peacefulPassiveFoodTicksOnceButEatingStillCounts() {
        when(b.world.getDifficulty()).thenReturn(Difficulty.PEACEFUL);
        a.food = 10;
        join(a);
        join(b);
        a.food++;
        b.food++;
        tick(b, a, b);
        assertEquals(11, b.food);
        var event = mock(FoodLevelChangeEvent.class);
        when(event.getEntity()).thenReturn(b.player);
        when(event.getFoodLevel()).thenReturn(15);
        sharing.food(event);
        b.food += 4;
        tick(b, a);
        assertEquals(15, a.food);
    }

    @Test void quitBeforeDeathDeliveryOrWithLethalDelta() {
        join(a);
        join(b);
        a.health = 7;
        tick(a);
        b.health = 8;
        sharing.quit(new PlayerQuitEvent(b.player, null));
        tick(a);
        assertEquals(1, a.deaths);
        a.respawn(sharing);
        tick(a);
        a.health = 12;
        tick(a);
        var replacement = new PlayerState();
        replacement.id = b.id;
        join(replacement);
        tick(replacement, a);
        assertEquals(1, replacement.deaths);
        assertEquals(12, a.health);
        replacement.respawn(sharing);
        tick(replacement, a);
        assertEquals(12, replacement.health);
        sharing.quit(new PlayerQuitEvent(replacement.player, null));
        join(b);
        assertEquals(12, b.health);
    }

    @Test void capAppliesAfterSharedBoostAndRespectsVeto() {
        var boost = mock(org.bukkit.potion.PotionEffect.class);
        when(boost.getDuration()).thenReturn(200);
        a.boost = boost;
        a.health = 24;
        var lower = new PlayerState();
        lower.max = 18;
        var veto = new PlayerState();
        veto.rejectEffects = true;
        // Bukkit's PotionEffectType needs a live registry. Substitute just the
        // registry lookup while exercising real effect writes and cap readback.
        for (var state : java.util.List.of(a, b, lower, veto)) registryFixtures.put(state.player, state);
        join(a);
        join(b);
        tick(a, b);
        assertEquals(24, a.health);
        assertEquals(24, b.health);
        a.die(sharing);
        tick(b);
        a.boost = b.boost = null;
        a.respawn(sharing);
        tick(a);
        a.boost = boost;
        a.health = 24;
        tick(a);
        b.respawn(sharing);
        tick(b, a);
        assertEquals(24, a.health);
        assertEquals(24, b.health);
        join(lower);
        tick(a);
        assertEquals(22, a.health);
        join(veto);
        tick(a);
        assertEquals(20, a.health);
        assertNull(veto.boost);
        verify(veto.player, times(1)).addPotionEffect(boost);
    }

    @Test void foodHealAndCostUseSharedCap() {
        b.max = b.health = 10;
        join(a);
        join(b);
        tick(a);
        for (int health : new int[]{10, 8}) {
            a.health = health;
            tick(a);
            var heal = new EntityRegainHealthEvent(a.player, 1, EntityRegainHealthEvent.RegainReason.SATIATED);
            sharing.heal(heal);
            if (!heal.isCancelled()) a.health++;
            var cost = new EntityExhaustionEvent(a.player, EntityExhaustionEvent.ExhaustionReason.REGEN, 6);
            sharing.exhaustion(cost);
            if (!cost.isCancelled()) a.exhaustion += 6;
            tick(a, b);
            assertEquals(health == 10 ? 10 : 9, b.health);
            assertEquals(health == 10 ? 0 : 6, a.exhaustion);
        }
    }
}

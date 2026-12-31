package com.evanchubbuck.sharedvitals.server;

import io.papermc.paper.threadedregions.EntityScheduler.EntitySchedulerTickList;
import io.papermc.paper.threadedregions.scheduler.FoliaEntityScheduler;
import org.bukkit.Server;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FoliaTest {
    private final Plugin plugin = mock(Plugin.class);
    private final Server server = mock(Server.class);
    private final ExecutorService west = Executors.newSingleThreadExecutor();
    private final ExecutorService east = Executors.newSingleThreadExecutor();
    private Sharing sharing;

    private final class User {
        final PlayerState state = new PlayerState();
        final CraftEntity craft = new CraftEntity();
        ExecutorService region;
        boolean owns = true;

        User(ExecutorService owner) throws Exception {
            migrate(owner);
            state.scheduler = new FoliaEntityScheduler(craft);
            state.onDeath = () -> state.die(sharing);
            when(server.isOwnedByCurrentRegion(state.player)).thenAnswer(call ->
                    owns && Thread.currentThread() == craft.getHandleRaw().owner);
            sharing.watch(state.player);
        }

        void migrate(ExecutorService destination) throws Exception {
            region = destination;
            region.submit(() -> {
                state.owner = craft.getHandleRaw().owner = Thread.currentThread();
                craft.taskScheduler.registerTo(new EntitySchedulerTickList());
            }).get();
        }

        Future<?> advance() {
            return region.submit(craft.taskScheduler::executeTick);
        }

        void tick() throws Exception {
            advance().get();
        }

        void retire() throws Exception {
            region.submit(() -> {
                state.owner = craft.getHandleRaw().owner = null;
                craft.taskScheduler.retire();
            }).get();
        }
    }

    @BeforeEach void start() {
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getServer()).thenReturn(server);
        sharing = new Sharing(Platform.create(plugin));
    }

    @AfterEach void close() {
        sharing.close();
        west.close();
        east.close();
        verify(plugin, never()).getLogger(); // Scheduler catches exceptions and logs them.
        verify(server, never()).getScheduler();
        verify(server, never()).getGlobalRegionScheduler();
    }

    @Test void simultaneousCrossRegionUpdatesThenMigrationAndRetirement() throws Exception {
        var a = new User(west);
        var b = new User(east);
        a.state.food = 10;
        a.state.absorption = 3;
        a.tick();
        b.tick();
        assertEquals(10, b.state.food);
        assertEquals(3, b.state.absorption);
        a.state.absorption = 1;
        b.state.absorption = 0;
        b.state.health -= 2;
        a.state.food += 2;
        b.state.food += 4;
        a.state.exhaustion = 1;
        b.state.exhaustion = 2;
        var left = a.advance();
        var right = b.advance();
        left.get();
        right.get();
        a.tick();
        b.tick();
        for (var state : new PlayerState[]{a.state, b.state}) {
            assertEquals(16, state.health);
            assertEquals(16, state.food);
            assertEquals(0, state.absorption);
        }
        assertEquals(3, a.state.exhaustion);
        for (int i = 0; i < 25; ++i) {
            a.state.health -= 1;
            b.state.health += 1;
            left = a.advance();
            right = b.advance();
            left.get();
            right.get();
            a.tick();
            b.tick();
            assertEquals(16, a.state.health);
            assertEquals(16, b.state.health);
        }
        b.migrate(west);
        assertThrows(IllegalStateException.class, b.craft.taskScheduler::executeTick);
        a.state.health = 12;
        a.tick();
        b.owns = false;
        b.tick();
        assertEquals(16, b.state.health);
        b.owns = true;
        b.tick();
        assertEquals(12, b.state.health);
        a.retire();
        sharing.watch(a.state.player); // scheduling after retirement returns null
        b.tick();
        assertEquals(3, b.state.exhaustion);
        var replacement = new User(east);
        replacement.tick();
        assertEquals(12, replacement.state.health);
    }

    @Test void retiredPlayerStillOwesDeathOnAnotherRegion() throws Exception {
        var a = new User(west);
        var b = new User(east);
        a.tick();
        b.tick();
        west.submit(() -> a.state.die(sharing)).get();
        b.retire();
        a.state.health = 20;
        a.tick();
        a.state.health = 12;
        a.tick();
        var replacement = new User(west);
        replacement.state.id = b.state.id;
        replacement.tick();
        assertEquals(1, replacement.state.deaths);
        replacement.migrate(east);
        replacement.state.health = 20;
        replacement.tick();
        a.tick();
        assertEquals(12, replacement.state.health);
        assertEquals(12, a.state.health);
        assertEquals(1, replacement.state.deaths);
    }

    @Test void asyncRespawnAndDeathBeforeAnotherLivingSample() throws Exception {
        var a = new User(west);
        var b = new User(east);
        a.tick();
        b.tick();
        west.submit(() -> a.state.die(sharing)).get();
        a.state.health = 20;
        a.tick();
        b.tick();
        assertEquals(1, b.state.deaths);
        east.submit(() -> {
            b.state.health = 20; // Folia restored health without a Bukkit respawn event.
            b.state.die(sharing);
        }).get();
        a.tick();
        assertEquals(1, a.state.deaths);
    }

    @Test void deathWhileOtherRegionIsPaused() throws Exception {
        var a = new User(west);
        var b = new User(east);
        a.tick();
        b.tick();
        west.submit(() -> a.state.die(sharing)).get();
        a.migrate(east);
        a.state.health = 20; // Folia async respawn without a Bukkit event
        a.tick();
        a.state.health = 14;
        a.tick();
        b.tick();
        assertEquals(1, b.state.deaths);
        east.submit(() -> b.state.respawn(sharing)).get();
        b.tick();
        a.tick();
        assertEquals(14, a.state.health);
        assertEquals(14, b.state.health);
    }

    @Test void pendingDeathSurvivesQuitAndReplacement() throws Exception {
        var a = new User(west);
        var b = new User(east);
        a.tick();
        b.tick();
        west.submit(() -> a.state.die(sharing)).get();
        east.submit(() -> sharing.quit(new org.bukkit.event.player.PlayerQuitEvent(b.state.player, (String) null))).get();
        b.retire();
        a.state.health = 20;
        a.tick();
        a.state.health = 13;
        a.tick();
        var replacement = new User(east);
        replacement.state.id = b.state.id;
        replacement.tick();
        replacement.tick();
        assertEquals(1, replacement.state.deaths);
        replacement.state.health = 20;
        replacement.tick();
        a.tick();
        assertEquals(13, a.state.health);
        assertEquals(13, replacement.state.health);
    }
}

package com.evanchubbuck.sharedvitals;

import com.evanchubbuck.sharedvitals.SharedVitalsGameTests.Fixture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.lang.reflect.Proxy;
import java.util.List;

/** Registered only when the requested companion JAR is on the runtime classpath. */
public final class LinkedHardcoreGameTests {
    @GameTest
    public void linkedDeathCommitsBeforeCompanionListener(GameTestHelper helper) throws Exception {
        helper.assertTrue(SharedVitalsSettings.linkedHardcoreInstalled(), "The requested companion did not load");
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            var victim = f.player();
            String generation = SharedVitalsGameTests.currentGeneration();
            // Invoke only our callback. No other AFTER_DEATH listener can create the record.
            f.state.died(victim, victim.damageSources().genericKill());
            helper.assertTrue(f.state.waitingForTransfer() && !f.state.isDirty(), "Ended world flushed immediately");
            var outbox = f.journal.path();
            var deaths = JsonParser.parseString(Files.readString(outbox)).getAsJsonObject().getAsJsonArray("deaths");
            int matches = 0;
            for (var entry : deaths) {
                var death = entry.getAsJsonObject();
                if (death.get("playerUuid").getAsString().equals(victim.getUUID().toString())
                        && death.get("generationId").getAsString().equals(generation)) matches++;
            }
            helper.assertValueEqual(matches, 1, "One durable record before the companion listener runs");
            helper.assertValueEqual(f.reportedDeaths(), List.of(), "Preparation never sends a duplicate frame");
        }
        helper.succeed();
    }

    @GameTest
    public void linkedModeDefersHistoricalStandaloneDeath(GameTestHelper helper) throws Exception {
        helper.assertTrue(SharedVitalsSettings.linkedHardcoreInstalled(), "The requested Linked Hardcore mod did not load");
        for (boolean startup : new boolean[]{false, true}) {
            try (var f = new Fixture(helper)) {
                var a = f.player();
                var b = f.player();
                var profile = b.getGameProfile();
                b.showEndCredits();
                a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
                f.server.getPlayerList().remove(b);
                var next = f.respawn(a);
                next.setHealth(13);
                f.reportedDeaths(); // Drain the standalone victim's original report.
                var active = f.state;
                if (startup) {
                    active = f.diskReload();
                    f.state.leave(next);
                    f.server.getDataStorage().set(SharedVitalsState.TYPE, active);
                    f.linkedMode(true);
                    SharedVitalsSettings.start(f.server);
                    active.join(next);
                } else {
                    helper.assertValueEqual(f.command(next, "sharedvitals linkedhardcore true", true), 1, "Enable integration");
                }
                var returned = f.player(profile, p -> {});
                active.tick(f.server);
                helper.assertTrue(returned.isAlive() && returned.isSpectator(), "Historical death stays out of the linked run");
                assertSpectatorPackets(f, returned);
                helper.assertValueEqual(f.deaths(returned), 0, "No synthetic death is created");
                helper.assertTrue(f.reportedDeaths().isEmpty(), "A standalone debt sends no Linked Hardcore report");
                helper.assertFalse(active.waitingForTransfer(), "No transfer starts");
                helper.assertValueEqual(next.getHealth(), 13F, "Other players keep the current pool");
            }
        }
        helper.succeed();
    }

    private static void assertSpectatorPackets(Fixture f, ServerPlayer player) {
        f.takePackets(player);
        for (var mode : List.of(GameType.SURVIVAL, GameType.ADVENTURE)) {
            player.setGameMode(mode);
            f.helper.assertTrue(player.isSpectator(), "Cannot resume a previous standalone life");
            f.helper.assertFalse(f.takePackets(player).stream().anyMatch(packet ->
                            packet instanceof ClientboundGameEventPacket event
                                    && event.getEvent() == ClientboundGameEventPacket.CHANGE_GAME_MODE
                                    && event.getParam() != GameType.SPECTATOR.getId()),
                    "The client receives no conflicting game mode");
        }
    }

    @GameTest
    public void linkedStartupBeforeFirstStandaloneRespawn(GameTestHelper helper) throws Exception {
        helper.assertTrue(SharedVitalsSettings.linkedHardcoreInstalled(), "The requested Linked Hardcore mod did not load");
        try (var f = new Fixture(helper)) {
            var a = f.player();
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            f.reportedDeaths();
            var loaded = f.diskReload();
            f.state.leave(a);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            f.linkedMode(true);
            SharedVitalsSettings.start(f.server);
            var late = f.player();
            helper.assertTrue(late.isAlive() && late.isSpectator(), "A closed standalone pool waits for a real respawn");
            helper.assertTrue(f.reportedDeaths().isEmpty(), "Joining cannot report the old death");
            assertSpectatorPackets(f, late);
            helper.assertFalse(loaded.waitingForTransfer(), "The standalone save cannot start a linked transfer");
            var next = f.respawn(a);
            helper.assertTrue(next.isAlive() && !next.isSpectator(), "A real respawn still opens the next life");
            late.setGameMode(GameType.SURVIVAL);
            helper.assertTrue(loaded.contains(late), "Newcomers may participate once the next life is open");
        }
        helper.succeed();
    }

    @GameTest
    public void actualLinkedHardcoreWaitAndCountdownAreCompatible(GameTestHelper helper) throws Exception {
        helper.assertTrue(SharedVitalsSettings.linkedHardcoreInstalled(), "The requested Linked Hardcore mod did not load");
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            var a = f.player();
            var b = f.player();
            Class<?> configType = Class.forName("dev.linkedhardcore.fabric.config.ModConfig");
            Class<?> notifierType = Class.forName("dev.linkedhardcore.fabric.death.TransferReadyNotifier");
            Class<?> countdownType = Class.forName("dev.linkedhardcore.fabric.death.TransferCountdown");
            Object config = configType.getConstructor(String.class, int.class, int.class).newInstance("test", 10, 0);
            int[] ready = {0};
            Object notifier = Proxy.newProxyInstance(notifierType.getClassLoader(), new Class<?>[]{notifierType},
                    (proxy, method, args) -> { ready[0]++; return null; });
            Object countdown = countdownType.getConstructor(configType, notifierType).newInstance(config, notifier);
            countdownType.getMethod("waitForServer", MinecraftServer.class).invoke(countdown, f.server);
            helper.assertTrue(f.state.waitingForTransfer(), "Actual WAIT_FOR_SERVER latches sources without a local death");
            helper.assertTrue(a.isSpectator() && b.isSpectator(), "Actual wait flow leaves everyone in spectator");
            countdownType.getMethod("start", MinecraftServer.class).invoke(countdown, f.server);
            countdownType.getMethod("tick", MinecraftServer.class).invoke(countdown, f.server);
            helper.assertValueEqual(ready[0], 1, "Actual countdown still signals TRANSFER_READY");
            helper.assertValueEqual(f.deaths(a) + f.deaths(b), 0, "Remote deaths create no local deaths");
        }
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            var a = f.player();
            Class<?> configType = Class.forName("dev.linkedhardcore.fabric.config.ModConfig");
            Class<?> notifierType = Class.forName("dev.linkedhardcore.fabric.death.TransferReadyNotifier");
            Class<?> countdownType = Class.forName("dev.linkedhardcore.fabric.death.TransferCountdown");
            Object config = configType.getConstructor(String.class, int.class, int.class).newInstance("test", 10, 0);
            Object notifier = Proxy.newProxyInstance(notifierType.getClassLoader(), new Class<?>[]{notifierType},
                    (proxy, method, args) -> null);
            Object countdown = countdownType.getConstructor(configType, notifierType).newInstance(config, notifier);
            countdownType.getMethod("start", MinecraftServer.class).invoke(countdown, f.server);
            helper.assertTrue(f.state.waitingForTransfer() && a.isSpectator(), "Direct PREPARE_TRANSFER also latches the source");
        }
        helper.succeed();
    }

    @GameTest
    public void actualLinkedWaitRespawnsVictimWithoutReopeningRun(GameTestHelper helper) throws Exception {
        helper.assertTrue(SharedVitalsSettings.linkedHardcoreInstalled(), "The requested Linked Hardcore mod did not load");
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            var a = f.player();
            var b = f.player();
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            Class<?> configType = Class.forName("dev.linkedhardcore.fabric.config.ModConfig");
            Class<?> notifierType = Class.forName("dev.linkedhardcore.fabric.death.TransferReadyNotifier");
            Class<?> countdownType = Class.forName("dev.linkedhardcore.fabric.death.TransferCountdown");
            Object config = configType.getConstructor(String.class, int.class, int.class).newInstance("test", 10, 0);
            Object notifier = Proxy.newProxyInstance(notifierType.getClassLoader(), new Class<?>[]{notifierType},
                    (proxy, method, args) -> null);
            Object countdown = countdownType.getConstructor(configType, notifierType).newInstance(config, notifier);
            countdownType.getMethod("waitForServer", MinecraftServer.class).invoke(countdown, f.server);
            var replacement = a.connection.player;
            helper.assertTrue(replacement != a && replacement.isAlive(), "Linked Hardcore uses vanilla respawn for the dead victim");
            helper.assertTrue(replacement.isSpectator() && b.isSpectator(), "Victim and survivors remain spectators");
            helper.assertTrue(f.state.waitingForTransfer(), "Vanilla respawn leaves the source run ended");
            helper.assertValueEqual(f.reportedDeaths(), List.of(a.getUUID()), "Wait/respawn produces no second death report");
        }
        helper.succeed();
    }
}

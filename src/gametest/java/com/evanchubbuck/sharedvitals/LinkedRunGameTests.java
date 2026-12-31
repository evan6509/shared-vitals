package com.evanchubbuck.sharedvitals;

import com.evanchubbuck.sharedvitals.SharedVitalsGameTests.Fixture;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.GameType;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

/** Each entrypoint gets a fresh backend. A real Linked Hardcore world can end only once. */
public final class LinkedRunGameTests {
    public static final class Death {
        @GameTest
        public void selectedDeathAndRespawn(GameTestHelper helper) throws Exception {
            try (var f = admittedRun(helper, true)) {
                var victim = f.player();
                var other = f.player();
                helper.assertFalse(victim.isSpectator() || other.isSpectator(), "The active assignment admits both players");
                victim.setHealth(13);
                other.getFoodData().setFoodLevel(9);
                victim.addEffect(new MobEffectInstance(MobEffects.SPEED, 100));
                helper.assertValueEqual(other.getHealth(), 13F, "Selected run shares health");
                helper.assertValueEqual(victim.getFoodData().getFoodLevel(), 9, "Selected run shares hunger");
                helper.assertTrue(other.hasEffect(MobEffects.SPEED), "Selected run shares effects");
                f.expectCommandFailure(victim, "sharedvitals linkedhardcore false", true);
                victim.hurtServer(victim.level(), victim.damageSources().genericKill(), Float.MAX_VALUE);
                helper.assertTrue(f.state.waitingForTransfer() && other.isAlive() && other.isSpectator(),
                        "Only the victim dies and the source is closed");
                helper.assertValueEqual(f.deaths(other), 0, "No synthetic death");
                var backend = new Backend(f);
                backend.end(null);
                backend.waitForServer();
                var replacement = victim.connection.player;
                helper.assertTrue(replacement != victim && replacement.isAlive() && replacement.isSpectator(),
                        "Linked Hardcore performs a vanilla respawn into spectator");
                helper.assertValueEqual(f.reportedDeaths(generation()), List.of(victim.getUUID()), "Exactly one original victim report");
                replacement.setGameMode(GameType.SURVIVAL);
                helper.assertTrue(replacement.isSpectator() && f.state.waitingForTransfer(), "Respawn cannot reopen the run");
            }
            helper.succeed();
        }
    }

    public static final class Wait {
        @GameTest
        public void validatedWaitAndCountdown(GameTestHelper helper) throws Exception {
            try (var f = admittedRun(helper, true)) {
                var player = f.player();
                var backend = new Backend(f);
                backend.waitForServer();
                helper.assertFalse(f.state.waitingForTransfer() || player.isSpectator(), "A stale wait cannot end active play");
                backend.end(null);
                backend.waitForServer();
                helper.assertTrue(f.state.waitingForTransfer() && player.isSpectator(), "Accepted wait closes the source");
                backend.countdown(player);
                helper.assertValueEqual(f.deaths(player), 0, "Remote death creates no local death");
            }
            helper.succeed();
        }
    }

    public static final class Direct {
        @GameTest
        public void validatedDirectCountdown(GameTestHelper helper) throws Exception {
            try (var f = admittedRun(helper, true)) {
                var player = f.player();
                var backend = new Backend(f);
                backend.prepare(UUID.randomUUID());
                helper.assertFalse(f.state.waitingForTransfer() || player.isSpectator(), "Active play rejects a stale prepare");
                backend.countdown(player);
                helper.assertTrue(f.state.waitingForTransfer() && player.isSpectator(), "Direct scoped prepare closes the source");
            }
            helper.succeed();
        }
    }

    public static final class None {
        @GameTest
        public void unselectedModifierStaysInactive(GameTestHelper helper) throws Exception {
            try (var f = admittedRun(helper, false)) {
                f.linkedMode(true); // Even a legacy opt-in cannot override the proxy.
                var a = f.player();
                var b = f.player();
                f.state.tick(f.server);
                helper.assertFalse(a.isSpectator() || b.isSpectator(), "Plain Linked Hardcore admits both players");
                f.expectCommandFailure(a, "sharedvitals linkedhardcore true", true);
                a.setHealth(11);
                a.getFoodData().setFoodLevel(8);
                a.addEffect(new MobEffectInstance(MobEffects.SPEED, 100));
                helper.assertValueEqual(b.getHealth(), 20F, "No shared damage");
                helper.assertValueEqual(b.getFoodData().getFoodLevel(), 20, "No shared hunger");
                helper.assertFalse(b.hasEffect(MobEffects.SPEED), "No shared effects");
                a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
                helper.assertFalse(f.state.waitingForTransfer(), "No Shared Vitals death latch");
                helper.assertTrue(b.isAlive() && b.isSpectator(), "Linked Hardcore still handles the death");
                helper.assertValueEqual(f.reportedDeaths(generation()), List.of(a.getUUID()), "The backend reports its own death");
                var backend = new Backend(f);
                backend.end(null);
                backend.waitForServer();
                helper.assertFalse(f.state.waitingForTransfer(), "No Shared Vitals transfer latch");
            }
            helper.succeed();
        }
    }

    private static Fixture admittedRun(GameTestHelper helper, boolean selected) throws ReflectiveOperationException {
        // Embedded players skip the login query, so run its real admission check before placing them.
        var selector = backendField("selector");
        var admit = selector.getClass().getDeclaredMethod("admit");
        admit.setAccessible(true);
        admit.invoke(selector);
        helper.assertTrue(SharedVitalsSettings.proxyManaged(), "The companion must expose modifier selection");
        helper.assertValueEqual(SharedVitalsSettings.sharingActive(), selected, "Use the admitted modifier");
        return new Fixture(helper);
    }

    private static Object backendField(String name) throws ReflectiveOperationException {
        var field = Class.forName("dev.linkedhardcore.fabric.LinkedHardcoreMod").getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static String generation() throws Exception {
        var path = FabricLoader.getInstance().getConfigDir().resolve("linkedhardcore/world-generation.json");
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject().get("generationId").getAsString();
    }

    /** Exercise the companion's registered messenger and countdown, including its actual packet codec. */
    private static final class Backend {
        private final Fixture f;
        private final Object messenger;

        Backend(Fixture f) throws ReflectiveOperationException {
            this.f = f;
            messenger = backendField("messenger");
        }

        void end(UUID token) throws Exception {
            var path = FabricLoader.getInstance().getConfigDir().resolve("linkedhardcore/modifier.json");
            var assignment = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
            assignment.addProperty("state", "ENDED");
            if (token != null) assignment.addProperty("transferToken", token.toString());
            Files.writeString(path, assignment.toString());
        }

        void receive(byte[] frame) throws ReflectiveOperationException {
            var receive = messenger.getClass().getDeclaredMethod("handleInbound", MinecraftServer.class, byte[].class);
            receive.setAccessible(true);
            receive.invoke(messenger, f.server, frame);
        }

        void waitForServer() throws ReflectiveOperationException {
            receive(new byte[]{0x06});
        }

        void prepare(UUID token) throws ReflectiveOperationException {
            receive(ByteBuffer.allocate(17).put((byte) 0x0d)
                    .putLong(token.getMostSignificantBits()).putLong(token.getLeastSignificantBits()).array());
        }

        void countdown(ServerPlayer player) throws Exception {
            UUID token = UUID.randomUUID();
            end(token);
            boolean waiting = f.state.waitingForTransfer();
            prepare(UUID.randomUUID());
            f.helper.assertValueEqual(f.state.waitingForTransfer(), waiting, "Wrong token cannot change the latch");
            prepare(token);
            var field = messenger.getClass().getDeclaredField("transferCountdown");
            field.setAccessible(true);
            var countdown = field.get(messenger);
            countdown.getClass().getMethod("tick", MinecraftServer.class).invoke(countdown, f.server);
            int ready = 0;
            for (var packet : f.takePackets(player)) {
                if (!(packet instanceof ClientboundCustomPayloadPacket custom)
                        || !custom.payload().type().id().toString().equals("linkedhardcore:main")) continue;
                byte[] frame = (byte[]) custom.payload().getClass().getMethod("data").invoke(custom.payload());
                var data = ByteBuffer.wrap(frame);
                f.helper.assertValueEqual(data.get(), (byte) 0x0e, "Expected scoped TRANSFER_READY");
                f.helper.assertValueEqual(new UUID(data.getLong(), data.getLong()), token, "Echo the accepted token");
                f.helper.assertFalse(data.hasRemaining(), "No trailing bytes");
                ready++;
            }
            f.helper.assertValueEqual(ready, 1, "One ready frame for the accepted countdown");
        }
    }
}

package com.evanchubbuck.sharedvitals;

import com.evanchubbuck.sharedvitals.mixin.FoodDataAccessor;
import com.mojang.authlib.GameProfile;
import com.mojang.serialization.JsonOps;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.SavedDataStorage;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.io.IOException;

public final class SharedVitalsGameTests {
    private static final Map<UUID, Integer> DEATHS = new HashMap<>();
    static {
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) DEATHS.computeIfPresent(player.getUUID(), (id, count) -> count + 1);
        });
    }

    @GameTest
    public void damageAndHealingShareImmediately(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.hurtServer(a.level(), a.damageSources().generic(), 6);
            helper.assertValueEqual(a.getHealth(), 14F, "Vanilla damage is applied");
            helper.assertValueEqual(b.getHealth(), 14F, "Damage reaches the second player immediately");
            b.heal(3);
            helper.assertValueEqual(a.getHealth(), 17F, "Healing from either player reaches the pool");
            helper.assertValueEqual(b.getHealth(), 17F, "Both players have identical health");
        }
        helper.succeed();
    }

    @GameTest
    public void simultaneousHitsAccumulate(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.hurtServer(a.level(), a.damageSources().generic(), 4);
            helper.assertValueEqual(DamageCooldown.get(b), 0, "Shared feedback does not grant damage immunity");
            b.hurtServer(b.level(), b.damageSources().generic(), 5);
            helper.assertValueEqual(a.getHealth(), 11F, "Hits on different players in one tick accumulate");
            helper.assertValueEqual(b.getHealth(), 11F, "No stale health overwrites a hit");
        }
        helper.succeed();
    }

    @GameTest
    public void sharedHitSendsHurtFeedbackWithoutAnotherHit(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var observer = f.player();
            observer.setGameMode(GameType.CREATIVE);
            b.setPos(a.position());
            observer.setPos(a.position());
            var armor = new ItemStack(Items.DIAMOND_CHESTPLATE);
            b.setItemSlot(EquipmentSlot.CHEST, armor);
            var movement = b.getDeltaMovement();
            f.takePackets(a);
            f.takePackets(b);
            f.takePackets(observer);
            a.hurtServer(a.level(), a.damageSources().generic(), 6);
            var packets = f.takePackets(b);
            helper.assertValueEqual(packets.stream().filter(packet -> packet instanceof ClientboundDamageEventPacket event
                    && event.entityId() == b.getId()).count(), 1L, "Teammate receives one vanilla damage feedback event");
            helper.assertValueEqual(packets.stream().filter(packet -> packet instanceof ClientboundHurtAnimationPacket event
                    && event.id() == b.getId() && event.yaw() == a.getHurtDir()).count(), 1L,
                    "Teammate receives one camera flinch with the victim's hurt direction");
            var victimPackets = f.takePackets(a);
            helper.assertValueEqual(victimPackets.stream().filter(packet -> packet instanceof ClientboundDamageEventPacket event
                    && event.entityId() == a.getId()).count(), 1L, "The original victim's feedback is not duplicated");
            helper.assertValueEqual(victimPackets.stream().filter(packet -> packet instanceof ClientboundSoundPacket sound
                    && sound.getSound().value() == SoundEvents.PLAYER_HURT).count(), 1L,
                    "Nearby players hear the teammate's hurt sound through the server sound path");
            helper.assertValueEqual(f.takePackets(observer).stream().filter(packet -> packet instanceof ClientboundSoundPacket sound
                    && sound.getSound().value() == SoundEvents.PLAYER_HURT).count(), 2L,
                    "An observer hears the actual victim and the teammate once each");
            helper.assertValueEqual(b.getHealth(), 14F, "Shared health damage is applied exactly once");
            helper.assertValueEqual(b.getAbsorptionAmount(), 0F, "Feedback does not generate absorption");
            helper.assertValueEqual(armor.getDamageValue(), 0, "Feedback does not damage teammate armor");
            helper.assertValueEqual(DamageCooldown.get(b), 0, "Feedback does not suppress a later real hit");
            helper.assertValueEqual(b.hurtTime, 10, "Server also records the hurt animation");
            helper.assertValueEqual(b.getDeltaMovement(), movement, "Visual feedback does not move teammates");
        }
        helper.succeed();
    }

    @GameTest
    public void healthSynchronizationDoesNotSendHurtFeedback(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            a.setHealth(12);
            var b = f.player();
            a.heal(2);
            b.getAttribute(Attributes.MAX_HEALTH).setBaseValue(10);
            f.state.tick(f.server);
            b.setGameMode(GameType.SPECTATOR);
            b.setGameMode(GameType.SURVIVAL);
            for (var player : List.of(a, b)) {
                helper.assertFalse(f.takePackets(player).stream().anyMatch(packet ->
                                packet instanceof ClientboundDamageEventPacket || packet instanceof ClientboundHurtAnimationPacket),
                        "Joins, setters, healing, health caps, and mode changes do not imitate a hit");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void absorbedHitsSendFeedbackButRejectedHitsDoNot(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(20);
            a.setAbsorptionAmount(4);
            f.takePackets(b);
            a.hurtServer(a.level(), a.damageSources().generic(), 4);
            helper.assertValueEqual(f.takePackets(b).stream().filter(packet -> packet instanceof ClientboundDamageEventPacket event
                    && event.entityId() == b.getId()).count(), 1L, "A hit on shared golden hearts also sends hurt feedback");
            helper.assertValueEqual(b.getAbsorptionAmount(), 0F, "The golden hearts are consumed for everyone");
            helper.assertFalse(a.hurtServer(a.level(), a.damageSources().generic(), 4), "Cooldown rejects the next hit");
            DamageCooldown.reset(a);
            helper.assertFalse(a.hurtServer(a.level(), a.damageSources().generic(), 0), "Zero damage is rejected");
            helper.assertValueEqual(b.getHealth(), 20F, "These hits do not lower the shared pool");
            helper.assertFalse(f.takePackets(b).stream().anyMatch(packet ->
                            packet instanceof ClientboundDamageEventPacket event && event.entityId() == b.getId()
                            || packet instanceof ClientboundHurtAnimationPacket animation && animation.id() == b.getId()),
                    "Rejected hits send no additional shared hurt feedback");
        }
        helper.succeed();
    }

    @GameTest
    public void hurtFeedbackCrossesDimensionsAndExcludesNonparticipants(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var creative = f.player();
            var spectator = f.player();
            creative.setGameMode(GameType.CREATIVE);
            spectator.setGameMode(GameType.SPECTATOR);
            b.teleportTo(f.server.getLevel(net.minecraft.world.level.Level.NETHER), 0, 90, 0, java.util.Set.of(), 0, 0, false);
            for (var player : List.of(a, b, creative, spectator)) f.takePackets(player);
            a.hurtServer(a.level(), a.damageSources().playerAttack(creative), 3);
            var packets = f.takePackets(b);
            var feedback = packets.stream().filter(packet -> packet instanceof ClientboundDamageEventPacket event
                            && event.entityId() == b.getId()).map(ClientboundDamageEventPacket.class::cast).toList();
            helper.assertValueEqual(feedback.size(), 1, "The teammate in another dimension receives hurt feedback");
            helper.assertValueEqual(feedback.getFirst().sourceType(), a.damageSources().playerAttack(creative).typeHolder(),
                    "Damage type is preserved for the vanilla hurt sound");
            helper.assertValueEqual(feedback.getFirst().sourceCauseId(), -1, "Remote attacker IDs are omitted");
            helper.assertValueEqual(feedback.getFirst().sourceDirectId(), -1, "Remote direct entity IDs are omitted");
            helper.assertTrue(feedback.getFirst().sourcePosition().isEmpty(), "Remote source coordinates are omitted");
            helper.assertTrue(packets.stream().anyMatch(packet -> packet instanceof ClientboundHurtAnimationPacket event
                    && event.id() == b.getId()), "Camera feedback also crosses dimensions");
            helper.assertValueEqual(b.getHealth(), 17F, "Cross-dimension damage still applies once");
            for (var player : List.of(creative, spectator)) {
                helper.assertValueEqual(player.getHealth(), 20F, "Excluded players keep their health");
                helper.assertValueEqual(player.hurtTime, 0, "Excluded players do not animate a shared hit");
                helper.assertFalse(f.takePackets(player).stream().anyMatch(packet ->
                                packet instanceof ClientboundDamageEventPacket event && event.entityId() == player.getId()
                                || packet instanceof ClientboundHurtAnimationPacket animation && animation.id() == player.getId()),
                        "Excluded players receive no hurt feedback for themselves");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void victimArmorProtectsTheSharedPools(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(20);
            a.setAbsorptionAmount(4);
            a.hurtServer(a.level(), a.damageSources().generic(), 6);
            helper.assertValueEqual(a.getHealth(), 18F, "Shared absorption intercepts four damage");
            helper.assertValueEqual(b.getHealth(), 18F, "Remaining health damage is shared");
            helper.assertValueEqual(b.getAbsorptionAmount(), 0F, "Absorption is consumed once for the group");
            DamageCooldown.reset(a);
            a.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
            a.doTick(); // Vanilla installs equipment attribute modifiers during the entity tick.
            helper.assertTrue(a.getArmorValue() > 0, "Equipped armor attributes are active");
            a.hurtServer(a.level(), a.damageSources().mobAttack(b), 6);
            helper.assertTrue(a.getHealth() > 12F, "Victim's armor reduces health damage");
            helper.assertValueEqual(a.getHealth(), b.getHealth(), "Armor reduction is applied once");
        }
        helper.succeed();
    }

    @GameTest
    public void goldenAppleSharesAbsorptionAndVisibleEffects(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            new ItemStack(Items.GOLDEN_APPLE).finishUsingItem(a.level(), a);
            helper.assertValueEqual(a.getAbsorptionAmount(), 4F, "A golden apple supplies two golden hearts");
            helper.assertValueEqual(b.getAbsorptionAmount(), 4F, "The same golden hearts reach the teammate");
            helper.assertValueEqual(a.getEffect(MobEffects.ABSORPTION).getDuration(),
                    b.getEffect(MobEffects.ABSORPTION).getDuration(), "The absorption lifetime is shared");
            helper.assertTrue(a.hasEffect(MobEffects.REGENERATION), "The eater receives vanilla regeneration");
            helper.assertTrue(b.hasEffect(MobEffects.REGENERATION), "Regeneration is visible on the teammate too");
            a.addEffect(new MobEffectInstance(MobEffects.POISON, 100));
            b.addEffect(new MobEffectInstance(MobEffects.SPEED, 100));
            helper.assertTrue(b.hasEffect(MobEffects.POISON) && a.hasEffect(MobEffects.SPEED),
                    "Both harmful and beneficial effects are shared");
        }
        helper.succeed();
    }

    @GameTest
    public void hitsConsumeSharedAbsorptionOnceAcrossDimensions(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 1200));
            b.teleportTo(f.server.getLevel(net.minecraft.world.level.Level.NETHER), 0, 90, 0, java.util.Set.of(), 0, 0, false);
            b.hasChangedDimension();
            b.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            a.hurtServer(a.level(), a.damageSources().generic(), 2);
            helper.assertValueEqual(a.getHealth(), 20F, "Golden hearts protect shared normal health");
            helper.assertValueEqual(a.getAbsorptionAmount(), 2F, "The first hit consumes two absorption points");
            helper.assertValueEqual(b.getAbsorptionAmount(), 2F, "The remaining absorption reaches another dimension");
            helper.assertValueEqual(DamageCooldown.get(b), 0, "Shared feedback does not suppress the other player's hit");
            helper.assertTrue(b.hurtServer(b.level(), b.damageSources().generic(), 5), "The second player receives a real hit");
            helper.assertValueEqual(a.getAbsorptionAmount(), 0F, "The second hit exhausts the shared absorption");
            helper.assertValueEqual(b.getAbsorptionAmount(), 0F, "Both players lose the exhausted golden hearts");
            helper.assertValueEqual(a.getHealth(), 17F, "Only the three remaining damage points reach shared health");
            helper.assertValueEqual(b.getHealth(), 17F, "Damage is not applied again to teammates");
        }
        helper.succeed();
    }

    @GameTest
    public void absorptionRefreshAndHiddenDowngradeStayShared(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 100));
            a.hurtServer(a.level(), a.damageSources().generic(), 2);
            b.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 2, 1));
            helper.assertValueEqual(a.getAbsorptionAmount(), 8F, "A stronger absorption grant refreshes the shared supply");
            helper.assertValueEqual(b.getAbsorptionAmount(), 8F, "Refreshing does not add a second copy of the supply");
            a.doTick();
            b.doTick();
            f.state.tick(f.server);
            a.doTick();
            b.doTick();
            for (var player : List.of(a, b)) {
                helper.assertTrue(player.hasEffect(MobEffects.ABSORPTION), "The hidden weaker absorption effect is retained");
                helper.assertValueEqual(player.getEffect(MobEffects.ABSORPTION).getAmplifier(), 0,
                        "The stronger effect downgrades for the whole group");
                helper.assertValueEqual(player.getAbsorptionAmount(), 4F, "Remaining golden hearts fit the weaker capacity");
            }
            a.removeEffect(MobEffects.ABSORPTION);
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 2, 1));
            b.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 100));
            f.state.tick(f.server);
            a.doTick();
            b.doTick();
            f.state.tick(f.server);
            a.doTick();
            b.doTick();
            helper.assertTrue(a.hasEffect(MobEffects.ABSORPTION) && b.hasEffect(MobEffects.ABSORPTION),
                    "A weaker effect added behind a stronger one is shared as a hidden fallback");
            helper.assertValueEqual(a.getEffect(MobEffects.ABSORPTION).getAmplifier(), 0,
                    "The hidden fallback also works when the weaker effect was added second");
        }
        helper.succeed();
    }

    @GameTest
    public void milkAndExpiryClearSharedEffects(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 100));
            a.addEffect(new MobEffectInstance(MobEffects.SPEED, 100));
            new ItemStack(Items.MILK_BUCKET).finishUsingItem(b.level(), b);
            for (var player : List.of(a, b)) {
                helper.assertValueEqual(player.getAbsorptionAmount(), 0F, "One player's milk clears the shared golden hearts");
                helper.assertFalse(player.hasEffect(MobEffects.ABSORPTION), "Milk removes the shared absorption effect");
            }
            helper.assertFalse(a.hasEffect(MobEffects.SPEED), "Milk clears the shared status effects too");
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 2));
            f.server.getPlayerList().remove(a);
            b.doTick();
            f.state.tick(f.server);
            b.doTick();
            helper.assertValueEqual(b.getAbsorptionAmount(), 0F, "Absorption expires after its original recipient disconnects");
            helper.assertFalse(b.hasEffect(MobEffects.ABSORPTION), "The shared duration actually expires");
            var late = f.player();
            helper.assertValueEqual(late.getAbsorptionAmount(), 0F, "A late join cannot revive expired absorption");
        }
        helper.succeed();
    }

    @GameTest
    public void joinsAndModeChangesAdoptRemainingAbsorption(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 100));
            a.hurtServer(a.level(), a.damageSources().generic(), 1);
            a.doTick();
            b.doTick();
            var duration = a.getEffect(MobEffects.ABSORPTION).getDuration();
            var late = f.player();
            helper.assertValueEqual(late.getAbsorptionAmount(), 3F, "Joining does not refill consumed golden hearts");
            helper.assertValueEqual(late.getEffect(MobEffects.ABSORPTION).getDuration(), duration,
                    "Joining preserves the remaining absorption duration");
            b.setGameMode(GameType.CREATIVE);
            b.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 200, 2));
            helper.assertValueEqual(a.getAbsorptionAmount(), 3F, "Creative absorption grants do not enter the pool");
            DamageCooldown.reset(a);
            a.hurtServer(a.level(), a.damageSources().generic(), 1);
            helper.assertValueEqual(b.getAbsorptionAmount(), 12F, "Creative players do not consume shared absorption");
            b.setGameMode(GameType.SURVIVAL);
            helper.assertValueEqual(b.getAbsorptionAmount(), 2F, "Returning to survival adopts the spent pool");
            helper.assertValueEqual(b.getEffect(MobEffects.ABSORPTION).getAmplifier(), 0,
                    "Returning also adopts the shared effect strength");
            b.setGameMode(GameType.SPECTATOR);
            a.removeEffect(MobEffects.ABSORPTION);
            helper.assertValueEqual(b.getAbsorptionAmount(), 2F, "Spectators are detached from absorption changes");
            helper.assertValueEqual(late.getAbsorptionAmount(), 0F, "Active players share effect removal");
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 100));
            DamageCooldown.reset(a);
            a.hurtServer(a.level(), a.damageSources().generic(), 1);
            f.server.getPlayerList().remove(a);
            f.server.getPlayerList().remove(late);
            var returning = f.player();
            helper.assertValueEqual(returning.getAbsorptionAmount(), 3F, "An empty server retains the spent absorption pool");
        }
        helper.succeed();
    }

    @GameTest
    public void directAbsorptionGrantsPreservePersonalBaseAttributes(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(20);
            a.setAbsorptionAmount(8);
            helper.assertValueEqual(b.getAbsorptionAmount(), 8F, "Absorption without a status effect is also shared");
            helper.assertValueEqual(b.getAttribute(Attributes.MAX_ABSORPTION).getBaseValue(), 0D,
                    "Sharing does not change the teammate's base attribute");
            helper.assertFalse(b.hasEffect(MobEffects.ABSORPTION), "A direct grant does not invent a timed status effect");
            var capacity = b.getAttribute(Attributes.MAX_ABSORPTION);
            var bonusId = Identifier.fromNamespaceAndPath(SharedVitalsMod.MOD_ID, "absorption_capacity");
            var bonus = capacity.getModifier(bonusId);
            a.setAbsorptionAmount(8);
            helper.assertTrue(bonus != null && capacity.getModifier(bonusId) == bonus,
                    "An unchanged setter leaves the teammate's capacity modifier in place");
            a.setAbsorptionAmount(0);
            helper.assertValueEqual(b.getMaxAbsorption(), 0F, "Temporary shared capacity is removed when the pool empties");
        }
        helper.succeed();
    }

    @GameTest
    public void multiplicativeAbsorptionCapacityPreservesSharedHearts(GameTestHelper helper) {
        var baseOperation = AttributeModifier.Operation.ADD_MULTIPLIED_BASE;
        var totalOperation = AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL;
        for (var operations : List.of(List.of(baseOperation), List.of(totalOperation), List.of(baseOperation, totalOperation))) {
            for (double base : List.of(0D, 4D)) {
                try (var f = new Fixture(helper)) {
                    var a = f.player();
                    var b = f.player();
                    var capacity = b.getAttribute(Attributes.MAX_ABSORPTION);
                    capacity.setBaseValue(base);
                    var offset = new AttributeModifier(Identifier.fromNamespaceAndPath("shared_vitals_tests", "offset"),
                            -2D, AttributeModifier.Operation.ADD_VALUE);
                    capacity.addTransientModifier(offset);
                    var modifiers = new ArrayList<AttributeModifier>();
                    modifiers.add(offset);
                    for (var operation : operations) {
                        var modifier = new AttributeModifier(Identifier.fromNamespaceAndPath("shared_vitals_tests", "capacity_" + operation.ordinal()),
                                -0.5D, operation);
                        capacity.addTransientModifier(modifier);
                        modifiers.add(modifier);
                    }
                    double personalCapacity = capacity.getValue();
                    a.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(20);
                    a.setAbsorptionAmount(8);
                    helper.assertValueEqual(b.getAbsorptionAmount(), 8F, "Multipliers cannot reduce the teammate's shared hearts");
                    b.hurtServer(b.level(), b.damageSources().generic(), 2);
                    helper.assertValueEqual(a.getAbsorptionAmount(), 6F, "The hit consumes exactly two shared absorption points");
                    helper.assertValueEqual(b.getAbsorptionAmount(), 6F, "The affected teammate keeps the same remaining pool");
                    helper.assertValueEqual(a.getHealth(), 20F, "The shared hearts absorb the whole hit");
                    helper.assertValueEqual(b.getHealth(), 20F, "The teammate's health remains protected");
                    a.setAbsorptionAmount(0);
                    helper.assertValueEqual(capacity.getValue(), personalCapacity, "Emptying the pool removes temporary capacity");
                    helper.assertValueEqual(capacity.getBaseValue(), base, "The personal base capacity is preserved");
                    for (var modifier : modifiers) {
                        helper.assertTrue(capacity.getModifier(modifier.id()) == modifier, "Personal modifiers are preserved");
                    }
                }
            }
        }
        helper.succeed();
    }

    @GameTest
    public void zeroAbsorptionCapacityLimitsGrantsAndLateJoins(GameTestHelper helper) {
        var modifier = new AttributeModifier(Identifier.fromNamespaceAndPath("shared_vitals_tests", "zero_capacity"),
                -1D, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        for (boolean lateJoin : List.of(false, true)) {
            try (var f = new Fixture(helper)) {
                var a = f.player();
                a.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(20);
                if (lateJoin) {
                    a.setAbsorptionAmount(8);
                    helper.assertValueEqual(a.getAbsorptionAmount(), 8F, "The pool has absorption before the capped player joins");
                }
                var b = f.player(player -> player.getAttribute(Attributes.MAX_ABSORPTION).addTransientModifier(modifier));
                if (!lateJoin) a.setAbsorptionAmount(8);
                var capacity = b.getAttribute(Attributes.MAX_ABSORPTION);
                helper.assertValueEqual(a.getAbsorptionAmount(), 0F, "The pool respects both members' effective capacity");
                helper.assertValueEqual(b.getAbsorptionAmount(), 0F, "Both players have the same absorption");
                helper.assertTrue(capacity.getModifier(modifier.id()) == modifier, "The personal multiplier is preserved");
                helper.assertValueEqual(capacity.getModifiers().size(), 1, "No unusable shared bonus is retained");
                helper.assertTrue(b.hurtServer(b.level(), b.damageSources().generic(), 2), "The capped member can be hit");
                helper.assertValueEqual(a.getHealth(), 18F, "The hit is applied once to shared health");
                helper.assertValueEqual(b.getHealth(), 18F, "The capped member keeps the same health");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void legacyWorldSeedsAbsorptionFromExistingPlayer(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 300));
            a.hurtServer(a.level(), a.damageSources().generic(), 1);
            var ops = RegistryOps.create(JsonOps.INSTANCE, f.server.registryAccess());
            var encoded = SharedVitalsState.CODEC.encodeStart(ops, f.state).getOrThrow().getAsJsonObject();
            for (var field : List.of("absorptionInitialized", "absorption", "absorptionEffect", "effects")) encoded.remove(field);
            var loaded = SharedVitalsState.CODEC.parse(ops, encoded).getOrThrow();
            f.state.leave(a);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            loaded.join(a);
            var b = f.player();
            helper.assertValueEqual(a.getAbsorptionAmount(), 3F, "Upgrading preserves an existing player's spent absorption");
            helper.assertValueEqual(b.getAbsorptionAmount(), 3F, "The upgraded pool shares that remaining absorption");
            helper.assertValueEqual(b.getEffect(MobEffects.ABSORPTION).getDuration(), 300,
                    "Upgrading also preserves the absorption lifetime");
        }
        helper.succeed();
    }

    @GameTest
    public void effectIconsAndDurationsAreSharedWithoutMultiplyingTicks(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var c = f.player();
            a.setHealth(10);
            a.getFoodData().setFoodLevel(0);
            f.takePackets(b);
            c.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 50));
            helper.assertTrue(f.takePackets(b).stream().anyMatch(packet -> packet instanceof ClientboundUpdateMobEffectPacket effect
                            && effect.getEntityId() == b.getId() && effect.getEffect().equals(MobEffects.REGENERATION)
                            && effect.effectShowsIcon() && effect.getEffectDurationTicks() == 50),
                    "The teammate receives the native visible regeneration icon and duration");
            // Tick followers first to prove their displayed effect cannot apply healing.
            c.doTick();
            b.doTick();
            helper.assertValueEqual(a.getHealth(), 10F, "Followers do not apply extra regeneration");
            a.doTick();
            for (var player : List.of(a, b, c)) {
                helper.assertValueEqual(player.getHealth(), 11F, "Three players receive one regeneration heal");
                helper.assertValueEqual(player.getEffect(MobEffects.REGENERATION).getDuration(), 49,
                        "The common duration decreases once instead of once per player");
            }
            helper.assertTrue(a.getEffect(MobEffects.REGENERATION) == b.getEffect(MobEffects.REGENERATION),
                    "Players reference one shared effect instance");
            b.removeEffect(MobEffects.REGENERATION);
            helper.assertFalse(a.hasEffect(MobEffects.REGENERATION) || c.hasEffect(MobEffects.REGENERATION),
                    "Removing an effect clears it for the group");
            helper.assertTrue(f.takePackets(a).stream().anyMatch(packet -> packet instanceof ClientboundRemoveMobEffectPacket effect
                    && effect.entityId() == a.getId() && effect.effect().equals(MobEffects.REGENERATION)),
                    "The removal also clears the native effect icon");
        }
        helper.succeed();
    }

    @GameTest
    public void poisonWitherAndHungerRunOnceForTheGroup(GameTestHelper helper) {
        for (var effect : List.of(MobEffects.POISON, MobEffects.WITHER)) {
            try (var f = new Fixture(helper)) {
                var a = f.player();
                var b = f.player();
                var c = f.player();
                a.setHealth(10);
                a.getFoodData().setFoodLevel(0);
                a.addEffect(new MobEffectInstance(effect, effect.equals(MobEffects.POISON) ? 25 : 40));
                a.doTick();
                b.doTick();
                c.doTick();
                helper.assertValueEqual(a.getHealth(), 9F, "The harmful effect applies one point to the shared pool");
                helper.assertValueEqual(c.getHealth(), 9F, "A third participant does not triple damage");
            }
        }
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var c = f.player();
            a.addEffect(new MobEffectInstance(MobEffects.HUNGER, 100));
            a.doTick();
            b.doTick();
            c.doTick();
            helper.assertValueEqual(FoodSnapshot.capture(a.getFoodData()).exhaustion(), 0.005F,
                    "Hunger adds exhaustion once regardless of participant count");
        }
        helper.succeed();
    }

    @GameTest
    public void passiveEffectsApplyNormallyToEveryPlayer(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var baseSpeed = a.getAttributeValue(Attributes.MOVEMENT_SPEED);
            a.addEffect(new MobEffectInstance(MobEffects.SPEED, 200, 1));
            var speed = a.getAttributeValue(Attributes.MOVEMENT_SPEED);
            helper.assertTrue(Math.abs(speed / baseSpeed - 1.4D) < 0.00001D, "Speed II has its vanilla forty-percent bonus");
            helper.assertValueEqual(b.getAttributeValue(Attributes.MOVEMENT_SPEED), speed, "The teammate receives that bonus too");
            b.addEffect(new MobEffectInstance(MobEffects.SPEED, 200, 1));
            helper.assertValueEqual(a.getAttributeValue(Attributes.MOVEMENT_SPEED), speed, "Sharing/refreshing does not stack modifiers");
            a.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 200));
            helper.assertFalse(b.hurtServer(b.level(), b.damageSources().inFire(), 5), "Fire resistance protects the teammate");
            helper.assertValueEqual(a.getHealth(), 20F, "The resisted hit does not damage the shared pool");
        }
        helper.succeed();
    }

    @GameTest
    public void effectJoinsAndLeaderChangesPreserveOneClock(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.setHealth(10);
            a.getFoodData().setFoodLevel(0);
            a.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 51));
            a.doTick();
            b.doTick();
            var late = f.player();
            helper.assertValueEqual(late.getEffect(MobEffects.REGENERATION).getDuration(), 50,
                    "A late join inherits the remaining duration without refreshing it");
            a.setGameMode(GameType.CREATIVE);
            var isolated = a.getEffect(MobEffects.REGENERATION);
            helper.assertTrue(isolated != b.getEffect(MobEffects.REGENERATION), "Excluded players detach from the shared clock");
            f.state.tick(f.server);
            b.doTick();
            late.doTick();
            helper.assertValueEqual(b.getHealth(), 11F, "A replacement leader applies the next heal once");
            helper.assertValueEqual(isolated.getDuration(), 50, "Group ticking does not advance an excluded player's effect");
            a.setGameMode(GameType.SURVIVAL);
            helper.assertValueEqual(a.getEffect(MobEffects.REGENERATION).getDuration(), 49, "Returning adopts the group's clock");
            f.server.getPlayerList().remove(a);
            f.server.getPlayerList().remove(b);
            f.server.getPlayerList().remove(late);
            var returning = f.player();
            helper.assertValueEqual(returning.getEffect(MobEffects.REGENERATION).getDuration(), 49,
                    "An empty server preserves the group's effect duration");
        }
        helper.succeed();
    }

    @GameTest
    public void reloadedEqualEffectsReplacePrivateInstancesOnJoin(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 50));
            var ops = RegistryOps.create(JsonOps.INSTANCE, f.server.registryAccess());
            var saved = SharedVitalsState.CODEC.encodeStart(ops, f.state).getOrThrow();
            var loaded = SharedVitalsState.CODEC.parse(ops, saved).getOrThrow();
            f.state.leave(a);
            f.state.leave(b);
            var privateA = a.getEffect(MobEffects.REGENERATION);
            var privateB = b.getEffect(MobEffects.REGENERATION);
            helper.assertTrue(privateA != privateB && privateA.equals(privateB),
                    "Reload begins with separate but equal player effects");
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            loaded.join(a);
            loaded.join(b);
            var shared = a.getEffect(MobEffects.REGENERATION);
            helper.assertTrue(shared != privateA && shared != privateB && shared == b.getEffect(MobEffects.REGENERATION),
                    "Joining replaces equal private instances with the group's actual instance");
            helper.assertTrue(loaded.isSharedEffect(a, shared) && loaded.isSharedEffect(b, shared),
                    "Both reloaded players use the shared clock");
            for (var mode : List.of(GameType.CREATIVE, GameType.SPECTATOR)) {
                b.setGameMode(mode);
                var detached = b.getEffect(MobEffects.REGENERATION);
                helper.assertTrue(detached != shared && detached.equals(shared), "Exclusion creates an independent equal instance");
                b.setGameMode(GameType.SURVIVAL);
                helper.assertTrue(b.getEffect(MobEffects.REGENERATION) == shared, "Rejoining replaces the equal detached instance");
            }
            a.setHealth(10);
            a.getFoodData().setFoodLevel(0);
            b.doTick();
            a.doTick();
            helper.assertValueEqual(a.getHealth(), 11F, "Reloaded players apply one regeneration pulse");
            helper.assertValueEqual(shared.getDuration(), 49, "Reloaded players advance the clock once");
        }
        helper.succeed();
    }

    @GameTest
    public void sharedAmplifierChangesRefreshModifiersAndPackets(GameTestHelper helper) {
        var types = List.of(MobEffects.SPEED, MobEffects.STRENGTH, MobEffects.ABSORPTION);
        var attributes = List.of(Attributes.MOVEMENT_SPEED, Attributes.ATTACK_DAMAGE, Attributes.MAX_ABSORPTION);
        for (int index = 0; index < types.size(); index++) {
            try (var f = new Fixture(helper)) {
                var a = f.player();
                var b = f.player();
                var type = types.get(index);
                var attribute = attributes.get(index);
                a.addEffect(new MobEffectInstance(type, 100));
                var weakValue = b.getAttributeValue(attribute);
                f.takePackets(b);
                a.addEffect(new MobEffectInstance(type, 2, 1));
                helper.assertTrue(a.getEffect(type) == b.getEffect(type), "An upgrade mutates the common instance");
                helper.assertTrue(b.getAttributeValue(attribute) > weakValue, "The teammate's actual attribute is upgraded");
                helper.assertValueEqual(b.getAttributeValue(attribute), a.getAttributeValue(attribute),
                        "Both players' actual attributes match after upgrading");
                type.value().createModifiers(1, (modifiedAttribute, modifier) -> {
                    helper.assertValueEqual(b.getAttribute(modifiedAttribute).getModifier(modifier.id()).amount(), modifier.amount(),
                            "The teammate's native effect modifier has the new amplifier");
                });
                helper.assertTrue(f.takePackets(b).stream().anyMatch(packet -> packet instanceof ClientboundUpdateMobEffectPacket effect
                                && effect.getEntityId() == b.getId() && effect.getEffect().equals(type) && effect.getEffectAmplifier() == 1),
                        "The teammate receives the upgraded amplifier packet");
                a.doTick();
                b.doTick();
                f.state.tick(f.server);
                a.doTick();
                b.doTick();
                helper.assertValueEqual(b.getAttributeValue(attribute), weakValue,
                        "Promotion of the hidden weaker effect restores its actual attribute value");
                type.value().createModifiers(0, (modifiedAttribute, modifier) -> {
                    helper.assertValueEqual(b.getAttribute(modifiedAttribute).getModifier(modifier.id()).amount(), modifier.amount(),
                            "The native modifier also downgrades with the hidden effect");
                });
                helper.assertTrue(f.takePackets(b).stream().anyMatch(packet -> packet instanceof ClientboundUpdateMobEffectPacket effect
                                && effect.getEntityId() == b.getId() && effect.getEffect().equals(type) && effect.getEffectAmplifier() == 0),
                        "The teammate receives the hidden-effect downgrade packet");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void milkClearsSharedHealthBoostBeforeTheNextHit(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            b.getAttribute(Attributes.MAX_HEALTH).setBaseValue(40);
            a.addEffect(new MobEffectInstance(MobEffects.HEALTH_BOOST, 200));
            a.heal(4);
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 200));
            helper.assertValueEqual(b.getHealth(), 24F, "Both players share the increased health before drinking milk");
            helper.assertValueEqual(b.getAbsorptionAmount(), 4F, "Both players have absorption before drinking milk");

            new ItemStack(Items.MILK_BUCKET).finishUsingItem(a.level(), a);
            helper.assertValueEqual(a.getHealth(), 20F, "Vanilla clamps the milk drinker's health");
            helper.assertValueEqual(b.getHealth(), 20F, "The same callback clamps the group before the next tick");
            helper.assertValueEqual(b.getAbsorptionAmount(), 0F, "Milk also clears the shared absorption");
            helper.assertTrue(b.hurtServer(b.level(), b.damageSources().generic(), 1), "The next hit lands");
            helper.assertValueEqual(a.getHealth(), 19F, "The hit reduces the already clamped pool");
            helper.assertValueEqual(b.getHealth(), 19F, "Both players have the same remaining health");
        }
        helper.succeed();
    }

    @GameTest
    public void timedAbsorptionExpiresWithCappedTickLeader(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var leader = f.player();
            var teammate = f.player();
            var modifier = new AttributeModifier(Identifier.fromNamespaceAndPath("shared_vitals_tests", "half_capacity"),
                    -0.5D, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
            leader.getAttribute(Attributes.MAX_ABSORPTION).addTransientModifier(modifier);
            teammate.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 1));
            helper.assertValueEqual(leader.getAbsorptionAmount(), 4F, "Temporary capacity supports active shared absorption");
            leader.doTick();
            for (var player : List.of(leader, teammate)) {
                helper.assertFalse(player.hasEffect(MobEffects.ABSORPTION), "The timed effect expires for everyone");
                helper.assertValueEqual(player.getAbsorptionAmount(), 0F, "Expired absorption cannot become a lasting grant");
                helper.assertValueEqual(player.getMaxAbsorption(), 0F, "Temporary capacity expires with the effect");
            }
            helper.assertValueEqual(f.player().getAbsorptionAmount(), 0F, "A late join does not recover expired absorption");
        }
        helper.succeed();
    }

    @GameTest
    public void timedAbsorptionRemovalPreservesRemainingDirectCapacity(GameTestHelper helper) {
        for (var removal : List.of("remove", "milk", "expire")) {
            for (double baseCapacity : List.of(20D, 2D)) {
                try (var f = new Fixture(helper)) {
                    var a = f.player();
                    var b = f.player();
                    a.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(baseCapacity);
                    a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 1));
                    a.setAbsorptionAmount(baseCapacity == 20D ? 8 : 6);
                    if (removal.equals("remove")) a.removeEffect(MobEffects.ABSORPTION);
                    else if (removal.equals("milk")) new ItemStack(Items.MILK_BUCKET).finishUsingItem(a.level(), a);
                    else a.doTick();
                    float remaining = baseCapacity == 20D ? 8 : 2;
                    for (var player : List.of(a, b)) {
                        helper.assertFalse(player.hasEffect(MobEffects.ABSORPTION), "The timed effect is removed via " + removal);
                        helper.assertValueEqual(player.getAbsorptionAmount(), remaining,
                                "Post-removal absorption is preserved within remaining vanilla capacity via " + removal);
                    }
                    var late = f.player();
                    helper.assertValueEqual(late.getAbsorptionAmount(), remaining, "A late join inherits the surviving direct grant");
                    b.hurtServer(b.level(), b.damageSources().generic(), 3);
                    helper.assertValueEqual(a.getAbsorptionAmount(), Math.max(0F, remaining - 3),
                            "Damage consumes the remaining shared absorption once");
                    helper.assertValueEqual(a.getHealth(), remaining >= 3 ? 20F : 19F,
                            "Only unabsorbed damage reaches the shared health pool");
                }
            }
        }
        helper.succeed();
    }

    @GameTest
    public void foodAndExhaustionCombine(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.getFoodData().setFoodLevel(10);
            a.getFoodData().setSaturation(0);
            b.getFoodData().eat(new FoodProperties(4, 2, false));
            helper.assertValueEqual(a.getFoodData().getFoodLevel(), 14, "Eating feeds the group");
            helper.assertValueEqual(a.getFoodData().getSaturationLevel(), 2F, "Saturation is shared");
            a.causeFoodExhaustion(2);
            b.causeFoodExhaustion(3);
            helper.assertValueEqual(FoodSnapshot.capture(a.getFoodData()).exhaustion(), 5F,
                    "Exhaustion from both players accumulates");
            a.getFoodData().tick(a);
            b.getFoodData().tick(b);
            helper.assertValueEqual(a.getFoodData().getSaturationLevel(), 1F, "Exhaustion is consumed once");
            helper.assertValueEqual(FoodSnapshot.capture(b.getFoodData()).exhaustion(), 1F,
                    "The group retains its remaining exhaustion");
        }
        helper.succeed();
    }

    @GameTest
    public void regenerationAndStarvationRunOnce(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.setHealth(10);
            ((FoodDataAccessor) a.getFoodData()).sharedVitals$setTimer(8);
            a.getFoodData().tick(a);
            b.getFoodData().tick(b);
            helper.assertValueEqual(FoodSnapshot.capture(a.getFoodData()).timer(), 9,
                    "Two players advance the shared food timer once");
            helper.assertValueEqual(a.getHealth(), 10F, "Player count does not speed up healing");
        }
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.getFoodData().setFoodLevel(0);
            a.getFoodData().setSaturation(0);
            ((FoodDataAccessor) a.getFoodData()).sharedVitals$setTimer(79);
            a.getFoodData().tick(a);
            b.getFoodData().tick(b);
            helper.assertValueEqual(a.getHealth(), 19F, "Starvation removes one point from the pool");
            helper.assertValueEqual(b.getHealth(), 19F, "Starvation reaches the group");
        }
        helper.succeed();
    }

    @GameTest
    public void naturalRegenerationUsesSharedHealthCap(GameTestHelper helper) {
        for (int foodLevel : List.of(18, 20)) {
            for (float health : List.of(10F, 8F)) {
                try (var f = new Fixture(helper)) {
                    var leader = f.player();
                    var teammate = f.player();
                    teammate.getAttribute(Attributes.MAX_HEALTH).setBaseValue(10);
                    leader.setHealth(health);
                    var food = leader.getFoodData();
                    food.setFoodLevel(foodLevel);
                    food.setSaturation(foodLevel == 20 ? 5F : 0F);
                    ((FoodDataAccessor) food).sharedVitals$setTimer(foodLevel == 20 ? 9 : 79);
                    food.tick(leader);
                    float exhaustion = FoodSnapshot.capture(food).exhaustion();
                    if (health == 10F) {
                        helper.assertValueEqual(exhaustion, 0F, "Full shared health costs no regeneration exhaustion");
                    } else {
                        helper.assertTrue(exhaustion > 0F && leader.getHealth() > health, "Natural regeneration works below the cap");
                    }
                    helper.assertValueEqual(teammate.getHealth(), leader.getHealth(), "Healing remains shared");
                }
            }
        }
        helper.succeed();
    }

    @GameTest
    public void naturalHealingAndPeacefulHealingRunOnce(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.setHealth(10);
            a.getFoodData().setFoodLevel(18);
            a.getFoodData().setSaturation(0);
            ((FoodDataAccessor) a.getFoodData()).sharedVitals$setTimer(79);
            a.getFoodData().tick(a);
            b.getFoodData().tick(b);
            helper.assertValueEqual(a.getHealth(), 11F, "Slow natural regeneration heals the pool once");
            helper.assertValueEqual(b.getHealth(), 11F, "Natural regeneration reaches every participant");
        }
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            f.server.setDifficulty(Difficulty.PEACEFUL, true);
            a.setHealth(10);
            // ServerLevel normally increments tickCount before doTick; this test invokes it directly.
            a.tickCount = 20;
            b.tickCount = 20;
            a.doTick();
            b.doTick();
            helper.assertValueEqual(a.getHealth(), 11F, "Peaceful healing does not multiply with player count");
            helper.assertValueEqual(b.getHealth(), 11F, "Peaceful healing is shared");
        }
        helper.succeed();
    }

    @GameTest
    public void peacefulHealingSurvivesLeaderChangeWithinOneTick(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            f.server.setDifficulty(Difficulty.PEACEFUL, true);
            a.setHealth(10);
            a.getFoodData().setFoodLevel(10);
            a.tickCount = 20;
            b.tickCount = 20;
            a.doTick();
            helper.assertValueEqual(b.getHealth(), 11F, "The first leader applies one peaceful heal");
            a.setGameMode(GameType.CREATIVE);
            b.doTick();
            helper.assertValueEqual(b.getHealth(), 11F, "Changing leaders cannot heal twice in one server tick");
            helper.assertValueEqual(b.getFoodData().getFoodLevel(), 11, "Changing leaders cannot feed the group twice");
        }
        helper.succeed();
    }

    @GameTest
    public void joiningWithPrivateHealthBoostPreservesSharedHealth(GameTestHelper helper) {
        for (boolean sharedBoost : List.of(false, true)) {
            try (var f = new Fixture(helper)) {
                var a = f.player();
                if (sharedBoost) a.addEffect(new MobEffectInstance(MobEffects.HEALTH_BOOST, 200));
                a.setHealth(7);
                var b = f.player();
                f.state.leave(b);
                b.addEffect(new MobEffectInstance(MobEffects.HEALTH_BOOST, 200, 2));
                b.setHealth(30);
                helper.assertValueEqual(a.getHealth(), 7F, "The joining player's private health is isolated");
                f.state.join(b);
                helper.assertValueEqual(a.getHealth(), 7F, "Reconciling private Health Boost cannot overwrite the pool");
                helper.assertValueEqual(b.getHealth(), 7F, "The joining player adopts the existing pool");
                helper.assertValueEqual(b.getMaxHealth(), sharedBoost ? 24F : 20F, "The shared health capacity is adopted");
                helper.assertTrue(b.getEffect(MobEffects.HEALTH_BOOST) == a.getEffect(MobEffects.HEALTH_BOOST),
                        "Private Health Boost is removed or replaced with the shared effect");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void removingHealthBoostClampsSharedHealthImmediately(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.getAttribute(Attributes.MAX_HEALTH).setBaseValue(40);
            a.addEffect(new MobEffectInstance(MobEffects.HEALTH_BOOST, 200));
            a.setHealth(24);
            helper.assertValueEqual(b.getHealth(), 24F, "Health Boost supports the larger shared pool");
            a.removeEffect(MobEffects.HEALTH_BOOST);
            helper.assertValueEqual(a.getHealth(), 20F, "A teammate's lower health cap immediately clamps the pool");
            helper.assertValueEqual(b.getHealth(), 20F, "Effect removal keeps the same health on every participant");
        }
        helper.succeed();
    }

    @GameTest
    public void lateJoinAndReconnectKeepPool(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            a.setHealth(7);
            a.getFoodData().setFoodLevel(6);
            var b = f.player();
            helper.assertValueEqual(b.getHealth(), 7F, "Late join cannot refill health");
            helper.assertValueEqual(b.getFoodData().getFoodLevel(), 6, "Late join cannot refill hunger");
            f.server.getPlayerList().remove(a);
            f.server.getPlayerList().remove(b);
            var c = f.player();
            helper.assertValueEqual(c.getHealth(), 7F, "An empty server retains the pool");
            helper.assertValueEqual(c.getFoodData().getFoodLevel(), 6, "An empty server retains hunger");
        }
        helper.succeed();
    }

    @GameTest
    public void creativeAndSpectatorAreIsolated(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            b.setGameMode(GameType.CREATIVE);
            b.getFoodData().setFoodLevel(1);
            b.setHealth(3);
            helper.assertValueEqual(a.getHealth(), 20F, "Creative health changes do not propagate");
            helper.assertValueEqual(a.getFoodData().getFoodLevel(), 20, "Creative hunger is detached immediately");
            a.setHealth(8);
            b.setGameMode(GameType.SURVIVAL);
            helper.assertValueEqual(b.getHealth(), 8F, "Returning to survival adopts the pool");
            b.setGameMode(GameType.SPECTATOR);
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            helper.assertTrue(b.isAlive(), "Spectators survive group death");
        }
        helper.succeed();
    }

    @GameTest
    public void adventurePlayersParticipate(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            b.setGameMode(GameType.ADVENTURE);
            a.setHealth(9);
            helper.assertValueEqual(b.getHealth(), 9F, "Adventure shares survival health");
            helper.assertTrue(a.getFoodData() == b.getFoodData(), "Adventure shares the hunger pool");
        }
        helper.succeed();
    }

    @GameTest
    public void totemPreventsSharedDeath(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            a.hurtServer(a.level(), a.damageSources().generic(), 100);
            helper.assertTrue(a.isAlive() && b.isAlive(), "Vanilla totem resolves before shared death");
            helper.assertValueEqual(a.getHealth(), 1F, "Totem leaves one shared health point");
            helper.assertValueEqual(b.getHealth(), 1F, "Totem recovery reaches the group");
            helper.assertTrue(a.getOffhandItem().isEmpty(), "The victim's totem is consumed");
            helper.assertValueEqual(b.getAbsorptionAmount(), a.getAbsorptionAmount(), "Totem absorption protects the group");
            helper.assertTrue(a.hasEffect(MobEffects.REGENERATION) && b.hasEffect(MobEffects.REGENERATION),
                    "The totem's status effects are visible to the whole group");
        }
        helper.succeed();
    }

    @GameTest
    public void sharedDeathAndRespawns(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            b.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            a.getFoodData().setFoodLevel(2);
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            helper.assertFalse(a.isAlive() || b.isAlive(), "One actual death kills the group");
            var c = f.player();
            helper.assertFalse(c.isAlive(), "Joining a dead pool cannot bypass death");
            helper.assertValueEqual(DEATHS.get(c.getUUID()), 1, "Login death fires once during placement");
            var nextA = f.respawn(a);
            helper.assertValueEqual(nextA.getHealth(), 20F, "First respawn opens a full health pool");
            helper.assertValueEqual(nextA.getFoodData().getFoodLevel(), 20, "First respawn resets food");
            helper.assertValueEqual(nextA.getFoodData().getSaturationLevel(), 5F, "Respawn restores vanilla saturation");
            helper.assertValueEqual(nextA.getAbsorptionAmount(), 0F, "A new life starts without golden hearts");
            helper.assertFalse(nextA.hasEffect(MobEffects.ABSORPTION), "A new life does not retain the old absorption effect");
            nextA.setHealth(12);
            nextA.getFoodData().setFoodLevel(15);
            var nextB = f.respawn(b);
            helper.assertValueEqual(nextB.getHealth(), 12F, "Later respawns do not heal the new life");
            helper.assertValueEqual(nextB.getFoodData().getFoodLevel(), 15, "Later respawns do not refill food");
        }
        helper.succeed();
    }

    @GameTest
    public void differentDimensionsShareVitals(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var other = f.server.getLevel(net.minecraft.world.level.Level.NETHER);
            b.teleportTo(other, 0, 90, 0, java.util.Set.of(), 0, 0, false);
            a.setHealth(5);
            helper.assertValueEqual(b.getHealth(), 5F, "Dimension changes retain shared health");
            helper.assertTrue(a.getFoodData() == b.getFoodData(), "Dimensions share the same food pool");
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            helper.assertFalse(b.isAlive(), "Shared death crosses dimensions");
        }
        helper.succeed();
    }

    @GameTest
    public void maximumHealthChangesCannotDesynchronize(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            b.getAttribute(Attributes.MAX_HEALTH).setBaseValue(10);
            f.state.tick(f.server);
            helper.assertValueEqual(a.getHealth(), 10F, "Pool fits the smallest maximum health");
            helper.assertValueEqual(b.getHealth(), 10F, "Lower maximum does not desynchronize health");
            a.heal(20);
            helper.assertValueEqual(a.getHealth(), 10F, "Healing cannot exceed the common maximum");
        }
        helper.succeed();
    }

    @GameTest
    public void partialRespawnLeaderChangesWithinTick(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var first = f.player();
            var second = f.player();
            for (int i = 0; i < 16; i++) f.player();
            first.hurtServer(first.level(), first.damageSources().genericKill(), Float.MAX_VALUE);
            var a = f.respawn(first);
            var b = f.respawn(second);
            a.addEffect(new MobEffectInstance(MobEffects.SPEED, 100));
            for (int i = 0; i < 100; i++) {
                helper.assertTrue(f.state.isFoodLeader(a), "First living respawn leads after dead players");
                helper.assertFalse(f.state.isFoodLeader(b), "Later respawn follows");
            }
            a.doTick();
            a.setGameMode(GameType.CREATIVE);
            helper.assertTrue(f.state.isFoodLeader(b), "New leader selected immediately");
            b.doTick();
            helper.assertValueEqual(b.getEffect(MobEffects.SPEED).getDuration(), 99, "One shared effect tick");
        }
        helper.succeed();
    }

    @GameTest
    public void idlePoolStaysCleanUntilMutableStateChanges(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            f.server.getDataStorage().saveAndJoin();
            f.state.tick(f.server);
            a.doTick();
            f.state.endTick();
            helper.assertFalse(f.state.isDirty(), "Idle pool stays clean after saving");
            a.causeFoodExhaustion(1);
            f.state.endTick();
            helper.assertTrue(f.state.isDirty(), "Exhaustion changes are saved");
            f.state.setDirty(false);
            ((FoodDataAccessor) a.getFoodData()).sharedVitals$setTimer(4);
            f.state.endTick();
            helper.assertTrue(f.state.isDirty(), "Hidden food timer changes are saved");
            a.addEffect(new MobEffectInstance(MobEffects.SPEED, 100));
            f.state.setDirty(false);
            a.doTick();
            helper.assertTrue(f.state.isDirty(), "Shared effect clock marks state dirty");
            f.state.leave(a);
            f.state.setDirty(false);
            f.state.endTick();
            helper.assertFalse(f.state.isDirty(), "Empty pool stays clean");
            f.linkedMode(true);
            f.state.prepareLinkedTransfer(f.server);
            f.state.tick(f.server);
            f.state.endTick();
            helper.assertFalse(f.state.isDirty(), "Transfer save remains clean");
        }
        helper.succeed();
    }

    @GameTest
    public void peacefulFractionalSaturationSurvivesSave(GameTestHelper helper) throws Exception {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            f.server.setDifficulty(Difficulty.PEACEFUL, true);
            a.getFoodData().setSaturation(19.4F);
            a.tickCount = 20;
            a.doTick();
            helper.assertValueEqual(a.getFoodData().getSaturationLevel(), 20.4F, "Vanilla preserves fractional saturation");
            var loaded = f.diskReload();
            f.state.leave(a);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            helper.assertValueEqual(f.player().getFoodData().getSaturationLevel(), 20.4F, "Overshoot survives disk reload");
        }
        helper.succeed();
    }

    @GameTest
    public void staleDeadPlayerCannotChangeNextLife(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.addEffect(new MobEffectInstance(MobEffects.HUNGER, 30));
            a.addEffect(new MobEffectInstance(MobEffects.SPEED, 1));
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            var next = f.respawn(a);
            next.addEffect(new MobEffectInstance(MobEffects.SPEED, 200));
            next.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 200));
            helper.assertTrue(b.getFoodData() != next.getFoodData(), "Dead teammate retains only the old food object");
            b.doTick();
            b.setAbsorptionAmount(0);
            helper.assertValueEqual(FoodSnapshot.capture(next.getFoodData()).exhaustion(), 0F, "Old Hunger stays isolated");
            helper.assertTrue(next.hasEffect(MobEffects.SPEED), "Old Speed expiry cannot cancel new Speed");
            helper.assertValueEqual(next.getAbsorptionAmount(), 4F, "Old absorption callbacks cannot empty the new pool");
            var late = f.respawn(b);
            helper.assertTrue(late.getFoodData() == next.getFoodData(), "Respawn binds the current food");
            helper.assertTrue(late.hasEffect(MobEffects.SPEED), "Respawn binds the current effects");
        }
        helper.succeed();
    }

    @GameTest
    public void lethalDamageFiresOncePerMember(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var c = f.player();
            b.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            a.hurtServer(a.level(), a.damageSources().generic(), 50);
            f.state.tick(f.server);
            for (var player : List.of(a, b, c)) {
                helper.assertFalse(player.isAlive(), "A teammate totem cannot cancel a confirmed death");
                helper.assertValueEqual(DEATHS.get(player.getUUID()), 1, "Each death fires exactly once");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void creditsReturnDeliversPendingDeathOnce(GameTestHelper helper) throws Exception {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            b.getInventory().setItem(1, new ItemStack(Items.DIAMOND));
            b.showEndCredits();
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            var next = f.respawn(a);
            next.setHealth(13);
            var loaded = f.diskReload();
            f.state.leave(next);
            f.state.leave(b);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            loaded.join(next);
            b.wonGame = false;
            var returned = f.server.getPlayerList().respawn(b, true, Entity.RemovalReason.CHANGED_DIMENSION);
            f.players.add(returned);
            helper.assertFalse(returned.isAlive(), "An End return still owes the old death");
            helper.assertTrue(returned.getInventory().getItem(1).isEmpty(), "Vanilla drops the carried inventory");
            helper.assertValueEqual(DEATHS.get(b.getUUID()), 1, "End return delivers one death");
            helper.assertValueEqual(next.getHealth(), 13F, "A delayed death cannot wipe the new life");
            var replacement = f.respawn(returned);
            helper.assertValueEqual(replacement.getHealth(), 13F, "The debt was consumed exactly once");
        }
        helper.succeed();
    }

    @GameTest
    public void creditsDisconnectPersistsDeathUntilSameProfileRejoins(GameTestHelper helper) throws Exception {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var profile = b.getGameProfile();
            b.showEndCredits();
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            f.server.getPlayerList().remove(b);
            var next = f.respawn(a);
            next.setHealth(13);
            var loaded = f.diskReload();
            f.state.leave(next);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            loaded.join(next);
            var returned = f.player(profile, p -> p.getInventory().setItem(1, new ItemStack(Items.DIAMOND)));
            helper.assertFalse(returned.isAlive(), "Reconnect cannot bypass a credits death after restart");
            helper.assertTrue(returned.getInventory().getItem(1).isEmpty(), "Inventory follows ordinary death rules");
            helper.assertValueEqual(f.deaths(returned), 1, "Exactly one death during login");
            helper.assertValueEqual(f.respawn(returned).getHealth(), 13F, "Old death cannot reset the new life");
        }
        helper.succeed();
    }

    @GameTest
    public void sameProfileReconnectAdoptsSpentPool(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            var profile = b.getGameProfile();
            f.server.getPlayerList().remove(b);
            a.setHealth(8);
            a.getFoodData().setFoodLevel(7);
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 200));
            a.hurtServer(a.level(), a.damageSources().generic(), 3);
            var replacement = f.player(profile, p -> {
                p.setHealth(20);
                p.getFoodData().setFoodLevel(19);
                // Loading saved effects precedes connection setup. addEffect would send a packet.
                p.getActiveEffectsMap().put(MobEffects.ABSORPTION, new MobEffectInstance(MobEffects.ABSORPTION, 400, 1));
                p.getAttribute(Attributes.MAX_ABSORPTION).setBaseValue(8);
                p.setAbsorptionAmount(8);
            });
            helper.assertFalse(f.state.contains(b), "Replaced entity is no longer a member");
            helper.assertTrue(f.state.contains(replacement), "The same UUID belongs to the new entity");
            b.setHealth(1);
            b.setAbsorptionAmount(0);
            b.getFoodData().setFoodLevel(1);
            for (var player : List.of(a, replacement)) {
                helper.assertValueEqual(player.getHealth(), 8F, "Stale health is ignored");
                helper.assertValueEqual(player.getFoodData().getFoodLevel(), 7, "Stale hunger is ignored");
                helper.assertValueEqual(player.getAbsorptionAmount(), 1F, "Stale absorption cannot refill the pool");
                helper.assertValueEqual(player.getEffect(MobEffects.ABSORPTION).getDuration(), 200, "Shared duration wins");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void infiniteEffectClockSurvivesHandoffAndReload(GameTestHelper helper) throws Exception {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            var b = f.player();
            a.setHealth(10);
            a.addEffect(new MobEffectInstance(MobEffects.REGENERATION, -1));
            for (int i = 0; i < 50; i++) {
                f.state.tick(f.server);
                a.tickCount = 1001 + i;
                a.getEffect(MobEffects.REGENERATION).tickServer(a.level(), a, () -> {});
            }
            helper.assertValueEqual(a.getHealth(), 11F, "First pulse arrives after fifty shared ticks");
            a.setGameMode(GameType.CREATIVE);
            f.state.tick(f.server);
            b.tickCount = 50;
            b.getEffect(MobEffects.REGENERATION).tickServer(b.level(), b, () -> {});
            helper.assertValueEqual(b.getHealth(), 11F, "A new leader cannot trigger a second pulse immediately");
            var loaded = f.diskReload();
            f.state.leave(b);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            loaded.join(b);
            for (int i = 0; i < 49; i++) {
                loaded.tick(f.server);
                b.tickCount = 51 + i;
                b.getEffect(MobEffects.REGENERATION).tickServer(b.level(), b, () -> {});
            }
            helper.assertValueEqual(b.getHealth(), 12F, "Reload retains the remaining interval");
        }
        helper.succeed();
    }

    @GameTest
    public void sharedSoundRespectsRangeAndSource(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var victim = f.player();
            var teammate = f.player();
            var near = f.player();
            var far = f.player();
            near.setGameMode(GameType.SPECTATOR);
            far.setGameMode(GameType.CREATIVE);
            far.setPos(teammate.position().add(32, 0, 0));
            for (var player : List.of(teammate, near, far)) f.takePackets(player);
            f.state.shareHurtFeedback(victim, victim.damageSources().generic());
            helper.assertValueEqual(f.takePackets(near).stream().filter(ClientboundSoundPacket.class::isInstance).count(),
                    1L, "A nearby spectator hears one teammate hurt sound");
            for (var player : List.of(teammate, far)) {
                helper.assertFalse(f.takePackets(player).stream().anyMatch(ClientboundSoundPacket.class::isInstance),
                        "No duplicate self sound or distant sound");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void worldDataSurvivesDiskReload(GameTestHelper helper) throws Exception {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            a.setHealth(7);
            a.getFoodData().setFoodLevel(9);
            a.getFoodData().setSaturation(3);
            a.causeFoodExhaustion(2);
            a.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 600, 2));
            a.addEffect(new MobEffectInstance(MobEffects.SPEED, 200, 1));
            a.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 51));
            a.hurtServer(a.level(), a.damageSources().generic(), 3);
            ((FoodDataAccessor) a.getFoodData()).sharedVitals$setTimer(42);
            var snapshot = FoodSnapshot.capture(a.getFoodData());
            f.state.captureAbsorptionEffect();
            var loaded = f.diskReload();
            f.state.leave(a);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            var b = f.player();
            helper.assertValueEqual(b.getHealth(), 7F, "Saved health survives a new storage instance");
            helper.assertValueEqual(FoodSnapshot.capture(b.getFoodData()), snapshot,
                    "Food, saturation, exhaustion and timer survive a disk reload");
            helper.assertValueEqual(b.getAbsorptionAmount(), 9F, "Spent absorption survives a disk reload without refilling");
            helper.assertValueEqual(b.getEffect(MobEffects.ABSORPTION).getDuration(), 600,
                    "The absorption lifetime survives a disk reload");
            helper.assertValueEqual(b.getEffect(MobEffects.ABSORPTION).getAmplifier(), 2,
                    "The absorption strength survives a disk reload");
            helper.assertValueEqual(b.getEffect(MobEffects.SPEED).getDuration(), 200,
                    "Other shared status effects survive a real saved-data reload");
            helper.assertValueEqual(b.getEffect(MobEffects.REGENERATION).getDuration(), 51,
                    "Reloading does not refresh the regeneration timer");
        }
        helper.succeed();
    }

    static String currentGeneration() throws ReflectiveOperationException {
        return (String) Class.forName("dev.linkedhardcore.fabric.LinkedHardcoreMod")
                .getMethod("currentDeathGeneration").invoke(null);
    }

    @GameTest
    public void linkedModeSharesVitalsButReportsOnlyOriginalDeath(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            var a = f.player();
            var b = f.player();
            a.setHealth(6);
            helper.assertValueEqual(b.getHealth(), 6F, "Linked mode still shares health during play");
            b.getFoodData().setFoodLevel(8);
            helper.assertValueEqual(a.getFoodData().getFoodLevel(), 8, "Linked mode still shares hunger");
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            helper.assertValueEqual(DEATHS.get(a.getUUID()), 1, "The real death remains visible to Linked Hardcore");
            helper.assertValueEqual(DEATHS.get(b.getUUID()), 0, "No synthetic death is sent for a teammate");
            helper.assertTrue(b.isAlive() && b.isSpectator(), "Survivors wait safely in spectator");
            helper.assertTrue(f.state.waitingForTransfer(), "The ended source run is latched");
            if (SharedVitalsSettings.linkedHardcoreInstalled()) {
                helper.assertValueEqual(f.reportedDeaths(), List.of(a.getUUID()), "Only the original death is reported");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void linkedModeDoesNotTreatTotemAsDeath(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            var a = f.player();
            var b = f.player();
            a.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            a.hurtServer(a.level(), a.damageSources().generic(), 100);
            helper.assertFalse(f.state.waitingForTransfer(), "A totem does not end the linked run");
            helper.assertFalse(b.isSpectator(), "Teammates keep playing after a totem save");
            helper.assertValueEqual(b.getHealth(), 1F, "Totem health still propagates");
            helper.assertValueEqual(DEATHS.get(a.getUUID()), 0, "No death callback occurs for a totem save");
        }
        helper.succeed();
    }

    @GameTest
    public void linkedRespawnsAndLateArrivalsStaySpectator(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            var a = f.player();
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            var replacement = f.respawn(a);
            helper.assertTrue(replacement.isAlive() && replacement.isSpectator(), "Proxy respawn does not reopen the source world");
            var late = f.player();
            helper.assertTrue(late.isAlive() && late.isSpectator(), "Late source arrivals wait without another death");
            f.takePackets(late);
            for (var mode : List.of(GameType.SURVIVAL, GameType.ADVENTURE)) {
                late.setGameMode(mode);
                helper.assertTrue(late.isSpectator(), "A survival or adventure request cannot reopen an ended source");
                helper.assertFalse(f.takePackets(late).stream().anyMatch(packet ->
                                packet instanceof ClientboundGameEventPacket event
                                        && event.getEvent() == ClientboundGameEventPacket.CHANGE_GAME_MODE
                                        && event.getParam() != GameType.SPECTATOR.getId()),
                        "The client receives no conflicting game mode");
            }
            f.state.tick(f.server);
            helper.assertTrue(f.state.waitingForTransfer(), "Tick and respawn leave the pending transfer intact");
            helper.assertValueEqual(DEATHS.get(late.getUUID()), 0, "Late arrivals do not inflate death totals");
        }
        helper.succeed();
    }

    @GameTest
    public void linkedEndedWorldPersistsButFreshWorldStartsFull(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            var a = f.player();
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            var encoded = SharedVitalsState.CODEC.encodeStart(JsonOps.INSTANCE, f.state).getOrThrow();
            var restored = SharedVitalsState.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
            f.server.getDataStorage().set(SharedVitalsState.TYPE, restored);
            var late = f.player();
            helper.assertTrue(restored.waitingForTransfer() && late.isSpectator(), "An ordinary restart preserves the ended run");
            helper.assertValueEqual(DEATHS.get(late.getUUID()), 0, "Restart recovery creates no synthetic deaths");
            f.server.getPlayerList().remove(a);
            f.server.getPlayerList().remove(late);
            // The executor deletes world saved data, while preserving backend configuration.
            f.server.getDataStorage().set(SharedVitalsState.TYPE, new SharedVitalsState());
            var fresh = f.player();
            helper.assertTrue(f.settings.linkedHardcore(), "Integration survives the fresh-world boundary");
            helper.assertFalse(SharedVitalsState.get(f.server).waitingForTransfer(), "A fresh world opens the next run");
            helper.assertValueEqual(fresh.getHealth(), 20F, "Fresh world starts at full health");
            helper.assertValueEqual(fresh.getFoodData().getFoodLevel(), 20, "Fresh world starts at full food");
        }
        helper.succeed();
    }

    @GameTest
    public void endedLinkedWorldRequiresExplicitStandaloneRecovery(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            a.getFoodData().setFoodLevel(8);
            f.linkedMode(true);
            f.state.prepareLinkedTransfer(f.server);
            f.expectCommandFailure(a, "sharedvitals recoverstandalone", true);

            var encoded = SharedVitalsState.CODEC.encodeStart(JsonOps.INSTANCE, f.state).getOrThrow();
            var restored = SharedVitalsState.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
            f.linkedMode(false);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, restored);
            var late = f.player();
            helper.assertTrue(restored.waitingForTransfer() && late.isSpectator(), "Disabling integration preserves the ended world latch");
            f.expectCommandFailure(late, "sharedvitals recoverstandalone", false);
            helper.assertValueEqual(f.command(late, "sharedvitals recoverstandalone", true), 1, "An operator can reopen a disabled backend");
            late.setGameMode(GameType.SURVIVAL);
            helper.assertTrue(restored.contains(late), "The player can rejoin in survival after recovery");
            helper.assertValueEqual(late.getHealth(), 20F, "Recovered standalone health starts full");
            helper.assertValueEqual(late.getFoodData().getFoodLevel(), 20, "Recovered standalone food starts full");
            late.setHealth(17F);
            f.expectCommandFailure(late, "sharedvitals recoverstandalone", true);
            helper.assertValueEqual(late.getHealth(), 17F, "The command cannot reset an active pool");
            var saved = SharedVitalsState.CODEC.encodeStart(JsonOps.INSTANCE, restored).getOrThrow();
            helper.assertFalse(SharedVitalsState.CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow().waitingForTransfer(),
                    "The recovered world saves without the transfer latch");
        }
        helper.succeed();
    }

    @GameTest
    public void linkedCommandRequiresOperatorAndInstalledMod(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            f.expectCommandFailure(a, "sharedvitals status", false);
            f.expectCommandFailure(a, "sharedvitals linkedhardcore true", false);
            helper.assertFalse(f.settings.linkedHardcore(), "Non-operators cannot change the setting");
            helper.assertValueEqual(f.command(a, "sharedvitals status", true), 1, "Operators can inspect status");
            if (SharedVitalsSettings.linkedHardcoreInstalled()) {
                helper.assertValueEqual(f.command(a, "sharedvitals linkedhardcore true", true), 1, "Operator enables integration explicitly");
                helper.assertTrue(f.settings.linkedHardcore(), "Command enables Linked Hardcore mode");
                a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
                f.expectCommandFailure(a, "sharedvitals linkedhardcore false", true);
                helper.assertTrue(f.settings.linkedHardcore(), "Disabling mid-transfer cannot reopen the ended world");
                helper.assertValueEqual(f.command(a, "sharedvitals linkedhardcore true", true), 1, "Repeated enable is harmless");
            } else {
                f.expectCommandFailure(a, "sharedvitals linkedhardcore true", true);
                helper.assertFalse(f.settings.linkedHardcore(), "Enabling without the companion mod fails safely");
                helper.assertValueEqual(f.command(a, "sharedvitals linkedhardcore false", true), 1, "Standalone mode remains available");
            }
        }
        helper.succeed();
    }

    @GameTest
    public void linkedConfigPersistsAndRejectsFailedWrites(GameTestHelper helper) throws Exception {
        var directory = Files.createTempDirectory("shared-vitals-config-test");
        var file = directory.resolve("shared-vitals.json");
        try {
            var config = new SharedVitalsSettings(file);
            helper.assertValueEqual(config.linkedHardcore(), SharedVitalsSettings.linkedHardcoreInstalled(),
                    "Missing configuration follows companion presence");
            helper.assertFalse(Files.exists(file), "Detecting the companion does not persist an override");
            config.setLinkedHardcore(true);
            helper.assertTrue(new SharedVitalsSettings(file).linkedHardcore(), "Configuration survives a reload");
            config.setLinkedHardcore(false);
            helper.assertFalse(new SharedVitalsSettings(file).linkedHardcore(), "Explicit opt-out survives a reload");
            Files.delete(file);
            Files.createDirectory(file);
            try {
                config.setLinkedHardcore(true);
                throw helper.assertionException("A failed write unexpectedly succeeded");
            } catch (IOException expected) {
                helper.assertFalse(config.linkedHardcore(), "A failed write does not activate an unsaved setting");
            }
        } finally {
            Files.deleteIfExists(file);
            try (var paths = Files.list(directory)) {
                helper.assertValueEqual(paths.count(), 0L, "Temporary config files are cleaned up after failure");
            }
            Files.delete(directory);
        }
        helper.succeed();
    }

    @GameTest
    public void enabledConfigCannotSilentlyFallBackWithoutCompanion(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            f.linkedMode(true);
            if (SharedVitalsSettings.linkedHardcoreInstalled()) {
                SharedVitalsSettings.start(f.server);
                helper.assertTrue(f.settings.linkedHardcore(), "Installed companion permits enabled startup");
            } else {
                try {
                    SharedVitalsSettings.start(f.server);
                    throw helper.assertionException("Missing companion silently fell back to standalone behavior");
                } catch (IllegalStateException expected) {
                    helper.assertTrue(expected.getMessage().contains("linkedhardcore"), "Startup explains the missing companion");
                }
            }
        }
        helper.succeed();
    }

    @GameTest
    public void malformedConfigIsRejected(GameTestHelper helper) throws Exception {
        var file = Files.createTempFile("shared-vitals-invalid-", ".json");
        try {
            for (var content : List.of("{", "null", "{}", "{\"linkedHardcore\":\"true\"}")) {
                Files.writeString(file, content);
                try {
                    new SharedVitalsSettings(file);
                    throw helper.assertionException("Malformed config was accepted: " + content);
                } catch (IOException expected) {
                    // Configuration mistakes must not silently change the death policy.
                }
            }
        } finally {
            Files.delete(file);
        }
        helper.succeed();
    }

    @GameTest
    public void existingWorldDataRemainsReadable(GameTestHelper helper) {
        try (var f = new Fixture(helper)) {
            var a = f.player();
            a.setHealth(13);
            a.getFoodData().setFoodLevel(4);
            var original = SharedVitalsState.CODEC.encodeStart(JsonOps.INSTANCE, f.state).getOrThrow().getAsJsonObject();
            original.remove("waitingForTransfer");
            for (var field : List.of("absorptionInitialized", "absorption", "absorptionEffect", "effects")) original.remove(field);
            var loaded = SharedVitalsState.CODEC.parse(JsonOps.INSTANCE, original).getOrThrow();
            f.state.leave(a);
            f.server.getDataStorage().set(SharedVitalsState.TYPE, loaded);
            var b = f.player();
            helper.assertFalse(loaded.waitingForTransfer(), "Old world data defaults to an active run");
            helper.assertValueEqual(b.getHealth(), 13F, "Old shared health is preserved");
            helper.assertValueEqual(b.getFoodData().getFoodLevel(), 4, "Old shared hunger is preserved");
        }
        helper.succeed();
    }

    public static final class Selector {
        static String selected;
        public static boolean isModifierActive(String id) { return id.equals(selected); }
    }

    @GameTest
    public void modifierSelectionTracksStandbyAndRejectsOldCore(GameTestHelper helper) {
        var active = LinkedHardcoreCompat.selector(Selector.class, true);
        for (String selection : List.of("none", "manhunt", "sharedvitals", "deathswap", "sharedvitals")) {
            Selector.selected = selection;
            helper.assertValueEqual(active.getAsBoolean(), selection.equals("sharedvitals"), "Selection " + selection);
        }
        helper.assertTrue(LinkedHardcoreCompat.selector(Object.class, false).getAsBoolean(), "Legacy single modifier");
        try {
            LinkedHardcoreCompat.selector(Object.class, true);
            throw helper.assertionException("Multiple modifiers require the selector API");
        } catch (IllegalStateException expected) {
            helper.assertTrue(expected.getMessage().contains("isModifierActive"), "Missing selector is explained");
        }
        helper.succeed();
    }

    static final class Fixture implements AutoCloseable {
        final CompanionJournal journal = new CompanionJournal();
        final GameTestHelper helper;
        final MinecraftServer server;
        final SharedVitalsState state;
        final Difficulty originalDifficulty;
        final SharedVitalsSettings settings;
        final boolean originalLinkedMode;
        final List<ServerPlayer> players = new ArrayList<>();
        // Vanilla respawn replaces the player entity but keeps its UUID and connection.
        final Map<UUID, EmbeddedChannel> channels = new LinkedHashMap<>();

        Fixture(GameTestHelper helper) {
            this(helper, true);
        }

        Fixture(GameTestHelper helper, boolean configure) {
            this.helper = helper;
            server = helper.getLevel().getServer();
            settings = configure ? SharedVitalsSettings.get(server) : null;
            originalLinkedMode = configure && settings.linkedHardcore();
            if (configure) linkedMode(false);
            state = new SharedVitalsState();
            server.getDataStorage().set(SharedVitalsState.TYPE, state);
            originalDifficulty = server.getWorldData().getDifficulty();
            server.setDifficulty(Difficulty.NORMAL, true);
        }

        ServerPlayer player() {
            return player(player -> {});
        }

        ServerPlayer player(Consumer<ServerPlayer> beforeJoin) {
            // Vanilla's deprecated helper hardcodes creative mode, even after setGameMode.
            // Use actual ServerPlayer instances and normal login/respawn events instead.
            return player(new GameProfile(UUID.randomUUID(), "vitals" + players.size()), beforeJoin);
        }

        ServerPlayer player(GameProfile profile, Consumer<ServerPlayer> beforeJoin) {
            var cookie = CommonListenerCookie.createInitial(profile, false);
            var player = new ServerPlayer(server, helper.getLevel(), profile, ClientInformation.createDefault());
            // Direct placement skips vanilla's spawn search. World origin is solid in 26.3's test world.
            player.setPos(helper.absoluteVec(new Vec3(1.5, 1, 1.5)));
            helper.assertFalse(player.isInWall(), "Test players start in open space");
            beforeJoin.accept(player);
            var connection = new Connection(PacketFlow.SERVERBOUND);
            var previous = channels.put(player.getUUID(), new EmbeddedChannel(connection));
            if (previous != null) previous.finishAndReleaseAll();
            DEATHS.putIfAbsent(player.getUUID(), 0);
            server.getPlayerList().placeNewPlayer(connection, player, cookie);
            players.add(player);
            player.setGameMode(GameType.SURVIVAL);
            player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            return player;
        }

        SharedVitalsState diskReload() throws IOException {
            var directory = Files.createTempDirectory("shared-vitals-save-test");
            try {
                try (var storage = new SavedDataStorage(directory, DataFixers.getDataFixer(), server.registryAccess())) {
                    storage.set(SharedVitalsState.TYPE, state);
                    storage.saveAndJoin();
                }
                SharedVitalsState loaded;
                try (var storage = new SavedDataStorage(directory, DataFixers.getDataFixer(), server.registryAccess())) {
                    loaded = storage.get(SharedVitalsState.TYPE);
                }
                helper.assertTrue(loaded != null, "World data is read back from disk");
                return loaded;
            } finally {
                try (var paths = Files.walk(directory)) {
                    for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                }
            }
        }

        ServerPlayer respawn(ServerPlayer oldPlayer) {
            var player = server.getPlayerList().respawn(oldPlayer, false, Entity.RemovalReason.KILLED);
            players.add(player);
            return player;
        }

        void linkedMode(boolean enabled) {
            try {
                settings.setLinkedHardcore(enabled);
            } catch (IOException error) {
                throw new IllegalStateException(error);
            }
        }

        int command(ServerPlayer player, String command, boolean operator) {
            // Use the server's parser and executor on every target. A permission denial
            // can reject the command during parsing, before a result callback runs.
            int[] result = {0};
            var source = player.createCommandSourceStack()
                    .withPermission(operator ? LevelBasedPermissionSet.GAMEMASTER : PermissionSet.NO_PERMISSIONS)
                    .withCallback((success, value) -> result[0] = success ? value : 0);
            server.getCommands().performPrefixedCommand(source, command);
            return result[0];
        }

        void expectCommandFailure(ServerPlayer player, String command, boolean operator) {
            helper.assertValueEqual(command(player, command, operator), 0, "Command must be rejected: " + command);
        }

        int deaths(ServerPlayer player) {
            return DEATHS.get(player.getUUID());
        }

        List<UUID> reportedDeaths() {
            var deaths = new ArrayList<UUID>();
            for (var channel : channels.values()) {
                Object packet;
                while ((packet = channel.readOutbound()) != null) {
                    if (packet instanceof ClientboundCustomPayloadPacket custom
                            && custom.payload().type().id().toString().equals("linkedhardcore:main")) {
                        try {
                            byte[] frame = (byte[]) custom.payload().getClass().getMethod("data").invoke(custom.payload());
                            // Legacy PLAYER_DIED contains a UUID. WORLD_PLAYER_DIED adds a generation ID.
                            if (frame.length == 0 || (frame[0] != 0x01 && frame[0] != 0x09)) continue;
                            var payload = new FriendlyByteBuf(Unpooled.wrappedBuffer(frame, 1, frame.length - 1));
                            try {
                                deaths.add(payload.readUUID());
                                helper.assertTrue(frame[0] == 0x09, "Legacy deaths lack world identity");
                                helper.assertValueEqual(payload.readUtf(), currentGeneration(), "Current world generation");
                                helper.assertFalse(payload.isReadable(), "Death report has no trailing data");
                            } finally {
                                payload.release();
                            }
                        } catch (ReflectiveOperationException error) {
                            throw new IllegalStateException(error);
                        }
                    }
                }
            }
            return deaths;
        }

        List<Object> takePackets(ServerPlayer player) {
            var packets = new ArrayList<>();
            var channel = channels.get(player.getUUID());
            Object packet;
            while ((packet = channel.readOutbound()) != null) packets.add(packet);
            return packets;
        }

        @Override
        public void close() {
            for (var player : players) {
                var current = server.getPlayerList().getPlayer(player.getUUID());
                if (current != null) {
                    server.getPlayerList().remove(current);
                    current.discard();
                }
                player.discard();
                DEATHS.remove(player.getUUID());
            }
            server.getDataStorage().set(SharedVitalsState.TYPE, new SharedVitalsState());
            server.setDifficulty(originalDifficulty, true);
            if (settings != null) linkedMode(originalLinkedMode);
            for (var channel : channels.values()) channel.finishAndReleaseAll();
            journal.close();
        }
    }
}

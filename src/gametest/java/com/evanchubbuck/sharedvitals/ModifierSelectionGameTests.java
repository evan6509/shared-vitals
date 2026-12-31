package com.evanchubbuck.sharedvitals;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.GameType;

/** Uses the companion's actual selection and unmodified backend settings. */
public final class ModifierSelectionGameTests {
    @GameTest
    public void respectSelectedModifier(GameTestHelper helper) throws Exception {
        var selection = System.getProperty("sharedvitals.gametest.modifier");
        var query = Class.forName("dev.linkedhardcore.fabric.LinkedHardcoreMod")
                .getMethod("isModifierActive", String.class);
        for (var id : java.util.List.of("sharedvitals", "manhunt", "deathswap")) {
            helper.assertValueEqual((boolean) query.invoke(null, id), id.equals(selection), "Core selection for " + id);
        }
        boolean active = selection.equals("sharedvitals");
        helper.assertValueEqual(LinkedHardcoreCompat.active(), active, "Shared Vitals follows the core");
        try (var f = new SharedVitalsGameTests.Fixture(helper, false)) {
            var a = f.player();
            var b = f.player();
            b.setGameMode(GameType.SPECTATOR);
            b.setGameMode(GameType.SURVIVAL);
            helper.assertValueEqual(f.state.contains(b), active, "Membership after game mode change");
            a.getFoodData().setFoodLevel(7);
            a.addEffect(new MobEffectInstance(MobEffects.SPEED, 200));
            a.setAbsorptionAmount(0);
            a.hurtServer(a.level(), a.damageSources().generic(), 4);
            helper.assertValueEqual(b.getHealth(), active ? a.getHealth() : 20F, "Damage sharing");
            helper.assertValueEqual(b.getFoodData().getFoodLevel(), active ? 7 : 20, "Hunger sharing");
            helper.assertValueEqual(b.hasEffect(MobEffects.SPEED), active, "Effect sharing");
            if (active) {
                helper.assertValueEqual(f.command(a, "sharedvitals status", true), 1, "Active operator command");
            } else {
                f.expectCommandFailure(a, "sharedvitals status", true);
            }
            f.expectCommandFailure(a, "sharedvitals linkedhardcore false", true);
            a.hurtServer(a.level(), a.damageSources().genericKill(), Float.MAX_VALUE);
            helper.assertValueEqual(f.state.waitingForTransfer(), active, "Only selected Shared Vitals handles death");
            helper.assertTrue(b.isAlive(), "No synthetic teammate death");
            if (selection.equals("none") || active) {
                helper.assertValueEqual(b.isSpectator(), active, "Survivor mode");
                var replacement = f.respawn(a);
                helper.assertValueEqual(replacement.isSpectator(), active, "Respawn mode");
            }
        }
        helper.succeed();
    }
}

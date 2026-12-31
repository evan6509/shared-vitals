package com.evanchubbuck.sharedvitals.mixin;

import com.evanchubbuck.sharedvitals.LinkedHardcoreCompat;
import com.evanchubbuck.sharedvitals.SharedVitalsState;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
    @WrapMethod(method = "hurtServer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z")
    private boolean sharedVitals$shareHurtFeedback(ServerLevel level, DamageSource source, float amount,
                                                  Operation<Boolean> original) {
        var player = (Object) this instanceof ServerPlayer candidate && candidate.connection != null ? candidate : null;
        if (player == null || !LinkedHardcoreCompat.active()) return original.call(level, source, amount);
        float previousHealth = player.getHealth();
        float previousAbsorption = player.getAbsorptionAmount();
        boolean damaged = original.call(level, source, amount);
        // Wait for vanilla's defenses and totem handling. Health setters also handle healing,
        // joins and health-cap changes, none of which should sound like a shared hit.
        if (damaged && (player.getHealth() < previousHealth || player.getAbsorptionAmount() < previousAbsorption)) {
            SharedVitalsState.get(level.getServer()).shareHurtFeedback(player, source);
        }
        return damaged;
    }

    @Inject(method = "setHealth(F)V", at = @At("RETURN"))
    private void sharedVitals$healthChanged(float health, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player && player.connection != null && LinkedHardcoreCompat.active()) {
            SharedVitalsState.get(player.level().getServer()).healthChanged(player);
        }
    }

    @Inject(method = "setAbsorptionAmount(F)V", at = @At("RETURN"))
    private void sharedVitals$absorptionChanged(float absorption, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player && player.connection != null && LinkedHardcoreCompat.active()) {
            SharedVitalsState.get(player.level().getServer()).absorptionChanged(player);
        }
    }

    @Inject(method = "onEffectAdded(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)V", at = @At("RETURN"))
    private void sharedVitals$effectAdded(MobEffectInstance effect, Entity source, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player && player.connection != null && LinkedHardcoreCompat.active()) {
            SharedVitalsState.get(player.level().getServer()).effectChanged(player, effect.getEffect());
        }
    }

    @WrapMethod(method = "onEffectUpdated(Lnet/minecraft/world/effect/MobEffectInstance;ZLnet/minecraft/world/entity/Entity;)V")
    private void sharedVitals$effectUpdated(MobEffectInstance effect, boolean refreshAttributes, Entity source,
                                           Operation<Void> original) {
        if (refreshAttributes && (Object) this instanceof ServerPlayer player && player.connection != null && LinkedHardcoreCompat.active()) {
            var state = SharedVitalsState.get(player.level().getServer());
            if (effect.getEffect().equals(MobEffects.ABSORPTION)) {
                state.changeAbsorptionEffect(player, false, () -> original.call(effect, true, source));
            } else {
                original.call(effect, true, source);
            }
            state.effectChanged(player, effect.getEffect());
        } else {
            original.call(effect, refreshAttributes, source);
        }
    }

    @WrapMethod(method = "onEffectsRemoved(Ljava/util/Collection;)V")
    private void sharedVitals$effectsRemoved(Collection<MobEffectInstance> effects, Operation<Void> original) {
        if ((Object) this instanceof ServerPlayer player && player.connection != null && LinkedHardcoreCompat.active()) {
            var state = SharedVitalsState.get(player.level().getServer());
            if (effects.stream().anyMatch(effect -> effect.getEffect().equals(MobEffects.ABSORPTION))) {
                state.changeAbsorptionEffect(player, true, () -> original.call(effects));
            } else {
                original.call(effects);
            }
            for (var effect : effects) state.effectChanged(player, effect.getEffect());
        } else {
            original.call(effects);
        }
    }
}

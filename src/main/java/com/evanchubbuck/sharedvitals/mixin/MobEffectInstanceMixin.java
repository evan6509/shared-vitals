package com.evanchubbuck.sharedvitals.mixin;

import com.evanchubbuck.sharedvitals.LinkedHardcoreCompat;
import com.evanchubbuck.sharedvitals.SharedVitalsState;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MobEffectInstance.class)
public abstract class MobEffectInstanceMixin {
    // Vanilla consults entity age only for infinite effects. Finite effects keep their duration.
    @ModifyExpressionValue(method = "tickServer", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/entity/LivingEntity;tickCount:I"))
    private int sharedVitals$useGroupAge(int age, ServerLevel level, LivingEntity entity, Runnable onUpdate) {
        if (entity instanceof ServerPlayer player && LinkedHardcoreCompat.active()) {
            var state = SharedVitalsState.get(level.getServer());
            if (state.isSharedEffect(player, (MobEffectInstance) (Object) this)) return state.effectClock();
        }
        return age;
    }

    @WrapMethod(method = "tickServer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;Ljava/lang/Runnable;)Z")
    private boolean sharedVitals$tickOnce(ServerLevel level, LivingEntity entity, Runnable onUpdate,
                                          Operation<Boolean> original) {
        if (entity instanceof ServerPlayer player && LinkedHardcoreCompat.active()) {
            var state = SharedVitalsState.get(level.getServer());
            var effect = (MobEffectInstance) (Object) this;
            if (state.isSharedEffect(player, effect) && !state.allowEffectTick(player, effect)) return true;
        }
        return original.call(level, entity, onUpdate);
    }
}

package com.evanchubbuck.sharedvitals.mixin;

import com.evanchubbuck.sharedvitals.SharedVitalsState;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.food.FoodData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FoodData.class)
public abstract class FoodDataMixin {
    @Inject(method = "tick(Lnet/minecraft/server/level/ServerPlayer;)V", at = @At("HEAD"), cancellable = true)
    private void sharedVitals$tickOnce(ServerPlayer player, CallbackInfo ci) {
        if (!SharedVitalsState.get(player.level().getServer()).allowFoodTick((FoodData) (Object) this, player)) {
            ci.cancel();
        }
    }

    // Both slow and saturated regeneration use isHurt before 26.4 and canHealNaturally since.
    @WrapOperation(method = "tick(Lnet/minecraft/server/level/ServerPlayer;)V", require = 2, at = {
            @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;isHurt()Z"),
            @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;canHealNaturally()Z")
    })
    private boolean sharedVitals$regenerateBelowSharedCap(ServerPlayer player, Operation<Boolean> original) {
        var state = SharedVitalsState.get(player.level().getServer());
        return state.needsFoodHealing((FoodData) (Object) this, original.call(player));
    }
}

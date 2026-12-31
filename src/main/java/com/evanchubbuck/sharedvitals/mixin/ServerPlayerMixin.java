package com.evanchubbuck.sharedvitals.mixin;

import com.evanchubbuck.sharedvitals.LinkedHardcoreCompat;
import com.evanchubbuck.sharedvitals.SharedVitalsState;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    @ModifyVariable(method = "setGameMode(Lnet/minecraft/world/level/GameType;)Z", at = @At("HEAD"), argsOnly = true)
    private GameType sharedVitals$keepRequiredSpectator(GameType mode) {
        var player = (ServerPlayer) (Object) this;
        if (mode.isSurvival() && player.connection != null && player.isAlive() && LinkedHardcoreCompat.active()) {
            var server = player.level().getServer();
            if (server.getPlayerList().getPlayer(player.getUUID()) == player
                    && SharedVitalsState.get(server).requiresSpectator(player)) {
                return GameType.SPECTATOR;
            }
        }
        return mode;
    }

    @Inject(method = "tickRegeneration()V", at = @At("HEAD"), cancellable = true)
    private void sharedVitals$peacefulRegenerationOnce(CallbackInfo ci) {
        var player = (ServerPlayer) (Object) this;
        if (!LinkedHardcoreCompat.active()) return;
        var state = SharedVitalsState.get(player.level().getServer());
        if (!state.allowPeacefulRegeneration(player)) ci.cancel();
    }
}

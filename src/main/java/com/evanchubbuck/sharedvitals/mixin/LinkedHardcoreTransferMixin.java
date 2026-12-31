package com.evanchubbuck.sharedvitals.mixin;

import com.evanchubbuck.sharedvitals.SharedVitalsState;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Also latch occupied sources when the death happened on a different backend or the proxy recovered. */
@Pseudo
@Mixin(targets = "dev.linkedhardcore.fabric.death.TransferCountdown", remap = false)
public abstract class LinkedHardcoreTransferMixin {
    // Both start(server) and start(server, token) reach here only for an accepted transfer.
    // Hook the two call sites, not spectateAll itself: tick also spectates unassigned players.
    @ModifyArg(method = {"waitForServer", "start"}, require = 2, remap = false,
            at = @At(value = "INVOKE", target = "Ldev/linkedhardcore/fabric/death/TransferCountdown;spectateAll(Lnet/minecraft/server/MinecraftServer;)V"))
    private MinecraftServer sharedVitals$prepareTransfer(MinecraftServer server) {
        SharedVitalsState.get(server).prepareLinkedTransfer(server);
        return server;
    }
}

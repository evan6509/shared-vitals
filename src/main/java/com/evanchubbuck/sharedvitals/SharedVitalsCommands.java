package com.evanchubbuck.sharedvitals;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import org.slf4j.LoggerFactory;

import java.io.IOException;

public final class SharedVitalsCommands {
    private SharedVitalsCommands() { }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("sharedvitals")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .executes(context -> status(context.getSource()))
                .then(Commands.literal("status").executes(context -> status(context.getSource())))
                .then(Commands.literal("recoverstandalone").executes(context -> recoverStandalone(context.getSource())))
                .then(Commands.literal("linkedhardcore")
                        .executes(context -> status(context.getSource()))
                        .then(Commands.literal("true").executes(context -> configure(context.getSource(), true)))
                        .then(Commands.literal("false").executes(context -> configure(context.getSource(), false)))));
    }

    private static int configure(CommandSourceStack source, boolean enabled) throws CommandSyntaxException {
        if (SharedVitalsSettings.proxyManaged()) {
            throw error("Linked Hardcore controls this run. Use /linkedhardcore modifier on Velocity.");
        }
        var server = source.getServer();
        var settings = SharedVitalsSettings.get(server);
        if (enabled && !SharedVitalsSettings.linkedHardcoreInstalled()) {
            throw error("Install the Linked Hardcore Fabric mod on this backend before enabling integration.");
        }
        if (settings.linkedHardcore() != enabled && SharedVitalsState.get(server).waitingForTransfer()) {
            throw error("This world's run has ended. Let Linked Hardcore finish the transfer before changing mode.");
        }
        try {
            settings.setLinkedHardcore(enabled);
        } catch (IOException failure) {
            LoggerFactory.getLogger(SharedVitalsMod.MOD_ID).error("Could not save Shared Vitals settings", failure);
            throw error("Could not save config/shared-vitals.json. The mode was not changed; check the server log.");
        }
        source.sendSuccess(() -> Component.literal("Linked Hardcore integration " + (enabled ? "enabled" : "disabled")
                + " on this backend. Saved across restarts and world resets."), true);
        return 1;
    }

    private static int status(CommandSourceStack source) {
        var server = source.getServer();
        boolean enabled = SharedVitalsSettings.linkedMode(server);
        var state = SharedVitalsState.get(server);
        String activity = "Shared health and hunger are active for survival/adventure players.";
        if (SharedVitalsSettings.proxyManaged() && !enabled) {
            activity = "Shared Vitals is inactive. Select sharedvitals on Velocity for a fresh run.";
        } else if (state.waitingForTransfer()) {
            activity = enabled ? "This run has ended; waiting for Linked Hardcore's transfer."
                    : "This run has ended. Use /sharedvitals recoverstandalone to start a standalone pool in this world.";
        }
        String description = activity;
        source.sendSuccess(() -> Component.literal("Linked Hardcore integration: "
                + enabled
                + ". Linked Hardcore installed: " + SharedVitalsSettings.linkedHardcoreInstalled()
                + ". " + description), false);
        return 1;
    }

    private static int recoverStandalone(CommandSourceStack source) throws CommandSyntaxException {
        var server = source.getServer();
        var state = SharedVitalsState.get(server);
        if (SharedVitalsSettings.proxyManaged() || SharedVitalsSettings.get(server).linkedHardcore()) {
            throw error("Standalone recovery requires Linked Hardcore integration to be disabled.");
        }
        if (!state.waitingForTransfer()) throw error("This world has no ended Linked Hardcore run to recover.");
        state.recoverStandalone();
        source.sendSuccess(() -> Component.literal("A fresh standalone pool is active. Switch returning players to survival or adventure."), true);
        return 1;
    }

    private static CommandSyntaxException error(String message) {
        return new SimpleCommandExceptionType(Component.literal(message)).create();
    }
}

package com.evanchubbuck.sharedvitals;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.WeakHashMap;

/** Backend configuration lives outside the world so Linked Hardcore's executor preserves it. */
public final class SharedVitalsSettings {
    private static final Map<MinecraftServer, SharedVitalsSettings> SERVERS = new WeakHashMap<>();
    private static final Method MODIFIER_SELECTOR = findModifierSelector();
    private final Path file;
    private boolean linkedHardcore;

    SharedVitalsSettings(Path file) throws IOException {
        this.file = file;
        if (Files.exists(file)) {
            try {
                var json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                var value = json.get("linkedHardcore");
                if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
                    throw new IllegalArgumentException("linkedHardcore must be true or false");
                }
                linkedHardcore = value.getAsBoolean();
            } catch (RuntimeException error) {
                throw new IOException("Invalid Shared Vitals configuration: " + file, error);
            }
        }
    }

    public static SharedVitalsSettings get(MinecraftServer server) {
        return SERVERS.computeIfAbsent(server, ignored -> {
            try {
                return new SharedVitalsSettings(FabricLoader.getInstance().getConfigDir().resolve("shared-vitals.json"));
            } catch (IOException error) {
                throw new IllegalStateException("Could not load Shared Vitals configuration", error);
            }
        });
    }

    public static void start(MinecraftServer server) {
        if (get(server).linkedHardcore() && !linkedHardcoreInstalled()) {
            throw new IllegalStateException("Shared Vitals Linked Hardcore mode is enabled, but the linkedhardcore mod "
                    + "is missing. Install it or set linkedHardcore to false in config/shared-vitals.json.");
        }
    }

    public static void stop(MinecraftServer server) {
        SERVERS.remove(server);
    }

    public static boolean linkedHardcoreInstalled() {
        return FabricLoader.getInstance().isModLoaded("linkedhardcore");
    }

    private static Method findModifierSelector() {
        if (!linkedHardcoreInstalled()) return null;
        try {
            return Class.forName("dev.linkedhardcore.fabric.LinkedHardcoreMod", false,
                    SharedVitalsSettings.class.getClassLoader()).getMethod("isModifierActive", String.class);
        } catch (NoSuchMethodException legacy) {
            return null; // Earlier companions use the backend's opt-in setting.
        } catch (ClassNotFoundException error) {
            throw new IllegalStateException("Cannot load the installed Linked Hardcore backend", error);
        }
    }

    static boolean proxyManaged() {
        return MODIFIER_SELECTOR != null;
    }

    // The method is stable, but the assignment may arrive after a standby server starts.
    static boolean sharingActive() {
        if (!proxyManaged()) return true;
        try {
            return (boolean) MODIFIER_SELECTOR.invoke(null, "sharedvitals");
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot read Linked Hardcore's modifier assignment", error);
        }
    }

    static boolean linkedMode(MinecraftServer server) {
        return proxyManaged() ? sharingActive() : get(server).linkedHardcore();
    }

    public boolean linkedHardcore() {
        return linkedHardcore;
    }

    void setLinkedHardcore(boolean enabled) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        var json = new JsonObject();
        json.addProperty("linkedHardcore", enabled);
        Path temporary = Files.createTempFile(file.toAbsolutePath().getParent(), "shared-vitals-", ".tmp");
        try {
            Files.writeString(temporary, new GsonBuilder().setPrettyPrinting().create().toJson(json) + "\n");
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            // Never claim the setting changed if persistence failed.
            linkedHardcore = enabled;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}

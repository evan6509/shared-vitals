package com.evanchubbuck.sharedvitals;

import net.fabricmc.loader.api.FabricLoader;

import java.util.function.BooleanSupplier;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.UUID;

/** Keep the companion optional without linking its classes in standalone installations. */
public final class LinkedHardcoreCompat {
    private static final String CORE = "dev.linkedhardcore.fabric.LinkedHardcoreMod";
    private static final FabricLoader LOADER = FabricLoader.getInstance();
    static final boolean MULTIPLE = LOADER.isModLoaded("linkedhardcore")
            && (LOADER.isModLoaded("manhunt") || LOADER.isModLoaded("deathswap"));
    private static final BooleanSupplier SELECTED = selector();

    // Cache the method, never the answer. A fresh standby can change before its first login.
    public static boolean active() {
        return SELECTED.getAsBoolean();
    }

    private static BooleanSupplier selector() {
        if (!LOADER.isModLoaded("linkedhardcore")) return () -> true;
        try {
            return selector(Class.forName(CORE), MULTIPLE);
        } catch (ClassNotFoundException error) {
            throw new IllegalStateException("Cannot load Linked Hardcore", error);
        }
    }

    static BooleanSupplier selector(Class<?> core, boolean multiple) {
        try {
            Method query = core.getMethod("isModifierActive", String.class);
            if (!Modifier.isStatic(query.getModifiers()) || query.getReturnType() != boolean.class) {
                throw new IllegalStateException("Invalid Linked Hardcore modifier API");
            }
            return () -> {
                try {
                    return (boolean) query.invoke(null, "sharedvitals");
                } catch (ReflectiveOperationException error) {
                    throw new IllegalStateException("Cannot read Linked Hardcore modifier selection", error);
                }
            };
        } catch (NoSuchMethodException missing) {
            if (multiple) throw new IllegalStateException(
                    "Update Linked Hardcore before installing multiple modifiers. Missing isModifierActive(String).", missing);
            return () -> true;
        }
    }

    private LinkedHardcoreCompat() {}

    static Method deathApi() {
        try {
            var type = Class.forName(CORE);
            var method = type.getMethod("preparePlayerDeath", UUID.class);
            if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != String.class) {
                throw new NoSuchMethodException("Expected static String preparePlayerDeath(UUID)");
            }
            return method;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Update Linked Hardcore to a version with durable death reporting.", error);
        }
    }

    static void preparePlayerDeath(UUID victim) {
        try {
            String generation = (String) deathApi().invoke(null, victim);
            if (generation == null || generation.isBlank()) {
                throw new IllegalStateException("Linked Hardcore returned no death generation.");
            }
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Linked Hardcore could not commit the death for " + victim, error);
        }
    }
}

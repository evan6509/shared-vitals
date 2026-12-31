package com.evanchubbuck.sharedvitals;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

/** Each synchronous Fixture models a fresh world, while the companion normally serves one per JVM. */
final class CompanionJournal implements AutoCloseable {
    private Object messenger;
    private Field outbox, terminal;
    private Object originalOutbox, originalTerminal;
    private Path path;

    CompanionJournal() {
        if (!SharedVitalsSettings.linkedHardcoreInstalled()) return;
        path = FabricLoader.getInstance().getConfigDir().resolve("linkedhardcore/death-outbox.json");
        try {
            var core = Class.forName("dev.linkedhardcore.fabric.LinkedHardcoreMod");
            messenger = field(core, "messenger").get(null);
            try {
                terminal = field(messenger.getClass(), "terminal");
            } catch (NoSuchFieldException legacy) {
                // The pinned older companion can report multiple victims in one generation.
                return;
            }
            outbox = field(messenger.getClass(), "outbox");
            originalOutbox = outbox.get(messenger);
            originalTerminal = terminal.get(messenger);
            var serverId = field(originalOutbox.getClass(), "serverId").get(originalOutbox);
            path = Files.createTempDirectory("shared-vitals-journal-").resolve("death-outbox.json");
            var isolated = outbox.getType().getConstructor(Path.class, String.class).newInstance(path, serverId);
            outbox.set(messenger, isolated);
            terminal.set(messenger, null);
        } catch (ReflectiveOperationException | IOException failure) {
            throw new IllegalStateException("Could not isolate Linked Hardcore test journal", failure);
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    Path path() { return path; }

    @Override public void close() {
        if (terminal == null) return;
        try {
            outbox.set(messenger, originalOutbox);
            terminal.set(messenger, originalTerminal);
            Files.deleteIfExists(path);
            Files.delete(path.getParent());
        } catch (IllegalAccessException | IOException failure) {
            throw new IllegalStateException("Could not restore Linked Hardcore test journal", failure);
        }
    }
}

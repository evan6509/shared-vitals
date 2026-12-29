package com.evanchubbuck.sharedvitals.server;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.UnsafeValues;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPluginLoader;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SpigotLoaderTest {
    @Test void loadEnableSyncAndDisable(@TempDir Path dir) throws Exception {
        var server = mock(Server.class);
        var scheduler = mock(BukkitScheduler.class);
        var unsafe = mock(UnsafeValues.class);
        when(server.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getUnsafe()).thenReturn(unsafe);
        when(unsafe.processClass(any(), anyString(), any())).thenAnswer(call -> call.getArgument(2));
        Bukkit.setServer(server);
        var timer = mock(BukkitTask.class);
        var ticks = ArgumentCaptor.forClass(Runnable.class);
        when(scheduler.runTaskTimer(any(), ticks.capture(), eq(1L), eq(1L))).thenReturn(timer);
        var a = mock(Player.class);
        var b = mock(Player.class);
        for (var player : List.of(a, b)) {
            when(player.getUniqueId()).thenReturn(java.util.UUID.randomUUID());
            when(player.isOnline()).thenReturn(true);
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(player.getMaxHealth()).thenReturn(20d);
            when(player.getHealth()).thenReturn(20d);
        }
        when(a.getHealth()).thenReturn(14d);
        doReturn(List.of(a, b)).when(server).getOnlinePlayers();
        var jar = Files.copy(Path.of(System.getProperty("pluginJar")), dir.resolve("SharedVitals.jar"));
        var loader = new JavaPluginLoader(server);
        var plugin = loader.loadPlugin(jar.toFile());
        assertNotSame(getClass().getClassLoader(), plugin.getClass().getClassLoader());
        loader.enablePlugin(plugin);
        assertTrue(plugin.isEnabled());
        assertEquals(2, ticks.getAllValues().size());
        ticks.getAllValues().forEach(Runnable::run);
        verify(b).setHealth(14);
        loader.disablePlugin(plugin);
        verify(timer, times(2)).cancel();
        assertFalse(plugin.isEnabled());
    }
}

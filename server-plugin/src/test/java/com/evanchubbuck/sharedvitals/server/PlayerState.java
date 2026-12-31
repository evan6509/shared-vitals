package com.evanchubbuck.sharedvitals.server;

import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.potion.PotionEffect;

import java.util.List;
import java.util.UUID;


import static org.mockito.Mockito.*;

/** Mutable vanilla state. Fail immediately if a scheduler accesses a player on another owner. */
final class PlayerState {
    UUID id = UUID.randomUUID();
    PotionEffect boost;
    boolean rejectEffects;
    final Player player;
    final World world = mock(World.class);
    volatile Thread owner = Thread.currentThread();
    GameMode mode = GameMode.SURVIVAL;
    double health = 20, max = 20, absorption;
    int food = 20, deaths;
    float saturation = 5, exhaustion;
    Object scheduler;
    Runnable onDeath = () -> {};

    PlayerState() {
        when(world.getDifficulty()).thenReturn(Difficulty.NORMAL);
        player = mock(Player.class, invocation -> {
            String name = invocation.getMethod().getName();
            if (name.equals("getScheduler")) return scheduler;
            if (Thread.currentThread() != owner) throw new AssertionError("Off-region " + name);
            switch (name) {
                case "isOnline", "isValid": return true;
                case "isDead": return health == 0;
                case "getWorld": return world;
                case "getGameMode": return mode;
                case "getUniqueId": return id;
                case "getActivePotionEffects": return List.of();
                case "addPotionEffect":
                    if (rejectEffects) return false;
                    boost = invocation.getArgument(0);
                    return true;
                case "removePotionEffect": boost = null; break;
                case "getMaxHealth": return maximum();
                case "getHealth": return health;
                case "getAbsorptionAmount": return absorption;
                case "getFoodLevel": return food;
                case "getSaturation": return saturation;
                case "getExhaustion": return exhaustion;
                case "setAbsorptionAmount": absorption = invocation.getArgument(0); break;
                case "setFoodLevel": food = invocation.getArgument(0); break;
                case "setSaturation": saturation = invocation.getArgument(0); break;
                case "setExhaustion": exhaustion = invocation.getArgument(0); break;
                case "setHealth":
                    double next = invocation.getArgument(0);
                    if (next < 0 || next > maximum()) throw new AssertionError("Invalid health " + next);
                    health = (float) next;
                    if (health == 0) {
                        deaths++;
                        onDeath.run();
                    }
                    break;
                case "damage": throw new AssertionError("Recursive damage");
                default: return RETURNS_DEFAULTS.answer(invocation);
            }
            return null;
        });
    }

    private double maximum() {
        return max + (boost == null ? 0 : 4);
    }

    void die(Sharing sharing) {
        health = 0;
        var event = mock(PlayerDeathEvent.class);
        when(event.getEntity()).thenReturn(player);
        sharing.death(event);
    }

    void respawn(Sharing sharing) {
        var event = new PlayerRespawnEvent(player, new org.bukkit.Location(world, 0, 80, 0), false) {
            @Override public RespawnReason getRespawnReason() { return RespawnReason.DEATH; }
        };
        sharing.respawn(event);
        health = max;
    }
}

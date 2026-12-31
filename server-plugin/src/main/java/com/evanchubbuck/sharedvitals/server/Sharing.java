package com.evanchubbuck.sharedvitals.server;

import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

final class Sharing implements Listener {
    private final Platform platform;
    private final Pool pool = new Pool();
    // A retired entity and its replacement may have the same UUID. Identity also
    // avoids invoking Player methods from a scheduler retirement callback.
    private final Map<Player, Session> sessions = Collections.synchronizedMap(new IdentityHashMap<>());

    Sharing(Platform platform) {
        this.platform = platform;
    }

    private static boolean eligible(Player player) {
        var mode = player.getGameMode();
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    private final class Session {
        final Player player;
        volatile Pool.Member member;
        volatile Runnable cancel = () -> {};
        volatile boolean respawn;
        WeakReference<PlayerDeathEvent> lastDeath = new WeakReference<>(null);
        Vitals last;
        boolean fed, applying;

        Session(Player player) {
            this.player = player;
        }

        // watch() and retirement can run outside the owning region. Read the UUID only on it.
        Pool.Member member() {
            if (member == null) member = new Pool.Member(player.getUniqueId());
            return member;
        }

        void retire() {
            if (sessions.remove(player, this) && member != null) pool.leave(member);
        }

        void tick() {
            if (sessions.get(player) != this || !platform.owns(player) || !player.isOnline()) return;
            if (!eligible(player)) {
                if (member != null) pool.leave(member);
                last = null;
                respawn = fed = false;
                return;
            }
            if (player.isDead() || player.getHealth() <= 0 || applying) return;
            applying = true;
            try {
                var observed = platform.read(player);
                Vitals target;
                boolean entering = last == null || respawn;
                if (entering) {
                    var admission = pool.admission(member(), respawn);
                    if (admission.effects() != null) {
                        Vitals.applyEffects(player, observed, admission.effects());
                        if (sessions.get(player) != this || !platform.owns(player) || !player.isOnline()
                                || !eligible(player) || player.isDead() || player.getHealth() <= 0) return;
                        observed = platform.read(player);
                    }
                    double maximum = player.getMaxHealth();
                    synchronized (pool) {
                        // If another region advanced the life or changed effects, retry next tick.
                        if (!pool.current(admission)) return;
                        target = pool.update(member, null, observed, maximum, respawn, false);
                    }
                    fed = respawn = false;
                } else {
                    target = reconcile(observed);
                }
                if (target == null) {
                    last = null;
                    player.setHealth(0);
                } else {
                    if (!entering) Vitals.applyEffects(player, observed, target.effects());
                    target.applyAmounts(player, observed);
                    pool.confirmMaximum(member, target, player.getMaxHealth());
                    // Read back floats, absorption capacity and any plugin vetoes.
                    last = platform.read(player);
                }
            } finally {
                applying = false;
            }
        }

        Vitals reconcile(Vitals observed) {
            boolean peaceful = !fed && last != null
                    && (observed.food() > last.food() || observed.saturation() > last.saturation())
                    && player.getWorld().getDifficulty() == Difficulty.PEACEFUL;
            var target = pool.update(member(), last, observed, player.getMaxHealth(), respawn, peaceful);
            fed = respawn = false;
            return target;
        }
    }

    void watch(Player player) {
        var session = new Session(player);
        if (sessions.putIfAbsent(player, session) != null) return;
        session.cancel = platform.watch(player, session::tick, session::retire);
        if (sessions.get(player) != session) session.cancel.run();
    }

    void close() {
        ArrayList<Session> active;
        synchronized (sessions) {
            active = new ArrayList<>(sessions.values());
        }
        for (var session : active) {
            session.retire();
            session.cancel.run();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        watch(player);
        var session = sessions.get(player);
        if (session != null) session.tick();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        var session = sessions.get(player);
        if (session == null) return;
        try {
            if (platform.owns(player) && session.last != null && !session.applying && !session.respawn
                    && eligible(player) && !player.isDead() && player.getHealth() > 0) {
                session.reconcile(platform.read(player));
            }
        } finally {
            session.retire();
            session.cancel.run();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void death(PlayerDeathEvent event) {
        var player = event.getEntity();
        var session = sessions.get(player);
        if (session != null && platform.owns(player) && eligible(player)) {
            // Folia can respawn and die again before the next sample without a respawn event.
            // Only duplicate delivery of this same event should be ignored.
            if (session.lastDeath.get() == event) return;
            session.lastDeath = new WeakReference<>(event);
            pool.death(session.member());
            // Folia can restore the same entity without a Bukkit respawn event.
            // The next living tick completes this transition on its new owner.
            session.respawn = true;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void respawn(PlayerRespawnEvent event) {
        var session = sessions.get(event.getPlayer());
        if (session != null && event.getRespawnReason() == PlayerRespawnEvent.RespawnReason.DEATH) {
            session.respawn = true;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void food(FoodLevelChangeEvent event) {
        var session = sessions.get(event.getEntity());
        if (session != null && platform.owns(session.player) && event.getFoodLevel() >= session.player.getFoodLevel()) {
            session.fed = true;
        }
    }

    private boolean suppress(Entity entity, boolean foodHealing) {
        var session = sessions.get(entity);
        return session != null && platform.owns(session.player) && eligible(session.player)
                && (foodHealing ? pool.suppressFoodHealing(session.member) : pool.follower(session.member));
    }

    // Vanilla keeps armor, damage cooldowns, totems, instant potions and food
    // handling. Suppress just the recurring costs/benefits of replicated state.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void damage(EntityDamageEvent event) {
        switch (event.getCause()) {
            case STARVATION, POISON, WITHER -> {
                if (suppress(event.getEntity(), false)) event.setCancelled(true);
            }
            default -> {}
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void heal(EntityRegainHealthEvent event) {
        switch (event.getRegainReason()) {
            case SATIATED -> {
                if (suppress(event.getEntity(), true)) event.setCancelled(true);
            }
            case REGEN, MAGIC_REGEN -> {
                if (suppress(event.getEntity(), false)) event.setCancelled(true);
            }
            default -> {}
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void exhaustion(EntityExhaustionEvent event) {
        switch (event.getExhaustionReason()) {
            case REGEN -> {
                if (suppress(event.getEntity(), true)) event.setCancelled(true);
            }
            case HUNGER_EFFECT -> {
                if (suppress(event.getEntity(), false)) event.setCancelled(true);
            }
            default -> {}
        }
    }
}

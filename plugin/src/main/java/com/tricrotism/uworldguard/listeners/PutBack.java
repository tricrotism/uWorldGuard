package com.tricrotism.uworldguard.listeners;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Takes a refused rider off what they ride and back to where they may be. The server announces both steps
 * as teleports. They undo a crossing that never counted, so nothing may judge or announce them. Any other
 * teleport of the player is judged as always, however long the way back takes.
 */
@NullMarked
final class PutBack {

    private static final Map<UUID, PutBack> RUNNING = new ConcurrentHashMap<>();

    private final Location target;
    /**
     * The thread that is letting the rider down right now.
     */
    private volatile @Nullable Thread lettingDown;

    private PutBack(final Location target) {
        this.target = target;
    }

    /**
     * Call on the rider's own thread.
     */
    static void to(final Plugin plugin, final Player rider, final Location target) {
        final UUID uuid = rider.getUniqueId();
        final PutBack back = new PutBack(target.clone());
        RUNNING.put(uuid, back);
        try {
            back.lettingDown = Thread.currentThread();
            try {
                rider.leaveVehicle();
            } finally {
                back.lettingDown = null;
            }
            rider.teleportAsync(target).whenComplete((_, _) -> forgetNextTick(plugin, rider, back));
        } catch (final RuntimeException e) {
            RUNNING.remove(uuid, back);
            throw e;
        }
    }

    /**
     * Canvas announces a finished teleport after it has completed the future, so the entry outlives it by
     * a tick.
     */
    private static void forgetNextTick(final Plugin plugin, final Player rider, final PutBack back) {
        final Runnable forget = () -> RUNNING.remove(rider.getUniqueId(), back);
        if (!plugin.isEnabled() || rider.getScheduler().run(plugin, _ -> forget.run(), forget) == null) {
            forget.run();
        }
    }

    /**
     * Whether this teleport is one of the two steps that bring the player back.
     */
    static boolean covers(final PlayerTeleportEvent event) {
        if (RUNNING.isEmpty()) {
            return false;
        }
        final PutBack back = RUNNING.get(event.getPlayer().getUniqueId());
        return back != null && (back.leadsTo(event.getTo())
            || event.getCause() == TeleportCause.DISMOUNT && back.lettingDown == Thread.currentThread());
    }

    private boolean leadsTo(final Location to) {
        return to.getWorld() == target.getWorld()
            && to.getX() == target.getX() && to.getY() == target.getY() && to.getZ() == target.getZ();
    }

    /**
     * Call when the player leaves, in case the server dropped the teleport with them.
     */
    static void clear(final UUID uuid) {
        RUNNING.remove(uuid);
    }
}

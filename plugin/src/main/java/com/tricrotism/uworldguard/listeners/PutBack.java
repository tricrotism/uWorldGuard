package com.tricrotism.uworldguard.listeners;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jspecify.annotations.NullMarked;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Takes a refused rider off what they ride and back to where they may be. The server announces both steps
 * as teleports. They undo a crossing that never counted, so nothing may judge or announce them.
 */
@NullMarked
final class PutBack {

    private static final Set<UUID> RUNNING = ConcurrentHashMap.newKeySet();

    private PutBack() {
    }

    /**
     * Call on the rider's own thread.
     */
    static void to(final Player rider, final Location target) {
        final UUID uuid = rider.getUniqueId();
        RUNNING.add(uuid);
        try {
            rider.leaveVehicle();
            rider.teleportAsync(target).whenComplete((_, _) -> RUNNING.remove(uuid));
        } catch (final RuntimeException e) {
            RUNNING.remove(uuid);
            throw e;
        }
    }

    static boolean running(final Player player) {
        return !RUNNING.isEmpty() && RUNNING.contains(player.getUniqueId());
    }

    /**
     * Call when the player leaves, in case the server dropped the teleport with them.
     */
    static void clear(final UUID uuid) {
        RUNNING.remove(uuid);
    }
}

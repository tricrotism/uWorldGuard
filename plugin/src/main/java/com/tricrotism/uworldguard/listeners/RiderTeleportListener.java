package com.tricrotism.uworldguard.listeners;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.jspecify.annotations.NullMarked;

/**
 * Asks for the riders when a vehicle is teleported, through an End gateway for one. Paper also fires a
 * teleport event for each rider, but refusing that one does not keep them: the vehicle goes, and they
 * are still sitting on it. So one refused rider keeps the whole vehicle where it is.
 */
@NullMarked
public final class RiderTeleportListener implements Listener {

    private final PlayerStateListener state;
    private final MovementListener movement;

    public RiderTeleportListener(final PlayerStateListener state, final MovementListener movement) {
        this.state = state;
        this.movement = movement;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleTeleport(final EntityTeleportEvent event) {
        final Entity vehicle = event.getEntity();
        final Location to = event.getTo();
        if (to != null && !vehicle.isEmpty() && anyRiderRefused(vehicle, event.getFrom(), to)) {
            event.setCancelled(true);
        }
    }

    private boolean anyRiderRefused(final Entity vehicle, final Location from, final Location to) {
        for (final Entity passenger : vehicle.getPassengers()) {
            if (passenger instanceof Player player) {
                final PlayerTeleportEvent mirror = new PlayerTeleportEvent(player, from.clone(), to.clone(),
                    PlayerTeleportEvent.TeleportCause.UNKNOWN);
                state.onTeleport(mirror);
                if (!mirror.isCancelled()) {
                    movement.onTeleport(mirror);
                }
                if (mirror.isCancelled()) {
                    return true;
                }
            }
            if (!passenger.isEmpty() && anyRiderRefused(passenger, from, to)) {
                return true;
            }
        }
        return false;
    }
}

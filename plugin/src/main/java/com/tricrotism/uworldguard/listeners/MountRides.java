package com.tricrotism.uworldguard.listeners;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Follows each living animal that carries a player, with one task a tick on the animal's own scheduler,
 * and reports when it has moved to another block. The cost follows the ridden animals.
 *
 * <p>{@code EntityMoveEvent} cannot do this. While anybody listens to it the server builds one for every
 * moving mob in every world, and it never comes for an animal that a player steers: such an animal moves
 * while the packet is handled, before the server notes its old position for the tick.
 *
 * <p>A ride ends by itself on the first tick without a player aboard, so a dismount the server does not
 * announce leaves nothing behind. The task goes with the animal through a teleport or a portal.
 */
@NullMarked
final class MountRides {

    /**
     * The server stays silent about a steered move shorter than a sixteenth of a block, so an animal this
     * close to its driver's last move event is still where the driver took it.
     */
    private static final double SILENT_SQUARED = 1.0 / 256;
    /**
     * No animal goes ten blocks in a tick by itself, so that is a teleport, which has its own rules.
     */
    private static final double JUMP_SQUARED = 100;

    /**
     * What to do about an animal in another block. {@code driver} is the rider whose own move event has
     * already covered this step, or null when nobody steered it.
     */
    interface Step {
        void moved(LivingEntity mount, Location from, Location to, @Nullable UUID driver);
    }

    /**
     * Only the thread that owns the animal reads or writes these fields.
     */
    private static final class Ride {
        private final LivingEntity mount;
        private @Nullable Location last;
        private @Nullable UUID driver;
        private double drivenX;
        private double drivenY;
        private double drivenZ;

        private Ride(final LivingEntity mount) {
            this.mount = mount;
            this.last = mount.getLocation();
        }

        private boolean drivenTo(final Location now) {
            final double x = now.getX() - drivenX;
            final double y = now.getY() - drivenY;
            final double z = now.getZ() - drivenZ;
            return driver != null && x * x + y * y + z * z <= SILENT_SQUARED;
        }
    }

    private record Followed(Ride ride, ScheduledTask task) {}

    private final Plugin plugin;
    private final Step step;
    private final Map<UUID, Followed> rides = new ConcurrentHashMap<>();

    MountRides(final Plugin plugin, final Step step) {
        this.plugin = plugin;
        this.step = step;
    }

    /**
     * Call on the animal's thread when a player mounts it. Does nothing for an animal already followed.
     */
    void follow(final LivingEntity mount) {
        final UUID id = mount.getUniqueId();
        final Followed current = rides.get(id);
        if (current != null && current.ride().mount == mount || !plugin.isEnabled()) {
            return;
        }
        final Ride ride = new Ride(mount);
        final ScheduledTask task = mount.getScheduler().runAtFixedRate(plugin, running -> {
            if (carriesPlayer(mount)) {
                check(ride);
            } else {
                running.cancel();
                forget(id, ride);
            }
        }, () -> forget(id, ride), 1L, 1L);
        if (task != null) {
            rides.put(id, new Followed(ride, task));
        }
    }

    /**
     * Call for every move event of a player, also inside one block. Only the player who steers an animal
     * gets one while riding.
     */
    void steered(final Player player, final Location to) {
        if (rides.isEmpty()) {
            return;
        }
        final Entity mount = player.getVehicle();
        final Followed followed = mount == null ? null : rides.get(mount.getUniqueId());
        if (followed != null) {
            final Ride ride = followed.ride();
            ride.driver = player.getUniqueId();
            ride.drivenX = to.getX();
            ride.drivenY = to.getY();
            ride.drivenZ = to.getZ();
        }
    }

    /**
     * Call when an animal is being teleported, so the way there is not taken for a ride.
     */
    void teleported(final Entity mount) {
        final Followed followed = rides.get(mount.getUniqueId());
        if (followed != null) {
            followed.ride().last = null;
        }
    }

    void stop() {
        for (final Followed followed : rides.values()) {
            followed.task().cancel();
        }
        rides.clear();
    }

    private void forget(final UUID id, final Ride ride) {
        rides.computeIfPresent(id, (_, followed) -> followed.ride() == ride ? null : followed);
    }

    private static boolean carriesPlayer(final LivingEntity mount) {
        if (mount.isEmpty()) {
            return false;
        }
        for (final Entity passenger : mount.getPassengers()) {
            if (passenger instanceof Player) {
                return true;
            }
        }
        return false;
    }

    private void check(final Ride ride) {
        final LivingEntity mount = ride.mount;
        final Location last = ride.last;
        if (last != null && last.getBlockX() == Location.locToBlock(mount.getX())
            && last.getBlockY() == Location.locToBlock(mount.getY())
            && last.getBlockZ() == Location.locToBlock(mount.getZ())
            && last.getWorld() == mount.getWorld()) {
            return;
        }
        final Location now = mount.getLocation();
        ride.last = now;
        if (last == null || last.getWorld() != now.getWorld()) {
            return;
        }
        final boolean driven = ride.drivenTo(now);
        if (driven || last.distanceSquared(now) <= JUMP_SQUARED) {
            step.moved(mount, last, now.clone(), driven ? ride.driver : null);
        }
    }
}

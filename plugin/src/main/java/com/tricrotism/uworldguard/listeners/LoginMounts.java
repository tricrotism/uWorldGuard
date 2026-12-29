package com.tricrotism.uworldguard.listeners;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the animal, boat or minecart of a player who logged out riding. The server stores it with the
 * player, and in the same tick as the join event it spawns it and puts them back on. When either is
 * refused the server deletes it, with its saddle and everything in its chest.
 *
 * <p>So neither is refused in that tick. A rider who may not ride there is let down on the next one.
 */
@NullMarked
public final class LoginMounts {

    private static final double NEARBY_SQUARED = 25;

    private static final Map<UUID, Login> JOINING = new ConcurrentHashMap<>();

    private LoginMounts() {
    }

    /**
     * What the player has to be let down from, which only their own thread uses.
     */
    private static final class Login {
        private final Player player;
        private @Nullable Entity mount;

        private Login(final Player player) {
            this.player = player;
        }
    }

    /**
     * Call from the join event. Ends by itself on the player's next tick.
     */
    public static void joined(final Plugin plugin, final Player player) {
        final UUID uuid = player.getUniqueId();
        final Login login = new Login(player);
        JOINING.put(uuid, login);
        if (player.getScheduler().run(plugin, _ -> {
            JOINING.remove(uuid, login);
            if (login.mount != null && login.mount.equals(player.getVehicle())) {
                player.leaveVehicle();
            }
        }, () -> JOINING.remove(uuid, login)) == null) {
            JOINING.remove(uuid, login);
        }
    }

    /**
     * Whether a mount spawning in {@code world} now may be one that comes back with its rider.
     */
    public static boolean anyoneJoining(final World world) {
        for (final Login login : JOINING.values()) {
            if (login.player.getWorld().equals(world)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Call instead of refusing the mount. True when the server is putting the player back on it as they
     * log in, in which case the mount must go through and the player is let down on the next tick. A mount
     * far from where they log in is brought to them first.
     */
    public static boolean letDownLater(final Player player, final Entity mount) {
        final Login login = JOINING.get(player.getUniqueId());
        if (login == null) {
            return false;
        }
        bring(mount, player.getLocation());
        login.mount = mount;
        return true;
    }

    /**
     * A player can log in away from the stored mount, in another world for one. Folia and Canvas have put
     * a mount more than five blocks away where the player is by now, so this does nothing there, where
     * {@code teleport} does not work. Paper would take the player to the mount instead, into a region
     * that refuses them.
     *
     * <p>It cannot wait for the next tick. The mount can stand in a chunk that is not loaded, and then the
     * server may have dropped both by that time. Paper does not teleport a mount in such a chunk either, so
     * that one chunk is loaded on the spot.
     */
    private static void bring(final Entity mount, final Location spot) {
        Entity lowest = mount;
        while (lowest.getVehicle() != null) {
            lowest = lowest.getVehicle();
        }
        final Location stored = lowest.getLocation();
        if (stored.distanceSquared(spot) > NEARBY_SQUARED) {
            stored.getWorld().getChunkAt(stored);
            lowest.teleport(spot);
        }
    }
}

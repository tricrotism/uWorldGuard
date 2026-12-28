package com.tricrotism.uworldguard.integration;

import io.papermc.paper.entity.TeleportFlag;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.jspecify.annotations.NullMarked;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Brings back whoever went through a nether portal to a place where no portal may be built. Paper calls
 * such a trip off. Canvas builds the other portal while the traveller is already on the way and drops them
 * on bare ground when that is refused, with no way back.
 */
@NullMarked
public final class StrandedTrips {

    /**
     * Where the portal on the other side is refused, and what to tell a player who was brought back.
     */
    public interface Rule {

        /**
         * Asked for everything that enters a portal, so it has to be cheap.
         */
        boolean mayRefuse(World to);

        boolean refusesAt(Location arrival);

        void tell(Player player, World refused);
    }

    private record Origin(Location at, long since) {}

    private static final int WORTH_SWEEPING = 64;
    private static final long LONGEST_TRIP_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final Rule rule;
    private final Map<UUID, Origin> origins = new ConcurrentHashMap<>();

    private StrandedTrips(final Rule rule) {
        this.rule = rule;
    }

    /**
     * Does nothing on a server that is not Canvas. Needs no other part of the plugin.
     */
    public static void register(final Plugin plugin, final Rule rule) {
        register(plugin, rule, "io.canvasmc.canvas.event.EntityPortalAsyncEvent",
            "io.canvasmc.canvas.event.EntityPostPortalAsyncEvent");
    }

    static void register(final Plugin plugin, final Rule rule, final String leavingName, final String arrivedName) {
        final Class<? extends Event> leaving;
        final Class<? extends Event> arrived;
        final Method target;
        try {
            leaving = Class.forName(leavingName).asSubclass(Event.class);
            arrived = Class.forName(arrivedName).asSubclass(Event.class);
            target = leaving.getMethod("getTo");
        } catch (final ReflectiveOperationException _) {
            return;
        }
        final StrandedTrips trips = new StrandedTrips(rule);
        final Listener owner = new Listener() {};
        final PluginManager events = plugin.getServer().getPluginManager();
        events.registerEvent(leaving, owner, EventPriority.MONITOR, (_, event) -> {
            try {
                trips.leaves(((EntityEvent) event).getEntity(), (World) target.invoke(event));
            } catch (final IllegalAccessException | InvocationTargetException e) {
                throw new IllegalStateException("could not read " + leavingName, e);
            }
        }, plugin, true);
        events.registerEvent(arrived, owner, EventPriority.MONITOR,
            (_, event) -> trips.sendBack(((EntityEvent) event).getEntity()), plugin);
    }

    private void leaves(final Entity traveller, final World to) {
        if (to.getEnvironment() != World.Environment.NETHER
            && traveller.getWorld().getEnvironment() != World.Environment.NETHER || !rule.mayRefuse(to)) {
            return;
        }
        final long now = System.nanoTime();
        if (origins.size() >= WORTH_SWEEPING) {
            origins.values().removeIf(origin -> now - origin.since() > LONGEST_TRIP_NANOS);
        }
        origins.put(traveller.getUniqueId(), new Origin(traveller.getLocation(), now));
    }

    private void sendBack(final Entity traveller) {
        final Origin origin = origins.remove(traveller.getUniqueId());
        if (origin == null) {
            return;
        }
        final Location arrival = traveller.getLocation();
        if (!rule.refusesAt(arrival) || isAtAPortal(arrival)) {
            return;
        }
        tell(traveller, arrival.getWorld());
        traveller.teleportAsync(origin.at(), TeleportCause.PLUGIN, TeleportFlag.EntityState.RETAIN_PASSENGERS);
    }

    private void tell(final Entity traveller, final World refused) {
        if (traveller instanceof final Player player) {
            rule.tell(player, refused);
        }
        for (final Entity passenger : traveller.getPassengers()) {
            tell(passenger, refused);
        }
    }

    private static boolean isAtAPortal(final Location at) {
        final World world = at.getWorld();
        for (int x = -1; x <= 1; x++) {
            for (int y = -1; y <= 1; y++) {
                for (int z = -1; z <= 1; z++) {
                    if (world.getType(at.getBlockX() + x, at.getBlockY() + y, at.getBlockZ() + z) == Material.NETHER_PORTAL) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}

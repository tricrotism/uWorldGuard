package com.tricrotism.uworldguard.integration;

import com.tricrotism.uworldguard.listeners.DeathListener;
import com.tricrotism.uworldguard.listeners.MovementListener;
import io.papermc.paper.event.player.AbstractRespawnEvent;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.jspecify.annotations.NullMarked;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Canvas never fires {@link PlayerRespawnEvent}, neither after a death nor for the exit portal of the End.
 * It fires {@code PlayerRespawnAsyncEvent} on the thread of the place it picked, while the player is in no
 * world and the place can still be changed, and {@code PlayerPostRespawnAsyncEvent} on the player's own
 * thread once they stand there. The first one only settles where they go. Whatever touches the player
 * waits for the second.
 *
 * <p>Plain Folia fires no event at all for a respawn, so there is nothing to bridge there.
 */
@NullMarked
public final class CanvasRespawns {

    private static final String EVENTS = "io.canvasmc.canvas.event.";

    private CanvasRespawns() {}

    /**
     * Registers the bridge when the server is Canvas. Bukkit drops it with the plugin's other listeners
     * on disable.
     */
    public static void register(final Plugin plugin, final DeathListener deaths, final MovementListener movement) {
        register(plugin, deaths, movement, EVENTS + "PlayerRespawnAsyncEvent", EVENTS + "PlayerPostRespawnAsyncEvent");
    }

    static boolean register(
        final Plugin plugin, final DeathListener deaths, final MovementListener movement,
        final String respawningName, final String respawnedName
    ) {
        final Class<? extends AbstractRespawnEvent> respawning;
        final Class<? extends AbstractRespawnEvent> respawned;
        final Method setLocation;
        try {
            respawning = Class.forName(respawningName).asSubclass(AbstractRespawnEvent.class);
            respawned = Class.forName(respawnedName).asSubclass(AbstractRespawnEvent.class);
            setLocation = respawning.getMethod("setRespawnLocation", Location.class);
        } catch (final ReflectiveOperationException e) {
            return false;
        }
        final Listener owner = new Listener() {};
        final Map<UUID, Location> origins = new ConcurrentHashMap<>();
        final PluginManager events = plugin.getServer().getPluginManager();

        events.registerEvent(respawning, owner, EventPriority.HIGH, (_, event) -> {
            if (!(event instanceof AbstractRespawnEvent respawn) || !respawning.isInstance(event)) {
                return;
            }
            final Player player = respawn.getPlayer();
            origins.put(player.getUniqueId(), player.getLocation());
            final Location picked = respawn.getRespawnLocation();
            final PlayerRespawnEvent mirror = new PlayerRespawnEvent(player, picked, respawn.isBedSpawn(),
                respawn.isAnchorSpawn(), respawn.isMissingRespawnBlock(), respawn.getRespawnReason());
            deaths.chooseLocation(mirror);
            if (!picked.equals(mirror.getRespawnLocation())) {
                try {
                    setLocation.invoke(event, mirror.getRespawnLocation());
                } catch (final IllegalAccessException | InvocationTargetException e) {
                    throw new IllegalStateException("could not change " + respawning.getName(), e);
                }
            }
        }, plugin);
        events.registerEvent(respawned, owner, EventPriority.MONITOR, (_, event) -> {
            if (!(event instanceof AbstractRespawnEvent respawn) || !respawned.isInstance(event)) {
                return;
            }
            final Player player = respawn.getPlayer();
            final Location origin = origins.remove(player.getUniqueId());
            if (origin == null) {
                return;
            }
            final Location now = player.getLocation();
            deaths.reportRespawn(player, origin, now);
            movement.respawned(player, origin, now);
        }, plugin);
        events.registerEvent(PlayerQuitEvent.class, owner, EventPriority.MONITOR, (_, event) -> {
            if (event instanceof PlayerQuitEvent quit) {
                origins.remove(quit.getPlayer().getUniqueId());
            }
        }, plugin);
        return true;
    }
}

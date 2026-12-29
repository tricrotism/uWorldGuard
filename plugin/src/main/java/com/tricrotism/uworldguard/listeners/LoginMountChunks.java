package com.tricrotism.uworldguard.listeners;

import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Loads the place where the mount of a player who logs in riding was stored, before they are in the game.
 * Paper puts the mount there even when a plugin sends the player somewhere else, such as another world,
 * and {@link LoginMounts} can only bring it to them once that place is loaded. Done there it stops the
 * server, for half a second where the land was never generated.
 *
 * <p>A player's data says whether they were riding, so nobody else's login loads anything.
 */
@NullMarked
public final class LoginMountChunks implements Listener {

    private static final double NEARBY_SQUARED = 25;
    private static final int REACH = 2;
    private static final long PATIENCE_SECONDS = 5;

    private final NamespacedKey riding;

    LoginMountChunks(final Plugin plugin) {
        this.riding = new NamespacedKey(plugin, "riding");
    }

    /**
     * Registers on Paper only. Folia and its forks put the mount where the player logs in.
     */
    public static void register(final Plugin plugin) {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
        } catch (final ClassNotFoundException e) {
            plugin.getServer().getPluginManager().registerEvents(new LoginMountChunks(plugin), plugin);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMounted(final EntityMountEvent event) {
        if (event.getEntity() instanceof final Player player) {
            player.getPersistentDataContainer().set(riding, PersistentDataType.BOOLEAN, true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDismount(final EntityDismountEvent event) {
        if (event.getEntity() instanceof final Player player) {
            player.getPersistentDataContainer().remove(riding);
        }
    }

    /**
     * Fires off the main thread while the player is still connecting, so only they wait. When the land
     * takes longer than that, {@link LoginMounts} loads it.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onSpawnLocation(final AsyncPlayerSpawnLocationEvent event) {
        final UUID uuid = event.getConnection().getProfile().getId();
        if (uuid != null && !event.isNewPlayer()) {
            load(Bukkit.getOfflinePlayer(uuid), event.getSpawnLocation()).completeOnTimeout(null, PATIENCE_SECONDS, TimeUnit.SECONDS).join();
        }
    }

    CompletableFuture<@Nullable Void> load(final OfflinePlayer player, final Location spawn) {
        final CompletableFuture<@Nullable Void> loaded = new CompletableFuture<>();
        final Location stored = player.getPersistentDataContainer().has(riding) ? player.getLocation() : null;
        if (stored == null || stored.getWorld() == spawn.getWorld() && stored.distanceSquared(spawn) <= NEARBY_SQUARED) {
            loaded.complete(null);
            return loaded;
        }
        final int x = stored.getBlockX();
        final int z = stored.getBlockZ();
        spawn.getWorld().getChunksAtAsync(x - REACH >> 4, z - REACH >> 4, x + REACH >> 4, z + REACH >> 4, true,
            () -> loaded.complete(null));
        return loaded;
    }
}

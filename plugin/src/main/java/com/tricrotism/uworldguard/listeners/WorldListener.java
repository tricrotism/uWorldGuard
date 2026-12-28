package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.event.RegionsLoadedEvent;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.selection.WandSelectionProvider;
import com.tricrotism.uworldguard.service.ChunkUnloadService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Loads/unloads a world's regions as worlds come and go after startup.
 */
@NullMarked
public final class WorldListener implements Listener {

    private final RegionContainerImpl container;
    private final ChunkUnloadService chunkUnload;
    private final MovementListener movement;
    private final @Nullable WandSelectionProvider wand;

    public WorldListener(
        final RegionContainerImpl container, final ChunkUnloadService chunkUnload,
        final MovementListener movement, final @Nullable WandSelectionProvider wand
    ) {
        this.container = container;
        this.chunkUnload = chunkUnload;
        this.movement = movement;
        this.wand = wand;
    }

    @EventHandler
    public void onWorldLoad(final WorldLoadEvent event) {
        container.load(event.getWorld());
    }

    /**
     * Regions can load long after the world, with players already standing in them. Without this a
     * region's game mode, speed or flight reached them only once they next crossed a border.
     */
    @EventHandler
    public void onRegionsLoaded(final RegionsLoadedEvent event) {
        for (final Player player : Bukkit.getOnlinePlayers()) {
            if (player.getWorld() == event.getWorld()) {
                movement.refresh(player);
            }
        }
    }

    /**
     * Only once the unload is actually going ahead. {@link WorldUnloadEvent} is cancellable, and
     * dropping the world's manager on an unload another plugin then vetoes would leave that world
     * loaded and locked until its regions had been read again.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(final WorldUnloadEvent event) {
        container.unload(event.getWorld());
        chunkUnload.forget(event.getWorld());
        movement.forgetWorld(event.getWorld());
        if (wand != null) {
            wand.forgetWorld(event.getWorld());
        }
    }
}

package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.event.RegionsLoadedEvent;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.selection.WandSelectionProvider;
import com.tricrotism.uworldguard.service.ChunkUnloadService;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Loads/unloads a world's regions as worlds come and go after startup.
 */
@NullMarked
public final class WorldListener implements Listener {

    private static final String CANVAS_UNLOAD = "io.canvasmc.canvas.event.world.WorldUnloadAsyncEvent";
    private static final long GONE_CHECK_TICKS = 20L;

    private final RegionContainerImpl container;
    private final ChunkUnloadService chunkUnload;
    private final MovementListener movement;
    private final PlacedBlocks placed;
    private final @Nullable WandSelectionProvider wand;
    private volatile @Nullable ScheduledTask goneCheck;

    public WorldListener(
        final RegionContainerImpl container, final ChunkUnloadService chunkUnload,
        final MovementListener movement, final PlacedBlocks placed, final @Nullable WandSelectionProvider wand
    ) {
        this.container = container;
        this.chunkUnload = chunkUnload;
        this.movement = movement;
        this.placed = placed;
        this.wand = wand;
    }

    /**
     * Also notices worlds that go without a {@link WorldUnloadEvent}, which would otherwise lose the
     * edits made since the last autosave. Canvas has its own event for them, and for any other server
     * the held worlds are compared with the server's once a second.
     */
    public void start(final Plugin plugin) {
        start(plugin, CANVAS_UNLOAD);
    }

    void start(final Plugin plugin, final String canvasUnload) {
        registerCanvasUnload(plugin, canvasUnload);
        goneCheck = plugin.getServer().getGlobalRegionScheduler()
            .runAtFixedRate(plugin, _ -> container.goneWorlds(null).forEach(this::forget), GONE_CHECK_TICKS, GONE_CHECK_TICKS);
    }

    public void stop() {
        final ScheduledTask running = goneCheck;
        if (running != null) {
            running.cancel();
            goneCheck = null;
        }
    }

    /**
     * Canvas fires this on its global thread, a few ticks before the world is gone and with no player
     * left in it. It can be cancelled like Paper's event, so it is handled at the same moment.
     */
    private void registerCanvasUnload(final Plugin plugin, final String eventName) {
        final Class<? extends Event> type;
        try {
            type = Class.forName(eventName).asSubclass(Event.class);
        } catch (final ClassNotFoundException _) {
            return;
        }
        plugin.getServer().getPluginManager().registerEvent(type, this, EventPriority.MONITOR,
            (_, event) -> forget(((WorldEvent) event).getWorld()), plugin, true);
    }

    /**
     * A world that is back before anybody noticed it was gone is unloaded first, so its last edits are
     * saved before they are read again.
     */
    @EventHandler
    public void onWorldLoad(final WorldLoadEvent event) {
        container.goneWorlds(event.getWorld()).forEach(this::forget);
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
        forget(event.getWorld());
    }

    private void forget(final World world) {
        container.unload(world);
        chunkUnload.forget(world);
        movement.forgetWorld(world);
        placed.forgetWorld(world);
        if (wand != null) {
            wand.forgetWorld(world);
        }
    }
}

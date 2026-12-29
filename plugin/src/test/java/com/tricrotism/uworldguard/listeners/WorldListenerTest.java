package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.event.RegionsLoadedEvent;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.selection.Selection;
import com.tricrotism.uworldguard.selection.WandSelectionProvider;
import com.tricrotism.uworldguard.service.ChamberedPearlTracker;
import com.tricrotism.uworldguard.service.ChunkUnloadService;
import com.tricrotism.uworldguard.service.CollisionService;
import com.tricrotism.uworldguard.service.PendingRestores;
import com.tricrotism.uworldguard.service.PlayerTickService;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.text.ChatTags;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.WorldEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Nothing about a world is lost or kept when it goes, whichever way the server unloads it: with Paper's
 * event, with the event only Canvas has, or without telling anybody.
 */
class WorldListenerTest {

    private static final UUID ARENA = new UUID(1, 1);

    /**
     * Shaped like {@code io.canvasmc.canvas.event.world.WorldUnloadAsyncEvent}.
     */
    public static final class CanvasUnload extends WorldEvent implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        private boolean cancelled;

        CanvasUnload(final World world) {
            super(world);
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(final boolean cancel) {
            cancelled = cancel;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    /**
     * Keeps region names only, and which worlds were written.
     */
    private static final class Names implements RegionStore {
        private final Map<String, Set<String>> stored = new ConcurrentHashMap<>();
        private final List<String> writes = new ArrayList<>();
        private volatile boolean broken;
        private volatile int failures;
        private volatile @Nullable CountDownLatch hanging;
        private volatile boolean waiting;
        private volatile boolean unreadable;

        @Override
        public synchronized void load(final String worldName, final RegionManager manager) throws IOException {
            if (unreadable) {
                throw new IOException("damaged");
            }
            for (final String name : stored.getOrDefault(worldName, Set.of())) {
                if (manager.getRegion(name) == null) {
                    manager.addRegion(region(name));
                }
            }
        }

        @Override
        public void save(final String worldName, final RegionManager manager) throws Exception {
            final CountDownLatch until = hanging;
            if (until != null) {
                waiting = true;
                until.await();
            }
            write(worldName, manager);
        }

        private synchronized void write(final String worldName, final RegionManager manager) throws IOException {
            if (broken) {
                failures++;
                throw new IOException("the disk is full");
            }
            writes.add(worldName);
            final Set<String> names = new TreeSet<>();
            for (final ProtectedRegion region : manager.getRegions()) {
                if (!region.getId().equals("__global__")) {
                    names.add(region.getId());
                }
            }
            stored.put(worldName, names);
        }
    }

    private static final class Arena extends WorldMock {
        private final UUID id;

        Arena(final UUID id) {
            this.id = id;
            setName("arena");
        }

        @Override
        public UUID getUID() {
            return id == null ? ARENA : id;
        }
    }

    private final Set<World> arrived = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    private final List<String> logged = Collections.synchronizedList(new ArrayList<>());
    private ServerMock server;
    private PluginMock plugin;
    private Names store;
    private RegionContainerImpl container;
    private ChunkUnloadService chunkUnload;
    private MovementListener movement;
    private PlacedBlocks placed;
    private WandSelectionProvider wand;
    private WorldMock lobby;
    private Arena arena;
    private PlayerMock player;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        plugin.getLogger().addHandler(new Handler() {
            @Override
            public void publish(final LogRecord entry) {
                logged.add(entry.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        lobby = server.addSimpleWorld("world");
        store = new Names();
        container = new RegionContainerImpl(plugin, store);
        container.loadAll();
        final RegionQuery query = container.createQuery();
        final MessageService messages = new MessageService(plugin);
        chunkUnload = new ChunkUnloadService(plugin, container);
        movement = new MovementListener(plugin, query, messages, new CollisionService(plugin),
            new ChamberedPearlTracker(plugin), new ChatTags(), new PendingRestores(plugin),
            new PlayerTickService(plugin, container, query, chunkUnload), new Settings());
        placed = new PlacedBlocks(plugin, query, messages);
        wand = new WandSelectionProvider(Material.WOODEN_AXE);
        final WorldListener listener = new WorldListener(container, chunkUnload, movement, placed, wand);
        server.getPluginManager().registerEvents(listener, plugin);
        listener.start(plugin, CanvasUnload.class.getName());
        server.getPluginManager().registerEvent(RegionsLoadedEvent.class, new Listener() {}, EventPriority.MONITOR,
            (_, event) -> arrived.add(((RegionsLoadedEvent) event).getWorld()), plugin);
        player = server.addPlayer();
        server.getScheduler().performTicks(2);

        arena = new Arena(ARENA);
        arrive(arena);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private static ProtectedCuboidRegion region(final String id) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(0, 0, 0), BlockVector3.at(15, 255, 15));
    }

    private void until(final Callable<Boolean> done) throws Exception {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!done.call()) {
            assertTrue(System.nanoTime() < deadline, "nothing happened for 20 seconds");
            server.getScheduler().performTicks(1);
            Thread.sleep(1);
        }
    }

    private void settle() throws Exception {
        until(() -> map(container, "unloadSaves").isEmpty());
    }

    private void arrive(final WorldMock world) throws Exception {
        server.addWorld(world);
        server.getPluginManager().callEvent(new WorldLoadEvent(world));
        until(() -> arrived.contains(world));
    }

    private void aSecondPasses() throws Exception {
        server.getScheduler().performTicks(21);
        settle();
    }

    private void edit(final World world, final String name) {
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        manager.addRegion(region(name));
    }

    private boolean has(final World world, final String name) {
        final RegionManager manager = container.get(world);
        return manager != null && manager.getRegion(name) != null;
    }

    private boolean holds(final World world) throws Exception {
        return map(container, "loaded").containsKey(world.getUID());
    }

    /**
     * Everything the plugin remembers of the arena outside its regions.
     */
    private void leaveTraces() throws Exception {
        final RegionManager manager = container.get(arena);
        assertNotNull(manager);
        final ProtectedCuboidRegion held = region("held");
        held.setFlag(Flags.CHUNK_UNLOAD, State.DENY);
        held.setFlag(Flags.BREAK_PLACED_ONLY, State.ALLOW);
        manager.addRegion(held);
        chunkUnload.start();
        server.getScheduler().performTicks(101);
        wand.setSelection(player, new Selection(arena, BlockVector3.at(0, 0, 0), BlockVector3.at(1, 1, 1)));
        this.<UUID, Location>map(movement, "lastPosition").put(player.getUniqueId(), new Location(arena, 1, 64, 1));
        final BlockState before = arena.getBlockAt(1, 64, 1).getState();
        arena.getBlockAt(1, 64, 1).setType(Material.STONE);
        placed.onPlaced(new BlockPlaceEvent(arena.getBlockAt(1, 64, 1), before, arena.getBlockAt(1, 63, 1),
            new ItemStack(Material.STONE), player, true, EquipmentSlot.HAND));
        assertEquals(List.of("chunks", "wand", "movement", "placed"), traces());
    }

    private List<String> traces() throws Exception {
        final List<String> found = new ArrayList<>();
        if (map(chunkUnload, "wanted").containsKey(ARENA)) {
            found.add("chunks");
        }
        if (wand.getSelection(player) != null) {
            found.add("wand");
        }
        final Collection<Location> positions = this.<UUID, Location>map(movement, "lastPosition").values();
        if (positions.stream().anyMatch(position -> position.getWorld() == arena)) {
            found.add("movement");
        }
        if (map(placed, "cached").containsKey(ARENA)) {
            found.add("placed");
        }
        return found;
    }

    @SuppressWarnings("unchecked")
    private <K, V> Map<K, V> map(final Object owner, final String field) throws Exception {
        final Field declared = owner.getClass().getDeclaredField(field);
        declared.setAccessible(true);
        return (Map<K, V>) declared.get(owner);
    }

    @Test
    void aCanvasUnloadKeepsTheLastEditsAndForgetsTheWorld() throws Exception {
        leaveTraces();
        edit(arena, "late");

        server.getPluginManager().callEvent(new CanvasUnload(arena));
        settle();
        server.removeWorld(arena);

        assertEquals(List.of(), traces());
        assertFalse(holds(arena), "the regions of a world that is gone stay in memory");
        assertEquals(Set.of("held", "late"), store.stored.get("arena"));

        final Arena again = new Arena(ARENA);
        arrive(again);
        assertTrue(has(again, "late"), "the edit made before the unload is gone");
    }

    @Test
    void aCancelledCanvasUnloadLeavesTheWorldProtected() throws Exception {
        edit(arena, "late");
        server.getPluginManager().registerEvent(CanvasUnload.class, new Listener() {}, EventPriority.HIGHEST,
            (_, event) -> ((Cancellable) event).setCancelled(true), plugin);

        server.getPluginManager().callEvent(new CanvasUnload(arena));
        aSecondPasses();

        assertTrue(has(arena, "late"));
        assertEquals(List.of(), store.writes);
    }

    @Test
    void anUnloadWithPapersEventForgetsEverythingToo() throws Exception {
        leaveTraces();

        server.getPluginManager().callEvent(new WorldUnloadEvent(arena));
        settle();
        server.removeWorld(arena);

        assertEquals(List.of(), traces());
        assertFalse(holds(arena));
        assertEquals(Set.of("held"), store.stored.get("arena"));
    }

    @Test
    void aWorldThatVanishesWithoutAnEventIsSavedAndForgottenWithinASecond() throws Exception {
        leaveTraces();
        edit(arena, "late");

        server.removeWorld(arena);
        aSecondPasses();

        assertEquals(List.of(), traces());
        assertFalse(holds(arena));
        assertEquals(Set.of("held", "late"), store.stored.get("arena"));
        assertEquals(List.of("arena"), store.writes, "saved once, and no world that is still there");
        assertTrue(holds(lobby));
    }

    @Test
    void anEditSurvivesWhenTheWorldIsBackBeforeAnybodyNoticedItWasGone() throws Exception {
        edit(arena, "late");
        server.removeWorld(arena);

        final Arena again = new Arena(ARENA);
        arrive(again);

        assertTrue(has(again, "late"), "the edit made before the unload is gone");
    }

    @Test
    void anotherWorldOfTheSameNameIsNotOverwrittenByTheOneThatIsGone() throws Exception {
        edit(arena, "old");
        server.removeWorld(arena);

        final Arena next = new Arena(new UUID(2, 2));
        arrive(next);
        assertTrue(has(next, "old"));
        edit(next, "new");
        aSecondPasses();
        container.saveAllBlocking(5, 20);

        assertEquals(Set.of("old", "new"), store.stored.get("arena"));
        assertFalse(holds(arena), "both worlds of that name are held");
    }

    @Test
    void aWorldBackAfterACanvasUnloadStaysLockedUntilItsLastEditIsSaved() throws Exception {
        edit(arena, "late");
        store.broken = true;
        server.getPluginManager().callEvent(new CanvasUnload(arena));
        server.removeWorld(arena);
        until(() -> store.failures > 0);

        final Arena again = new Arena(ARENA);
        server.addWorld(again);
        server.getPluginManager().callEvent(new WorldLoadEvent(again));
        final RegionManager standIn = container.get(again);
        assertNotNull(standIn);
        assertTrue(standIn.isLocked());

        store.broken = false;
        until(() -> {
            container.retryLocked((_, _) -> {});
            return arrived.contains(again);
        });
        assertTrue(has(again, "late"), "the edit made before the unload is gone");
    }

    @Test
    void aWorldBackWhileItsCanvasUnloadSaveHangsStaysLockedUntilItIsThrough() throws Exception {
        edit(arena, "late");
        final CountDownLatch hanging = new CountDownLatch(1);
        store.hanging = hanging;
        server.getPluginManager().callEvent(new CanvasUnload(arena));
        server.removeWorld(arena);
        until(() -> store.waiting);

        final Arena again = new Arena(ARENA);
        server.addWorld(again);
        server.getPluginManager().callEvent(new WorldLoadEvent(again));
        assertTrue(container.get(again).isLocked());
        until(() -> logged.stream().anyMatch(line -> line.contains("World 'arena' is LOCKED") && line.contains("not saved yet")));
        assertTrue(container.get(again).isLocked());
        assertFalse(arrived.contains(again));

        store.hanging = null;
        hanging.countDown();
        until(() -> arrived.contains(again));
        assertFalse(container.get(again).isLocked());
        assertTrue(has(again, "late"), "the edit made before the unload is gone");
    }

    @Test
    void everyWayAWorldGoesIsReportedOnceWithWhetherItWasLocked() throws Exception {
        final List<String> gone = Collections.synchronizedList(new ArrayList<>());
        container.watchUnloads((world, locked) -> gone.add(world.getName() + " " + locked));

        server.getPluginManager().callEvent(new CanvasUnload(arena));
        server.removeWorld(arena);
        aSecondPasses();
        assertEquals(List.of("arena false"), gone, "Canvas's event, for an open world");

        final Arena again = new Arena(ARENA);
        arrive(again);
        server.removeWorld(again);
        aSecondPasses();
        assertEquals(List.of("arena false", "arena false"), gone, "without an event");

        gone.clear();
        store.unreadable = true;
        final Arena locked = new Arena(ARENA);
        server.addWorld(locked);
        server.getPluginManager().callEvent(new WorldLoadEvent(locked));
        assertTrue(container.get(locked).isLocked());
        server.getPluginManager().callEvent(new CanvasUnload(locked));
        server.removeWorld(locked);
        aSecondPasses();
        assertEquals(List.of("arena true"), gone, "Canvas's event, for a locked world");
    }

    @Test
    void worldsThatStayAreLeftAlone() throws Exception {
        edit(arena, "late");
        final RegionManager manager = container.get(arena);

        aSecondPasses();
        aSecondPasses();

        assertSame(manager, container.get(arena));
        assertEquals(List.of(), store.writes);
    }
}

package com.tricrotism.uworldguard.service;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.GlobalProtectedRegion;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionType;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.Location;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * chunk-unload deny holds the chunks players stood in, never loads one itself, and does not spread
 * to neighbours.
 */
class ChunkUnloadServiceTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    /**
     * MockBukkit leaves plugin chunk tickets unimplemented. As on Paper, adding one loads the chunk.
     */
    private static final class TicketWorld extends WorldMock {

        private final Map<Long, Set<Plugin>> tickets = new HashMap<>();

        @Override
        public boolean addPluginChunkTicket(final int x, final int z, final Plugin plugin) {
            getChunkAt(x, z);
            return tickets.computeIfAbsent(key(x, z), _ -> new HashSet<>()).add(plugin);
        }

        @Override
        public boolean removePluginChunkTicket(final int x, final int z, final Plugin plugin) {
            final Set<Plugin> holders = tickets.get(key(x, z));
            return holders != null && holders.remove(plugin);
        }

        @Override
        public Collection<Plugin> getPluginChunkTickets(final int x, final int z) {
            return tickets.getOrDefault(key(x, z), Set.of());
        }

        private static long key(final int x, final int z) {
            return ((long) x << 32) | (z & 0xffffffffL);
        }
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void onlyChunksPlayersStoodInAreHeldUntilTheRegionStopsDenying() {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        final TicketWorld world = new TicketWorld();
        world.setName("world");
        server.addWorld(world);
        final RegionContainerImpl container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        final ProtectedCuboidRegion spawn =
            new ProtectedCuboidRegion("spawn", BlockVector3.at(0, 0, 0), BlockVector3.at(47, 255, 15));
        spawn.setFlag(Flags.CHUNK_UNLOAD, State.DENY);
        manager.addRegion(spawn);
        world.getChunkAt(0, 0);

        final ChunkUnloadService service = new ChunkUnloadService(plugin, container);
        service.start();
        server.getScheduler().performTicks(101);

        assertTrue(world.getPluginChunkTickets(0, 0).isEmpty(), "a loaded chunk nobody stood in is not held");
        assertFalse(world.isChunkLoaded(2, 0), "the reconcile loads nothing");

        final PlayerMock player = server.addPlayer();
        player.teleport(new Location(world, 24.5, 64, 8.5));
        service.visit(player);
        assertTrue(world.getPluginChunkTickets(1, 0).contains(plugin), "the chunk a player stood in is held");
        assertTrue(world.getPluginChunkTickets(0, 0).isEmpty(), "its neighbours are not");
        assertTrue(world.getPluginChunkTickets(2, 0).isEmpty(), "its neighbours are not");

        player.teleport(new Location(world, 88.5, 64, 8.5));
        service.visit(player);
        assertTrue(world.getPluginChunkTickets(5, 0).isEmpty(), "a chunk outside the region is not held");

        spawn.setFlag(Flags.CHUNK_UNLOAD, null);
        server.getScheduler().performTicks(100);
        assertTrue(world.getPluginChunkTickets(1, 0).isEmpty(), "the ticket goes when the region stops denying");
    }

    /**
     * Counts how often its bounds are read, which the reconcile does once per walk while it denies.
     */
    private static final class CountingRegion extends ProtectedRegion {

        private int reads;

        CountingRegion(final String id) {
            super(id);
        }

        @Override
        public RegionType getType() {
            return RegionType.CUBOID;
        }

        @Override
        public boolean contains(final int x, final int y, final int z) {
            return x >= 0 && x <= 15 && z >= 0 && z <= 15;
        }

        @Override
        public BlockVector3 getMinimumPoint() {
            reads++;
            return BlockVector3.at(0, 0, 0);
        }

        @Override
        public BlockVector3 getMaximumPoint() {
            return BlockVector3.at(15, 255, 15);
        }
    }

    private static ProtectedCuboidRegion box(final String id, final int cx, final int cz, final int chunks) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(cx << 4, 0, cz << 4),
            BlockVector3.at((cx + chunks << 4) - 1, 255, (cz + chunks << 4) - 1));
    }

    @Test
    void onlyAnEditThatCanConcernTheFlagWalksTheRegionsAgain() {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        final TicketWorld world = new TicketWorld();
        world.setName("world");
        server.addWorld(world);
        final RegionContainerImpl container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        final CountingRegion spawn = new CountingRegion("spawn");
        spawn.setFlag(Flags.CHUNK_UNLOAD, State.DENY);
        manager.addRegion(spawn);
        new ChunkUnloadService(plugin, container).start();
        server.getScheduler().performTicks(101);

        spawn.reads = 0;
        server.getScheduler().performTicks(100);
        assertEquals(0, spawn.reads, "nothing changed");

        final ProtectedCuboidRegion town = box("town", 10, 10, 4);
        manager.addRegion(town);
        final ProtectedCuboidRegion plot = box("plot", 11, 11, 1);
        plot.setFlag(Flags.PVP, State.DENY);
        plot.setParent(town);
        manager.addRegion(plot);
        plot.setPriority(5);
        manager.redefineRegion(box("plot", 12, 12, 1));
        manager.removeRegion("plot");
        spawn.reads = 0;
        server.getScheduler().performTicks(100);
        assertEquals(0, spawn.reads, "claims that never had the flag came, changed and went");

        town.setFlag(Flags.CHUNK_UNLOAD, State.ALLOW);
        spawn.reads = 0;
        server.getScheduler().performTicks(100);
        assertTrue(spawn.reads > 0, "the flag was set");
    }

    /**
     * Random edits against a model that works out the covered chunks from scratch at every pass. The
     * parents include regions in no world and in the other world, whose edits no count kept by the
     * child's own world would see. A random parent can close a cycle, which is refused and changes
     * nothing. The clock starts one tick in, so each step holds one reconcile and the tick after it,
     * which runs its releases.
     */
    @Test
    void randomEditsHoldAndReleaseWhatAFullWalkWould() {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        final RegionContainerImpl container = new RegionContainerImpl(plugin, NO_STORE);
        final TicketWorld[] worlds = {new TicketWorld(), new TicketWorld()};
        for (int i = 0; i < worlds.length; i++) {
            worlds[i].setName("world" + i);
            server.addWorld(worlds[i]);
        }
        container.loadAll();
        final ChunkUnloadService service = new ChunkUnloadService(plugin, container);
        service.start();
        server.getScheduler().performTicks(1);
        final PlayerMock player = server.addPlayer();
        final List<ProtectedRegion> strays = List.of(box("stray0", 0, 0, 1), box("stray1", 0, 0, 1));
        final List<Set<Long>> covered = List.of(new HashSet<>(), new HashSet<>());
        final List<Set<Long>> expected = List.of(new HashSet<>(), new HashSet<>());
        final Random random = new Random(20261228L);

        for (int step = 0; step < 6000; step++) {
            for (int edits = random.nextInt(4); edits > 0; edits--) {
                edit(random, container, worlds, strays);
            }
            for (int w = 0; w < worlds.length; w++) {
                final int cx = random.nextInt(8);
                final int cz = random.nextInt(8);
                player.setLocation(new Location(worlds[w], (cx << 4) + 8.5, 64, (cz << 4) + 8.5));
                service.visit(player);
                if (covered.get(w).contains(TicketWorld.key(cx, cz))) {
                    expected.get(w).add(TicketWorld.key(cx, cz));
                }
            }
            server.getScheduler().performTicks(100);
            for (int w = 0; w < worlds.length; w++) {
                final RegionManager manager = container.get(worlds[w]);
                assertNotNull(manager);
                covered.get(w).clear();
                for (final ProtectedRegion region : manager.getRegions()) {
                    if (region.getType() == RegionType.GLOBAL || region.getFlag(Flags.CHUNK_UNLOAD) != State.DENY) {
                        continue;
                    }
                    for (int cx = region.getMinimumPoint().x() >> 4; cx <= region.getMaximumPoint().x() >> 4; cx++) {
                        for (int cz = region.getMinimumPoint().z() >> 4; cz <= region.getMaximumPoint().z() >> 4; cz++) {
                            covered.get(w).add(TicketWorld.key(cx, cz));
                        }
                    }
                }
                expected.get(w).retainAll(covered.get(w));
            }
            for (int w = 0; w < worlds.length; w++) {
                final Set<Long> held = new HashSet<>();
                worlds[w].tickets.forEach((key, holders) -> {
                    if (!holders.isEmpty()) {
                        held.add(key);
                    }
                });
                assertEquals(expected.get(w), held, "world " + w + " after step " + step);
            }
        }
    }

    private static void edit(
        final Random random, final RegionContainerImpl container, final TicketWorld[] worlds,
        final List<ProtectedRegion> strays
    ) {
        final RegionManager manager = container.get(worlds[random.nextInt(worlds.length)]);
        final RegionManager other = container.get(worlds[random.nextInt(worlds.length)]);
        assertNotNull(manager);
        assertNotNull(other);
        final String id = "r" + random.nextInt(8);
        final ProtectedRegion region = manager.getRegion(id);
        final State[] values = {State.DENY, State.DENY, State.ALLOW, null};
        final State value = values[random.nextInt(values.length)];
        switch (random.nextInt(9)) {
            case 0 -> {
                final ProtectedCuboidRegion added = box(id, random.nextInt(8), random.nextInt(8), 1 + random.nextInt(3));
                added.setFlag(Flags.CHUNK_UNLOAD, value);
                manager.addRegion(added);
            }
            case 1 -> manager.removeRegion(id);
            case 2 -> manager.redefineRegion(box(id, random.nextInt(8), random.nextInt(8), 1 + random.nextInt(3)));
            case 3 -> strays.get(random.nextInt(strays.size())).setFlag(Flags.CHUNK_UNLOAD, value);
            case 4 -> {
                final ProtectedRegion global = manager.getRegion(GlobalProtectedRegion.ID);
                assertNotNull(global);
                global.setFlag(Flags.CHUNK_UNLOAD, value);
            }
            case 5 -> manager.addRegionIfAbsent(box(id, random.nextInt(8), random.nextInt(8), 1));
            default -> {
                if (region == null) {
                    return;
                }
                switch (random.nextInt(4)) {
                    case 0 -> region.setFlag(Flags.CHUNK_UNLOAD, value);
                    case 1 -> region.copyStateFrom(strays.get(random.nextInt(strays.size())));
                    default -> {
                        final ProtectedRegion parent = switch (random.nextInt(4)) {
                            case 0 -> strays.get(random.nextInt(strays.size()));
                            case 1 -> null;
                            default -> other.getRegion("r" + random.nextInt(8));
                        };
                        try {
                            region.setParent(parent);
                        } catch (final IllegalArgumentException _) {
                        }
                    }
                }
            }
        }
    }

    @Test
    void aWorldLoadedAgainIsWalkedAgain() {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        final TicketWorld world = new TicketWorld();
        world.setName("world");
        server.addWorld(world);
        final RegionContainerImpl container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        manager.addRegion(box("spawn", 0, 0, 1));
        Objects.requireNonNull(manager.getRegion("spawn")).setFlag(Flags.CHUNK_UNLOAD, State.DENY);
        final ChunkUnloadService service = new ChunkUnloadService(plugin, container);
        service.start();
        final PlayerMock player = server.addPlayer();
        player.setLocation(new Location(world, 8.5, 64, 8.5));
        server.getScheduler().performTicks(101);
        service.visit(player);
        assertTrue(world.getPluginChunkTickets(0, 0).contains(plugin));

        container.loadAll();
        assertNotSame(manager, container.get(world));
        server.getScheduler().performTicks(101);
        assertTrue(world.getPluginChunkTickets(0, 0).isEmpty(), "the regions loaded again hold no deny");
    }

    /**
     * The other world uses the flag all along, so every pass looks at the locked one too. The unlock is
     * polled for, since MockBukkit's wait for async tasks also cancels the reconcile.
     */
    @Test
    void aWorldThatUnlocksHoldsItsChunksFromThenOn() throws InterruptedException {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        final TicketWorld[] worlds = {new TicketWorld(), new TicketWorld()};
        for (int i = 0; i < worlds.length; i++) {
            worlds[i].setName("world" + i);
            server.addWorld(worlds[i]);
        }
        final AtomicBoolean damaged = new AtomicBoolean(true);
        final RegionContainerImpl container = new RegionContainerImpl(plugin, new RegionStore() {
            @Override
            public void load(final String worldName, final RegionManager manager) throws IOException {
                if (worldName.equals("world1") && damaged.get()) {
                    throw new IOException("damaged");
                }
                final ProtectedCuboidRegion spawn = box("spawn", 0, 0, 1);
                spawn.setFlag(Flags.CHUNK_UNLOAD, State.DENY);
                manager.addRegion(spawn);
            }

            @Override
            public void save(final String worldName, final RegionManager manager) {}
        });
        container.loadAll();
        final ChunkUnloadService service = new ChunkUnloadService(plugin, container);
        service.start();
        server.getScheduler().performTicks(101);
        final PlayerMock player = server.addPlayer();
        for (final TicketWorld world : worlds) {
            player.setLocation(new Location(world, 8.5, 64, 8.5));
            service.visit(player);
        }
        assertTrue(worlds[0].getPluginChunkTickets(0, 0).contains(plugin));
        assertTrue(worlds[1].getPluginChunkTickets(0, 0).isEmpty(), "a locked world holds nothing");

        damaged.set(false);
        assertEquals(List.of("world1"), container.retryLocked((_, _) -> {}));
        for (int i = 0; i < 1_000 && container.get(worlds[1]).isLocked(); i++) {
            server.getScheduler().performTicks(1);
            Thread.sleep(5);
        }
        assertFalse(container.get(worlds[1]).isLocked());
        server.getScheduler().performTicks(101);
        service.visit(player);

        assertTrue(worlds[0].getPluginChunkTickets(0, 0).contains(plugin));
        assertTrue(worlds[1].getPluginChunkTickets(0, 0).contains(plugin), "its own regions decide now");
    }
}

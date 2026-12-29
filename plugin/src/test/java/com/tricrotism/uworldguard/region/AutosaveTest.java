package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.storage.YamlRegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What the autosave and the unload of a world write, and how many saves run at once.
 */
class AutosaveTest {

    private static final class Store implements RegionStore {
        final Map<String, Integer> written = new ConcurrentHashMap<>();
        final Map<String, CountDownLatch> stuck = new ConcurrentHashMap<>();
        final Map<String, Error> errors = new ConcurrentHashMap<>();
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();

        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) throws Exception {
            most.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                final Error error = errors.remove(worldName);
                if (error != null) {
                    throw error;
                }
                final CountDownLatch latch = stuck.get(worldName);
                if (latch != null) {
                    latch.await();
                } else {
                    Thread.sleep(5);
                }
                written.merge(worldName, 1, Integer::sum);
            } finally {
                running.decrementAndGet();
            }
        }
    }

    private final Store store = new Store();
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private ServerMock server;
    private PluginMock plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        plugin.getLogger().addHandler(new Handler() {
            @Override
            public void publish(final LogRecord entry) {
                log.add(entry.getLevel() + " " + entry.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
    }

    @AfterEach
    void tearDown() {
        store.stuck.values().forEach(CountDownLatch::countDown);
        MockBukkit.unmock();
    }

    private RegionContainerImpl worlds(final RegionStore used, final int count) {
        for (int i = 0; i < count; i++) {
            server.addSimpleWorld("w" + i);
        }
        final RegionContainerImpl container = new RegionContainerImpl(plugin, used, 200);
        container.loadAll();
        return container;
    }

    private RegionManager manager(final RegionContainerImpl container, final int world) {
        return container.get(Objects.requireNonNull(server.getWorld("w" + world)));
    }

    private static void claim(final RegionManager manager, final String id) {
        manager.addRegion(new ProtectedCuboidRegion(id, BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));
    }

    private interface Condition {
        boolean holds();
    }

    /**
     * @param ticks how far the server's clock may run meanwhile
     */
    private void until(final int ticks, final Condition condition) throws InterruptedException {
        for (int i = 0; i < 2000 && !condition.holds(); i++) {
            if (i < ticks) {
                server.getScheduler().performTicks(1);
            }
            Thread.sleep(5);
        }
        assertTrue(condition.holds(), store.written + " " + log);
    }

    @Test
    void anAutosaveThatRunsOutOfMemoryIsRepeatedAndSaidSo() throws Exception {
        final RegionContainerImpl container = worlds(store, 1);
        claim(manager(container, 0), "claim");
        store.errors.put("w0", new OutOfMemoryError("Java heap space"));
        container.saveAll();
        until(100, () -> log.stream().anyMatch(line -> line.contains("Failed to save regions for world w0")));
        assertTrue(store.written.isEmpty());

        until(100, () -> {
            container.saveAll();
            return store.written.containsKey("w0");
        });
    }

    @Test
    void atMostFourWorldsAreSavedAtOnceAndEachOnce() throws Exception {
        final RegionContainerImpl container = worlds(store, 40);
        for (int i = 0; i < 40; i++) {
            claim(manager(container, i), "claim");
        }
        container.saveAll();
        container.saveAll();
        until(100, () -> store.written.size() == 40);

        assertTrue(store.most.get() <= 4, store.most + " at once");
        assertEquals(Set.of(1), new HashSet<>(store.written.values()));
    }

    @Test
    void savesThatHangDoNotHoldUpTheOthersForLong() throws Exception {
        final RegionContainerImpl container = worlds(store, 12);
        for (int i = 0; i < 4; i++) {
            store.stuck.put("w" + i, new CountDownLatch(1));
            claim(manager(container, i), "claim");
        }
        container.saveAll();
        until(100, () -> store.running.get() == 4);
        for (int i = 4; i < 12; i++) {
            claim(manager(container, i), "claim");
        }
        container.saveAll();
        until(1500, () -> store.written.size() == 8);

        store.stuck.values().forEach(CountDownLatch::countDown);
        until(1500, () -> store.written.size() == 12);
        assertEquals(Set.of(1), new HashSet<>(store.written.values()));
        store.most.set(0);
        for (int i = 0; i < 12; i++) {
            claim(manager(container, i), "second");
        }
        container.saveAll();
        until(1500, () -> store.written.values().stream().allMatch(count -> count == 2));
        assertTrue(store.most.get() <= 4, "the places of the saves that hung come back, but no more: " + store.most);
    }

    /**
     * Four saves hang while the others wait. One of those is then edited again, one is unloaded, and one
     * is unloaded and loaded again.
     */
    @Test
    void aWaitingWorldIsNeitherLostNorSavedTwice() throws Exception {
        final RegionContainerImpl container = worlds(store, 8);
        for (int i = 0; i < 8; i++) {
            if (i < 4) {
                store.stuck.put("w" + i, new CountDownLatch(1));
            }
            claim(manager(container, i), "claim");
            if (i == 3) {
                container.saveAll();
                until(100, () -> store.running.get() == 4);
            }
        }
        container.saveAll();
        claim(manager(container, 4), "edited while waiting");
        final WorldMock unloaded = (WorldMock) server.getWorld("w5");
        container.unload(unloaded);
        final WorldMock again = (WorldMock) server.getWorld("w6");
        container.unload(again);
        until(100, () -> store.written.keySet().containsAll(Set.of("w5", "w6")));
        container.load(again);
        until(100, () -> !container.get(again).isLocked());

        store.stuck.values().forEach(CountDownLatch::countDown);
        until(100, () -> store.written.size() == 8 && store.running.get() == 0);
        for (int i = 0; i < 20; i++) {
            server.getScheduler().performTicks(1);
            Thread.sleep(5);
        }
        assertEquals(Set.of(1), new HashSet<>(store.written.values()), store.written.toString());
    }

    @Test
    void theStopTakesOverWhatStillWaits() throws Exception {
        final RegionContainerImpl container = worlds(store, 30);
        for (int i = 0; i < 4; i++) {
            store.stuck.put("w" + i, new CountDownLatch(1));
            claim(manager(container, i), "claim");
        }
        container.saveAll();
        until(100, () -> store.running.get() == 4);
        for (int i = 4; i < 30; i++) {
            claim(manager(container, i), "claim");
        }
        container.saveAll();
        store.stuck.values().forEach(CountDownLatch::countDown);
        container.saveAllBlocking(1, 30);

        assertEquals(30, store.written.size());
        assertFalse(log.toString().contains("are lost"), log.toString());
    }

    @Test
    void aWorldNobodyEverEditedLeavesNoFile(@TempDir final Path folder) throws Exception {
        final YamlRegionStore files = new YamlRegionStore(folder.toFile());
        final Path stored = folder.resolve("regions");
        Files.createDirectories(stored);
        final String empty = "regions: {}\n# kept by hand\n";
        Files.writeString(stored.resolve("w1.yml"), empty);
        final RegionContainerImpl container = worlds(files, 9);
        manager(container, 2).getRegion(GlobalProtectedRegion.ID).getMembers().addPlayer(new UUID(1, 2));
        manager(container, 3).getRegion(GlobalProtectedRegion.ID).getOwners().addGroup("staff");
        manager(container, 4).getRegion(GlobalProtectedRegion.ID).setFlag(Flags.PVP, State.DENY);
        claim(manager(container, 5), "claim");
        claim(manager(container, 6), "claim");
        manager(container, 6).removeRegion("claim");
        manager(container, 7).getRegion(GlobalProtectedRegion.ID).setPriority(3);
        for (int i = 0; i < 8; i++) {
            container.unload(server.getWorld("w" + i));
        }
        until(100, () -> Files.exists(stored.resolve("w7.yml")) && Files.exists(stored.resolve("w5.yml"))
            && Files.exists(stored.resolve("w6.yml")) && Files.exists(stored.resolve("w4.yml")));
        container.saveAllBlocking(5, 30);

        assertFalse(Files.exists(stored.resolve("w0.yml")), "unloaded");
        assertFalse(Files.exists(stored.resolve("w8.yml")), "still loaded at the stop");
        assertEquals(empty, Files.readString(stored.resolve("w1.yml")), "a file that is there stays as it is");
        final RegionContainerImpl next = new RegionContainerImpl(plugin, files, 200);
        next.loadAll();
        assertTrue(manager(next, 2).getRegion(GlobalProtectedRegion.ID).getMembers().getPlayers().contains(new UUID(1, 2)));
        assertTrue(manager(next, 3).getRegion(GlobalProtectedRegion.ID).getOwners().getGroups().contains("staff"));
        assertEquals(State.DENY, manager(next, 4).getRegion(GlobalProtectedRegion.ID).getFlag(Flags.PVP));
        assertTrue(manager(next, 5).hasRegion("claim"));
        assertEquals(1, manager(next, 6).size());
        assertEquals(3, manager(next, 7).getRegion(GlobalProtectedRegion.ID).getPriority());
    }

    /**
     * A claim that reached the storage and is taken out again by something that leaves no mark, which
     * must not come back at the next start.
     */
    @Test
    void anEmptiedWorldThatWasOnceEditedIsWritten(@TempDir final Path folder) throws Exception {
        final YamlRegionStore files = new YamlRegionStore(folder.toFile());
        final RegionContainerImpl container = worlds(files, 1);
        claim(manager(container, 0), "claim");
        container.saveAll();
        until(100, () -> Files.exists(folder.resolve("regions/w0.yml")));
        manager(container, 0).removeRegion("claim");
        manager(container, 0).clearDirty();
        container.saveAllBlocking(5, 30);

        final RegionManager stored = new RegionManager();
        files.load("w0", stored);
        assertFalse(stored.hasRegion("claim"));
    }
}

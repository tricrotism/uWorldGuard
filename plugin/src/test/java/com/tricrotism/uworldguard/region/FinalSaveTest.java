package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.InlineAsync;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The saves nothing comes after: an unloaded world is tried until it is stored, a stopping server ends
 * even when the store does not.
 */
class FinalSaveTest {

    /**
     * Fails or blocks per world, and counts what was written.
     */
    private static final class Store implements RegionStore {
        final Map<String, Integer> failures = new ConcurrentHashMap<>();
        final Map<String, CountDownLatch> stuck = new ConcurrentHashMap<>();
        final Map<String, Integer> written = new ConcurrentHashMap<>();
        final Set<String> interrupted = ConcurrentHashMap.newKeySet();

        final List<String> order = Collections.synchronizedList(new ArrayList<>());
        final Set<String> waiting = ConcurrentHashMap.newKeySet();
        final Set<String> held = ConcurrentHashMap.newKeySet();
        volatile Consumer<RegionManager> stored = manager -> manager.addRegion(
            new ProtectedCuboidRegion("stored", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));

        @Override
        public void load(final String worldName, final RegionManager manager) {
            order.add("load " + worldName);
            stored.accept(manager);
        }

        @Override
        public boolean holds(final String worldName, final RegionManager manager) {
            return held.contains(worldName);
        }

        @Override
        public void save(final String worldName, final RegionManager manager) throws Exception {
            if (failures.merge(worldName, -1, Integer::sum) >= 0) {
                order.add("failed " + worldName);
                throw new IOException("connection lost");
            }
            final CountDownLatch latch = stuck.get(worldName);
            if (latch != null) {
                waiting.add(worldName);
                try {
                    latch.await();
                } catch (final InterruptedException e) {
                    interrupted.add(worldName);
                    throw e;
                }
            }
            order.add("saved " + worldName);
            written.merge(worldName, 1, Integer::sum);
        }

        final List<Long> hurried = new ArrayList<>();

        @Override
        public void stopping(final long seconds) {
            hurried.add(seconds);
        }
    }

    private final Store store = new Store();
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private ServerMock server;
    private Plugin plugin;
    private RegionContainerImpl container;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        InlineAsync.install(server);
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
        for (final String name : new String[]{"world", "world_nether", "spawn", "hub"}) {
            server.addSimpleWorld(name);
        }
        container = new RegionContainerImpl(plugin, store, 200, 300);
        container.loadAll();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private long errors(final String world) {
        return log.stream().filter(line -> line.startsWith("SEVERE") && line.contains("world " + world + ":")).count();
    }

    @Test
    void aFailedShutdownSaveIsTriedTwiceMoreWithPausesTheWorldsShare() {
        store.failures.put("world", 1);
        store.failures.put("hub", 2);
        store.failures.put("spawn", 3);
        edited("spawn");
        final long start = System.nanoTime();
        container.saveAllBlocking(0, 30);
        final long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertEquals(Map.of("world", 1, "hub", 1, "world_nether", 1), store.written);
        assertEquals(1, log.stream().filter(line -> line.startsWith("SEVERE")).count(), log.toString());
        assertTrue(log.stream().anyMatch(line -> line.startsWith("SEVERE Failed to save regions for world spawn")
            && line.contains("are lost")));
        assertTrue(millis >= 500 && millis < 5000, millis + " ms");
    }

    @Test
    void nothingIsWaitedForWhenNoWorldHasAnythingToLose() {
        store.stored = manager -> manager.addRegion(new ProtectedCuboidRegion("claim", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));
        for (final String name : List.of("world", "world_nether", "spawn", "hub")) {
            store.failures.put(name, 1000);
            store.held.add(name);
        }
        container = new RegionContainerImpl(plugin, store, 20_000);
        container.loadAll();
        final long start = System.nanoTime();
        container.saveAllBlocking(0, 30);

        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
        assertEquals(4, log.stream().filter(line -> line.contains("nothing is lost")).count(), log.toString());
        assertEquals(List.of(), lost());
    }

    @Test
    void anAutosaveStillRunningAtTheStopIsHurried() {
        container.saveAllBlocking(0, 30);
        container = new RegionContainerImpl(plugin, store, 200);
        container.saveAllBlocking(0, 0);
        assertEquals(List.of(10L, 60L), store.hurried);
    }

    @Test
    void noPauseGoesPastTheLimit() {
        store.failures.put("spawn", 1);
        container = new RegionContainerImpl(plugin, store, 60_000);
        container.loadAll();
        edited("spawn");
        final long start = System.nanoTime();
        container.saveAllBlocking(0, 2);

        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
        assertEquals(1, log.stream().filter(line -> line.startsWith("SEVERE")).count(), log.toString());
    }

    private void seconds(final int count) {
        server.getScheduler().performTicks(20L * count);
    }

    /**
     * Lets the clock run until the store has been asked {@code calls} times since the worlds loaded.
     */
    private void untilAsked(final int calls) {
        for (int i = 0; i < 1000 && store.order.size() < 4 + calls; i++) {
            seconds(1);
        }
        assertEquals(4 + calls, store.order.size(), store.order.toString());
    }

    @Test
    void anUnloadSaveIsTriedUntilItGoesThrough() throws Exception {
        store.failures.put("spawn", 6);
        container.unload(server.getWorld("spawn"));
        untilAsked(1);
        seconds(3);
        assertEquals(List.of("failed spawn"), store.order.subList(4, store.order.size()), "a real pause comes first");
        untilAsked(7);

        assertEquals(1, store.written.get("spawn"));
        assertTrue(log.stream().anyMatch(line -> line.contains("spawn") && line.contains("kept in memory")), log.toString());
        assertFalse(log.stream().anyMatch(line -> line.contains("are lost")), log.toString());
        seconds(400);
        container.saveAllBlocking(0, 30);
        assertEquals(1, store.written.get("spawn"), "saved once and forgotten");
    }

    @Test
    void aWorldLoadedAgainWaitsForItsUnloadSave() throws Exception {
        store.failures.put("spawn", 3);
        final World spawn = server.getWorld("spawn");
        container.unload(spawn);
        untilAsked(1);
        container.load(spawn);
        seconds(3);
        assertTrue(container.get(spawn).isLocked(), "its stored regions are not the last ones");
        assertTrue(log.stream().anyMatch(line -> line.contains("spawn") && line.contains("loaded again")), log.toString());
        untilAsked(5);
        seconds(1);

        assertFalse(container.get(spawn).isLocked());
        assertEquals(List.of("failed spawn", "failed spawn", "failed spawn", "saved spawn", "load spawn"),
            store.order.subList(4, store.order.size()));
    }

    @Test
    void aReloadTriesTheSaveALockedWorldWaitsForAtOnce() throws Exception {
        store.failures.put("spawn", 2);
        final World spawn = server.getWorld("spawn");
        container.unload(spawn);
        untilAsked(1);
        container.load(spawn);
        final List<String> answers = new ArrayList<>();
        assertEquals(List.of("spawn"), container.retryLocked((world, reason) -> answers.add(world + " " + reason)));
        assertEquals(List.of(), answers);
        assertEquals(List.of("spawn"), container.retryLocked((world, reason) -> answers.add(world + " " + reason)));

        assertFalse(container.get(spawn).isLocked(), "without the clock moving on");
        assertEquals(List.of("spawn null", "spawn null"), answers);
        seconds(600);
        assertEquals(List.of("failed spawn", "failed spawn", "saved spawn", "load spawn"),
            store.order.subList(4, store.order.size()));
    }

    @Test
    void anUnloadSaveStillWaitingAtTheStopIsOneOfTheFinalSaves() throws Exception {
        store.failures.put("spawn", 2);
        edited("spawn");
        container.unload(server.getWorld("spawn"));
        untilAsked(1);
        assertNull(store.written.get("spawn"));
        container.saveAllBlocking(0, 30);
        assertEquals(1, store.written.get("spawn"));
    }

    @Test
    void anUnloadSaveThatNeverWorksIsNamedAsLostAtTheStop() throws Exception {
        store.failures.put("spawn", 1000);
        edited("spawn");
        container.unload(server.getWorld("spawn"));
        untilAsked(3);
        assertFalse(log.stream().anyMatch(line -> line.contains("are lost")), log.toString());
        container.saveAllBlocking(0, 30);
        assertEquals(1, log.stream().filter(line -> line.startsWith("SEVERE") && line.contains("spawn")
            && line.contains("are lost")).count(), log.toString());
        final int tries = store.order.size();
        seconds(600);
        assertEquals(tries, store.order.size(), "nothing is tried after the stop");
    }

    private RegionManager edited(final String world) {
        final RegionManager manager = container.get(server.getWorld(world));
        manager.addRegion(new ProtectedCuboidRegion("claim", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));
        return manager;
    }

    private List<String> lost() {
        return log.stream().filter(line -> line.contains("are lost")).toList();
    }

    @Test
    void onlyWorldsSomebodyEditedAreReportedAsLost() throws Exception {
        store.stored = _ -> {};
        container = new RegionContainerImpl(plugin, store, 200, 300);
        container.loadAll();
        for (final String name : List.of("world", "world_nether", "spawn", "hub")) {
            store.failures.put(name, 1000);
        }
        edited("world");
        final RegionManager emptied = edited("hub");
        emptied.removeRegion("claim");
        container.get(server.getWorld("world_nether")).getRegion(GlobalProtectedRegion.ID).getMembers()
            .addPlayer(new UUID(1, 1));
        container.saveAll();
        container.saveAllBlocking(0, 30);

        assertEquals(3, lost().size(), log.toString());
        assertFalse(log.toString().contains("spawn"), "nobody has ever edited it, so there is nothing to save");
    }

    @Test
    void aStoreThatStillHoldsTheRegionsLosesNothing() throws Exception {
        store.stored = manager -> manager.addRegion(new ProtectedCuboidRegion("claim", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));
        container = new RegionContainerImpl(plugin, store, 200);
        container.loadAll();
        store.failures.put("spawn", 1000);
        store.failures.put("hub", 1000);
        store.held.add("spawn");
        container.saveAllBlocking(0, 30);

        assertEquals(1, lost().size(), log.toString());
        assertTrue(lost().getFirst().contains("hub"), "it differs from what is stored, or nobody knows");
    }

    @Test
    void aStuckWorldNobodyEditedIsNotReportedAsLost() throws Exception {
        store.stored = _ -> {};
        container = new RegionContainerImpl(plugin, store, 200, 300);
        container.loadAll();
        store.stuck.put("world", new CountDownLatch(1));
        store.stuck.put("hub", new CountDownLatch(1));
        edited("hub");
        container.saveAllBlocking(0, 1);

        assertEquals(1, lost().size(), log.toString());
        assertTrue(lost().getFirst().contains("hub"), lost().getFirst());
    }

    @Test
    void aWorldLoadedAgainWhileItsSaveHangsStaysLockedUntilItIsThrough() throws Exception {
        final CountDownLatch hanging = new CountDownLatch(1);
        store.stuck.put("spawn", hanging);
        final World spawn = server.getWorld("spawn");
        edited("spawn");
        final Thread save = Thread.ofPlatform().daemon().start(() -> container.unload(spawn));
        for (int i = 0; i < 1000 && store.waiting.isEmpty(); i++) {
            Thread.sleep(5);
        }
        container.load(spawn);
        assertTrue(container.get(spawn).isLocked());
        seconds(15);

        assertTrue(container.get(spawn).isLocked());
        assertFalse(store.order.subList(4, store.order.size()).contains("load spawn"), "what is stored lacks the last edits");
        assertTrue(log.stream().anyMatch(line -> line.contains("World 'spawn' is LOCKED") && line.contains("last changes")
            && line.contains("not saved yet")), log.toString());

        hanging.countDown();
        save.join(10_000);
        assertFalse(container.get(spawn).isLocked());
        assertEquals(List.of("saved spawn", "load spawn"), store.order.subList(4, store.order.size()));
    }

    @Test
    void aStuckWorldEndsAtTheLimitAndOnlyItIsLost() throws Exception {
        edited("world");
        store.stuck.put("world", new CountDownLatch(1));
        final long start = System.nanoTime();
        container.saveAllBlocking(0, 1);
        final long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue(millis >= 900 && millis < 5000, millis + " ms");
        assertEquals(Map.of("world_nether", 1, "spawn", 1, "hub", 1), store.written);
        assertEquals(1, errors("world"));
        assertEquals(0, errors("spawn"));
        for (int i = 0; i < 200 && store.interrupted.isEmpty(); i++) {
            Thread.sleep(10);
        }
        assertEquals(Set.of("world"), store.interrupted);
    }

    @Test
    void nothingIsWrittenAfterTheLimit() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        store.stuck.put("world", release);
        final RegionManager manager = container.get(server.getWorld("world"));
        manager.uwgMarkUnsaved();
        container.saveAllBlocking(0, 1);
        release.countDown();
        container.saveAll();
        server.getScheduler().waitAsyncTasksFinished();
        Thread.sleep(200);
        assertNull(store.written.get("world"));
    }

    @Test
    void anInterruptedCallerStillSaves() {
        Thread.currentThread().interrupt();
        container.saveAllBlocking(0, 30);
        assertTrue(Thread.interrupted());
        assertEquals(4, store.written.size());
    }
}

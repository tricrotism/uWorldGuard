package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.storage.RegionStore;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The saves nothing comes after: they are tried twice, and they end even when the store does not.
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

        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) throws Exception {
            if (failures.merge(worldName, -1, Integer::sum) >= 0) {
                throw new IOException("connection lost");
            }
            final CountDownLatch latch = stuck.get(worldName);
            if (latch != null) {
                try {
                    latch.await();
                } catch (final InterruptedException e) {
                    interrupted.add(worldName);
                    throw e;
                }
            }
            written.merge(worldName, 1, Integer::sum);
        }
    }

    private final Store store = new Store();
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private ServerMock server;
    private RegionContainerImpl container;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        final Plugin plugin = MockBukkit.createMockPlugin("uWorldGuard");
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
        container = new RegionContainerImpl(plugin, store);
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
    void aFailedShutdownSaveIsTriedOnceMore() {
        store.failures.put("world", 1);
        store.failures.put("spawn", 2);
        container.saveAllBlocking(0, 30);

        assertEquals(1, store.written.get("world"));
        assertNull(store.written.get("spawn"));
        assertTrue(log.stream().anyMatch(line -> line.startsWith("SEVERE Failed to save regions for world spawn")));
    }

    @Test
    void aFailedUnloadSaveIsTriedOnceMore() {
        final WorldMock spawn = (WorldMock) server.getWorld("spawn");
        store.failures.put("spawn", 1);
        container.unload(spawn);
        server.getScheduler().waitAsyncTasksFinished();
        container.saveAllBlocking(10, 30);
        assertEquals(1, store.written.get("spawn"));
    }

    @Test
    void aStuckWorldEndsAtTheLimitAndOnlyItIsLost() throws Exception {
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

package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.InlineAsync;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * While a world's last save keeps failing, every load of that name waits for it. A match server unloads
 * and loads one name again and again, and each of those worlds must be free to go once it is unloaded.
 */
class WaitingLoadMemoryTest {

    private static final int CYCLES = 6;

    private static final class Match extends WorldMock {
        private final UUID id = UUID.randomUUID();

        Match() {
            setName("match");
        }

        @Override
        public UUID getUID() {
            return id == null ? new UUID(0, 0) : id;
        }
    }

    private volatile boolean broken;
    private ServerMock server;
    private RegionContainerImpl container;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        InlineAsync.install(server);
        container = new RegionContainerImpl(MockBukkit.createMockPlugin("uWorldGuard"), new RegionStore() {
            private ProtectedRegion saved;

            @Override
            public void load(final String worldName, final RegionManager manager) {
                if (saved != null) {
                    manager.addRegion(saved);
                }
            }

            @Override
            public void save(final String worldName, final RegionManager manager) throws IOException {
                if (broken) {
                    throw new IOException("the disk is full");
                }
                saved = manager.getRegion("arena");
            }
        });
        container.loadAll();
        server.getScheduler().performTicks(2);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private boolean hasArena(final WorldMock world) {
        final RegionManager manager = container.get(world);
        return manager != null && manager.hasRegion("arena");
    }

    private void cycle(final List<WeakReference<WorldMock>> gone) {
        final Match match = new Match();
        server.addWorld(match);
        container.load(match);
        server.getScheduler().performTicks(2);
        assertFalse(hasArena(match), "it waits for the save");
        server.removeWorld(match);
        container.unload(match);
        gone.add(new WeakReference<>(match));
    }

    private long stillThere(final List<WeakReference<WorldMock>> gone) throws InterruptedException {
        long left = CYCLES;
        for (int i = 0; i < 40 && left > 0; i++) {
            server.getPluginManager().clearEvents();
            System.gc();
            Thread.sleep(25);
            left = gone.stream().filter(world -> world.get() != null).count();
        }
        return left;
    }

    @Test
    void aWorldUnloadedWhileItWaitedForAFailingSaveIsLetGo() throws Exception {
        final Match first = new Match();
        server.addWorld(first);
        container.load(first);
        server.getScheduler().performTicks(2);
        final RegionManager manager = container.get(first);
        assertNotNull(manager);
        manager.addRegion(new ProtectedCuboidRegion("arena", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));
        broken = true;
        server.removeWorld(first);
        container.unload(first);

        final List<WeakReference<WorldMock>> gone = new ArrayList<>();
        for (int i = 0; i < CYCLES; i++) {
            cycle(gone);
        }
        assertEquals(0, stillThere(gone), "worlds kept in memory that nobody uses any more");

        final Match last = new Match();
        server.addWorld(last);
        container.load(last);
        broken = false;
        server.getScheduler().performTicks(20 * 400);
        assertTrue(hasArena(last), "the world that is still there gets its regions");
    }
}

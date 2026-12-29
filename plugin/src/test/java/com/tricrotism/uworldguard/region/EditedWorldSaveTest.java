package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * An edited world is always written. Only one nobody marked as edited leaves it to the store whether
 * there is anything to write.
 */
class EditedWorldSaveTest {

    private final List<String> calls = new CopyOnWriteArrayList<>();
    private ServerMock server;
    private WorldMock world;
    private RegionContainerImpl container;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        container = new RegionContainerImpl(MockBukkit.createMockPlugin("uWorldGuard"), new RegionStore() {
            @Override
            public void load(final String worldName, final RegionManager manager) {
                manager.addRegion(new ProtectedCuboidRegion("stored", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));
            }

            @Override
            public void save(final String worldName, final RegionManager manager) {
                calls.add("write");
            }

            @Override
            public void saveIfChanged(final String worldName, final RegionManager manager) {
                calls.add("if changed");
            }
        });
        container.loadAll();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private void edit() {
        final RegionManager manager = Objects.requireNonNull(container.get(world));
        Objects.requireNonNull(manager.getRegion(GlobalProtectedRegion.ID)).setPriority(1);
    }

    private interface Condition {
        boolean holds();
    }

    /**
     * Ticks until {@code condition} holds, as MockBukkit can return before an async task has ended.
     */
    private void until(final Condition condition) throws InterruptedException {
        for (int i = 0; i < 400 && !condition.holds(); i++) {
            server.getScheduler().performTicks(1);
            Thread.sleep(5);
        }
        assertTrue(condition.holds(), calls.toString());
    }

    @Test
    void theAutosaveWritesAnEditedWorldOnly() throws Exception {
        container.saveAll();
        edit();
        container.saveAll();
        until(() -> !calls.isEmpty());
        assertEquals("[write]", calls.toString());
    }

    @Test
    void anUnloadWritesAnEditedWorldAndLeavesOthersToTheStore() throws Exception {
        edit();
        container.unload(world);
        until(() -> calls.size() == 1);
        container.load(world);
        until(() -> !container.get(world).isLocked());
        container.unload(world);
        until(() -> calls.size() == 2);
        assertEquals("[write, if changed]", calls.toString());
    }

    @Test
    void theShutdownWritesAnEditedWorldAndLeavesOthersToTheStore() throws Exception {
        final WorldMock untouched = server.addSimpleWorld("untouched");
        container.load(untouched);
        until(() -> !container.get(untouched).isLocked());
        edit();
        container.saveAllBlocking(1, 30);

        assertEquals(List.of("if changed", "write"), calls.stream().sorted().toList());
    }
}

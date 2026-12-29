package com.tricrotism.uworldguard.service;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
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
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * chunk-unload in a world that is locked at first: the regions standing in hold nothing, and its own
 * decide once they have loaded.
 */
class LockedWorldTicketsTest {

    /**
     * MockBukkit leaves plugin chunk tickets unimplemented. Everything here happens in one chunk.
     */
    private static final class TicketWorld extends WorldMock {

        private boolean held;

        @Override
        public boolean addPluginChunkTicket(final int x, final int z, final Plugin plugin) {
            held = true;
            return true;
        }

        @Override
        public boolean removePluginChunkTicket(final int x, final int z, final Plugin plugin) {
            held = false;
            return true;
        }
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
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
                final ProtectedCuboidRegion spawn =
                    new ProtectedCuboidRegion("spawn", BlockVector3.at(0, 0, 0), BlockVector3.at(15, 255, 15));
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
        assertTrue(worlds[0].held);
        assertFalse(worlds[1].held, "a locked world holds nothing");

        damaged.set(false);
        assertEquals(List.of("world1"), container.retryLocked((_, _) -> {}));
        for (int i = 0; i < 1_000 && container.get(worlds[1]).isLocked(); i++) {
            server.getScheduler().performTicks(1);
            Thread.sleep(5);
        }
        assertFalse(container.get(worlds[1]).isLocked());
        server.getScheduler().performTicks(101);
        service.visit(player);

        assertTrue(worlds[0].held);
        assertTrue(worlds[1].held, "its own regions decide now");
    }
}

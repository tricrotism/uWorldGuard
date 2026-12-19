package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A piston in one region pushing into another. The point of interest is
 * {@code nonplayer-protection-domains}, which lets two regions agree to stop protecting each other
 * from machinery without either of them opening up to everything else.
 */
class PistonProtectionTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    private ServerMock server;
    private WorldMock world;
    private RegionContainerImpl container;
    private PistonListener listener;
    private ProtectedCuboidRegion redstoneRoom;
    private ProtectedCuboidRegion farm;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        container = new RegionContainerImpl(MockBukkit.createMockPlugin("uWorldGuard"), NO_STORE);
        container.loadAll();
        listener = new PistonListener(container);

        redstoneRoom = claim("redstone-room", 0, 15);
        farm = claim("farm", 16, 31);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private ProtectedCuboidRegion claim(final String id, final int minX, final int maxX) {
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        final ProtectedCuboidRegion region = new ProtectedCuboidRegion(id,
            BlockVector3.at(minX, 0, 0), BlockVector3.at(maxX, 255, 31));
        manager.addRegion(region);
        return region;
    }

    /**
     * A piston at x=14, inside the redstone room, pushing a block at x=16 that is inside the farm.
     */
    private boolean push() {
        final Block piston = world.getBlockAt(14, 64, 10);
        piston.setType(Material.PISTON);
        final Block moved = world.getBlockAt(16, 64, 10);
        moved.setType(Material.STONE);

        final BlockPistonExtendEvent event =
            new BlockPistonExtendEvent(piston, List.of(moved), BlockFace.EAST);
        listener.onExtend(event);
        return !event.isCancelled();
    }

    @Test
    void aPistonCannotReachIntoARegionItDoesNotStandIn() {
        assertFalse(push(), "the border holds with no flag set, as in WorldGuard");
    }

    @Test
    void aRegionThatAllowsPistonsIsOpenToItsNeighbour() {
        farm.setFlag(Flags.PISTONS, State.ALLOW);

        assertTrue(push());
    }

    @Test
    void aSharedDomainOpensAnUnflaggedBorder() {
        farm.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("wheat"));
        redstoneRoom.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("wheat"));

        assertTrue(push());
    }

    @Test
    void aPistonMovesBlocksInsideItsOwnRegion() {
        final Block piston = world.getBlockAt(4, 64, 10);
        piston.setType(Material.PISTON);
        final BlockPistonExtendEvent event =
            new BlockPistonExtendEvent(piston, List.of(world.getBlockAt(5, 64, 10)), BlockFace.EAST);

        listener.onExtend(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void aPistonCannotReachIntoARegionThatDeniesPistons() {
        farm.setFlag(Flags.PISTONS, State.DENY);

        assertFalse(push());
    }

    @Test
    void aSharedDomainLetsThePistonThrough() {
        farm.setFlag(Flags.PISTONS, State.DENY);
        farm.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("wheat"));
        redstoneRoom.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("wheat"));

        assertTrue(push());
    }

    @Test
    void aDomainOnlyOneSideNamesChangesNothing() {
        farm.setFlag(Flags.PISTONS, State.DENY);
        redstoneRoom.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("wheat"));

        assertFalse(push(), "the farm never agreed to it");
    }

    @Test
    void domainsThatDoNotMatchChangeNothing() {
        farm.setFlag(Flags.PISTONS, State.DENY);
        farm.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("wheat"));
        redstoneRoom.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("pumpkins"));

        assertFalse(push());
    }

    /**
     * A sticky piston at x=39 facing east, outside every region, pulls a block from x=41 (also
     * outside) into x=40, which a one-block wall claim covers.
     */
    @Test
    void aRetractCannotPullABlockIntoAClaim() {
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        manager.addRegion(new ProtectedCuboidRegion("wall",
            BlockVector3.at(40, 0, 0), BlockVector3.at(40, 255, 31)));
        final Block piston = world.getBlockAt(39, 64, 10);
        piston.setType(Material.STICKY_PISTON);
        final Directional data = (Directional) piston.getBlockData();
        data.setFacing(BlockFace.EAST);
        piston.setBlockData(data);
        final Block pulled = world.getBlockAt(41, 64, 10);
        pulled.setType(Material.STONE);

        final BlockPistonRetractEvent event =
            new BlockPistonRetractEvent(piston, List.of(pulled), BlockFace.WEST);
        listener.onRetract(event);

        assertTrue(event.isCancelled(), "the pulled block would land inside the wall");
    }

    @Test
    void aRetractOutsideEveryClaimStillWorks() {
        final Block piston = world.getBlockAt(100, 64, 10);
        piston.setType(Material.STICKY_PISTON);
        final Directional data = (Directional) piston.getBlockData();
        data.setFacing(BlockFace.EAST);
        piston.setBlockData(data);

        final BlockPistonRetractEvent event = new BlockPistonRetractEvent(
            piston, List.of(world.getBlockAt(102, 64, 10)), BlockFace.WEST);
        listener.onRetract(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void aDomainDoesNotOpenThePistonsOwnRegion() {
        redstoneRoom.setFlag(Flags.PISTONS, State.DENY);
        redstoneRoom.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("wheat"));
        farm.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("wheat"));

        assertFalse(push(), "a region that bans pistons bans its own");
    }
}

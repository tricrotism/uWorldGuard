package com.tricrotism.uworldguard.integration;

import com.tricrotism.uworldguard.integration.CanvasTeleportsTest.PortalAfter;
import com.tricrotism.uworldguard.integration.CanvasTeleportsTest.PortalBefore;
import io.papermc.paper.entity.TeleportFlag;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PigMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/**
 * On Canvas a trip through a nether portal ends on bare ground when the portal on the other side is
 * refused, as in a locked world. Whoever arrives like that is brought back, as Paper keeps them.
 */
class StrandedTripsTest {

    private ServerMock server;
    private WorldMock world;
    private WorldMock nether;
    private WorldMock end;
    private PlayerMock player;
    private @Nullable Location sentTo;
    private List<TeleportFlag> flags = List.of();
    private @Nullable World told;
    private boolean refusing = true;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        nether = server.addSimpleWorld("world_nether");
        nether.setEnvironment(World.Environment.NETHER);
        end = server.addSimpleWorld("world_the_end");
        end.setEnvironment(World.Environment.THE_END);
        StrandedTrips.register(MockBukkit.createMockPlugin("uWorldGuard"), new StrandedTrips.Rule() {
            @Override
            public boolean mayRefuse(final World to) {
                return refusing;
            }

            @Override
            public boolean refusesAt(final Location arrival) {
                return arrival.getBlockX() < 100;
            }

            @Override
            public void tell(final Player each, final World refused) {
                told = refused;
            }
        }, PortalBefore.class.getName(), PortalAfter.class.getName());
        player = new PlayerMock(server, "Traveller") {
            @Override
            public CompletableFuture<Boolean> teleportAsync(final Location location, final TeleportCause cause,
                                                            final TeleportFlag... with) {
                sentTo = location;
                flags = List.of(with);
                return CompletableFuture.completedFuture(true);
            }
        };
        server.addPlayer(player);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private void travel(final Entity traveller, final World from, final World to, final int x) {
        ((org.mockbukkit.mockbukkit.entity.EntityMock) traveller).setLocation(new Location(from, 200.5, 64, 5.5));
        server.getPluginManager().callEvent(new PortalBefore(traveller, from, to));
        ((org.mockbukkit.mockbukkit.entity.EntityMock) traveller).setLocation(new Location(to, x + 0.5, 64, 5.5));
        server.getPluginManager().callEvent(new PortalAfter(traveller));
    }

    @Test
    void aPlayerWithoutAPortalAroundThemIsBroughtBackAndTold() {
        travel(player, world, nether, 25);

        assertNotNull(sentTo);
        assertEquals(world, sentTo.getWorld());
        assertEquals(200, sentTo.getBlockX());
        assertEquals(nether, told);
    }

    @Test
    void theWayBackIsTheSame() {
        travel(player, nether, world, 25);

        assertNotNull(sentTo);
        assertEquals(nether, sentTo.getWorld());
    }

    @Test
    void aPortalThatIsAlreadyThereLetsThemStay() {
        nether.getBlockAt(26, 65, 5).setType(Material.NETHER_PORTAL);
        travel(player, world, nether, 25);

        assertNull(sentTo);
    }

    @Test
    void nobodyIsBroughtBackWherePortalsMayBeBuilt() {
        travel(player, world, nether, 150);
        assertNull(sentTo);

        refusing = false;
        travel(player, world, nether, 25);
        assertNull(sentTo);
    }

    /**
     * The platform in the End is built without asking anybody, and an end portal needs no partner.
     */
    @Test
    void theEndNeedsNoPortal() {
        travel(player, world, end, 25);
        travel(player, end, world, 25);

        assertNull(sentTo);
    }

    @Test
    void aMountComesBackWithItsRider() {
        final PigMock pig = new PigMock(server, UUID.randomUUID()) {
            @Override
            public CompletableFuture<Boolean> teleportAsync(final Location location, final TeleportCause cause,
                                                            final TeleportFlag... with) {
                sentTo = location;
                flags = List.of(with);
                return CompletableFuture.completedFuture(true);
            }
        };
        pig.setLocation(new Location(world, 200.5, 64, 5.5));
        player.setLocation(new Location(world, 200.5, 64, 5.5));
        assertTrue(pig.addPassenger(player));
        travel(pig, world, nether, 25);

        assertNotNull(sentTo);
        assertEquals(List.of(TeleportFlag.EntityState.RETAIN_PASSENGERS), flags);
        assertEquals(nether, told, "the rider is told");
    }

    @Test
    void anArrivalNobodySawLeaveIsLeftAlone() {
        player.setLocation(new Location(nether, 25.5, 64, 5.5));
        server.getPluginManager().callEvent(new PortalAfter(player));

        assertNull(sentTo);
    }
}

package com.tricrotism.uworldguard.listeners;

import org.bukkit.Location;
import org.bukkit.entity.Pig;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Only the login of a player who was riding, and only to a place away from there, loads the land their
 * mount was stored on.
 */
class LoginMountChunksTest {

    private final List<String> asked = new ArrayList<>();
    private WorldMock world;
    private WorldMock lobby;
    private PlayerMock player;
    private Pig pig;
    private LoginMountChunks chunks;

    @BeforeEach
    void setUp() {
        final ServerMock server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        lobby = new WorldMock() {
            @Override
            public void getChunksAtAsync(final int minX, final int minZ, final int maxX, final int maxZ,
                                         final boolean urgent, final Runnable done) {
                asked.add(minX + "," + minZ + " to " + maxX + "," + maxZ);
            }
        };
        lobby.setName("lobby");
        server.addWorld(lobby);
        player = server.addPlayer();
        player.setLocation(new Location(world, 17, 64, 40));
        pig = world.spawn(player.getLocation(), Pig.class);
        chunks = new LoginMountChunks(MockBukkit.createMockPlugin("uWorldGuard"));
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void aRiderWhoLogsInToAnotherWorldWaitsForTheLandTheirMountIsPutOn() {
        chunks.onMounted(new EntityMountEvent(player, pig));

        assertFalse(chunks.load(player, new Location(lobby, 500, 64, 500)).isDone());
        assertEquals(List.of("0,2 to 1,2"), asked, "a mount stands up to two blocks from its rider");
    }

    @Test
    void aRiderWhoLogsInWhereTheyWereLoadsNothing() {
        chunks.onMounted(new EntityMountEvent(player, pig));

        assertTrue(chunks.load(player, new Location(world, 18, 64, 41)).isDone());
    }

    @Test
    void aPlayerWhoWasNotRidingLoadsNothing() {
        assertTrue(chunks.load(player, new Location(lobby, 500, 64, 500)).isDone());

        chunks.onMounted(new EntityMountEvent(player, pig));
        chunks.onDismount(new EntityDismountEvent(player, pig));

        assertTrue(chunks.load(player, new Location(lobby, 500, 64, 500)).isDone());
        assertTrue(asked.isEmpty());
    }
}

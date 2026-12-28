package com.tricrotism.uworldguard.service;

import org.bukkit.scoreboard.Team;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A nametag or tab plugin taking a collision-disabled player into its own team does not end
 * {@code disable-collision} for them (issue #8).
 */
class CollisionServiceTest {

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void anEntryAnotherPluginTookIsPutBack() {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        final PlayerMock player = server.addPlayer();
        final CollisionService collision = new CollisionService(plugin);

        collision.set(player, true);
        server.getScheduler().performTicks(1);
        final Team team = server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nocollision");
        assertNotNull(team);
        assertTrue(team.hasEntry(player.getName()));

        team.removeEntry(player.getName());
        server.getScheduler().performTicks(40);

        assertTrue(team.hasEntry(player.getName()), "the resync re-adds the player");
    }

    /**
     * The server throws on a bulk removal that names a player outside the team.
     */
    @Test
    void aCrowdLeavingWithAPlayerAnotherPluginTookIsRemovedTogether() {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        final PlayerMock taken = server.addPlayer();
        final PlayerMock other = server.addPlayer();
        final CollisionService collision = new CollisionService(plugin);
        collision.set(taken, true);
        collision.set(other, true);
        server.getScheduler().performTicks(1);
        final Team team = server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nocollision");
        assertNotNull(team);
        assertEquals(2, team.getEntries().size());

        team.removeEntry(taken.getName());
        collision.set(taken, false);
        collision.set(other, false);
        server.getScheduler().performTicks(1);

        assertTrue(team.getEntries().isEmpty());
    }

    @Test
    void enteringAndLeavingInOneTickNeverTouchesTheTeam() {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        final PlayerMock player = server.addPlayer();
        final CollisionService collision = new CollisionService(plugin);

        collision.set(player, true);
        collision.set(player, false);
        server.getScheduler().performTicks(1);

        assertNull(server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nocollision"));
    }
}

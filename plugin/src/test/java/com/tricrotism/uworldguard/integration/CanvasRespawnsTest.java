package com.tricrotism.uworldguard.integration;

import com.tricrotism.uworldguard.config.EventGate;
import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.listeners.DeathListener;
import com.tricrotism.uworldguard.listeners.MovementListener;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.service.*;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.text.ChatTags;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.util.BlockVector3;
import io.papermc.paper.event.player.AbstractRespawnEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent.RespawnReason;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Canvas fires only its own two respawn events, never {@code PlayerRespawnEvent}: one while the player is
 * out of the world, with the place still open, and one once they stand there. Stand-ins shaped like
 * them drive the bridge.
 */
class CanvasRespawnsTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    /**
     * Shaped like {@code io.canvasmc.canvas.event.PlayerRespawnAsyncEvent}.
     */
    public static final class Respawning extends AbstractRespawnEvent {
        private static final HandlerList HANDLERS = new HandlerList();

        public Respawning(final Player player, final Location to) {
            super(player, to, false, false, false, RespawnReason.DEATH);
        }

        public void setRespawnLocation(final Location location) {
            respawnLocation = location.clone();
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    /**
     * Shaped like {@code io.canvasmc.canvas.event.PlayerPostRespawnAsyncEvent}, which names the place
     * the server had picked, not the one a plugin changed it to.
     */
    public static final class Respawned extends AbstractRespawnEvent {
        private static final HandlerList HANDLERS = new HandlerList();

        public Respawned(final Player player, final Location to) {
            super(player, to, false, false, false, RespawnReason.DEATH);
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    private ServerMock server;
    private WorldMock world;
    private WorldMock other;
    private PlayerMock player;
    private ProtectedCuboidRegion arena;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("world");
        other = server.addSimpleWorld("other");
        final File dataFolder = plugin.getDataFolder();
        assertTrue(dataFolder.exists() || dataFolder.mkdirs());
        Files.writeString(new File(dataFolder, "messages.yml").toPath(),
            "cooldown-seconds: 0\nmessages:\n  no-permission: \"<red>No.\"\n", StandardCharsets.UTF_8);
        final RegionContainerImpl container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        final RegionQuery query = container.createQuery();
        final MessageService messages = new MessageService(plugin);
        final MovementListener movement = new MovementListener(plugin, query, messages, new CollisionService(plugin),
            new ChamberedPearlTracker(plugin), new ChatTags(), new PendingRestores(plugin),
            new PlayerTickService(plugin, container, query, new ChunkUnloadService(plugin, container)),
            new Settings());
        server.getPluginManager().registerEvents(movement, plugin);
        assertTrue(CanvasRespawns.register(plugin, new DeathListener(query, messages), movement,
            Respawning.class.getName(), Respawned.class.getName()));

        arena = new ProtectedCuboidRegion("arena", BlockVector3.at(0, 0, 0), BlockVector3.at(32, 255, 32));
        manager.addRegion(arena);
        player = server.addPlayer();
        player.setLocation(at(world, 100));
    }

    @AfterEach
    void tearDown() {
        EventGate.load(new YamlConfiguration(), Logger.getAnonymousLogger());
        MockBukkit.unmock();
    }

    private static Location at(final WorldMock world, final int x) {
        return new Location(world, x + 0.5, 64, 10.5);
    }

    private void enterArena() {
        assertTrue(player.teleport(at(world, 10)));
        server.getScheduler().performTicks(2);
    }

    private Location respawning(final Location picked) {
        final Respawning event = new Respawning(player, picked);
        server.getPluginManager().callEvent(event);
        return event.getRespawnLocation();
    }

    private void respawned(final Location picked, final Location at) {
        player.setLocation(at);
        server.getPluginManager().callEvent(new Respawned(player, picked));
    }

    @Test
    void theGameModeOfTheRegionTheyDiedInEndsAtTheRespawn() {
        player.setGameMode(GameMode.SURVIVAL);
        arena.setFlag(Flags.GAME_MODE, "creative");
        enterArena();
        assertEquals(GameMode.CREATIVE, player.getGameMode());

        respawned(respawning(at(world, 100)), at(world, 100));
        server.getScheduler().performTicks(2);

        assertEquals(GameMode.SURVIVAL, player.getGameMode());
    }

    @Test
    void flightOfTheRegionTheyDiedInEndsInAnotherWorldToo() {
        player.setGameMode(GameMode.SURVIVAL);
        player.setAllowFlight(false);
        arena.setFlag(Flags.FLY, true);
        enterArena();
        assertTrue(player.getAllowFlight());

        respawned(respawning(at(other, 10)), at(other, 10));
        server.getScheduler().performTicks(2);

        assertFalse(player.getAllowFlight());
    }

    @Test
    void nothingIsDoneToThePlayerWhileTheyAreOutOfTheWorld() {
        player.setGameMode(GameMode.SURVIVAL);
        arena.setFlag(Flags.GAME_MODE, "creative");
        enterArena();

        respawning(at(world, 100));
        server.getScheduler().performTicks(5);

        assertEquals(GameMode.CREATIVE, player.getGameMode());
    }

    @Test
    void theRespawnLocationFlagMovesTheRespawn() {
        arena.setFlag(Flags.RESPAWN_LOCATION, "world,300.5,70,300.5");
        enterArena();

        assertEquals(new Location(world, 300.5, 70, 300.5), respawning(at(world, 100)));
    }

    @Test
    void aRespawnWithoutTheFlagStaysWhereTheServerPutIt() {
        enterArena();

        assertEquals(at(world, 100), respawning(at(world, 100)));
    }

    @Test
    void theRegionTheyComeBackInGreetsThem() {
        arena.setFlag(Flags.GREETING, "Welcome back");

        respawned(respawning(at(world, 100)), at(world, 10));
        server.getScheduler().performTicks(2);

        final Component greeting = player.nextComponentMessage();
        assertNotNull(greeting, "where the player stands counts, not the place the server had picked");
        assertEquals("Welcome back", PlainTextComponentSerializer.plainText().serialize(greeting));
        assertNull(player.nextComponentMessage());
    }

    @Test
    void aSecondDeathBeforeTheFirstRespawnSettledStillEndsTheGameMode() {
        player.setGameMode(GameMode.SURVIVAL);
        arena.setFlag(Flags.GAME_MODE, "creative");
        enterArena();

        respawned(respawning(at(world, 100)), at(world, 100));
        respawned(respawning(at(world, 101)), at(world, 101));
        server.getScheduler().performTicks(2);
        assertEquals(GameMode.SURVIVAL, player.getGameMode());

        enterArena();
        respawned(respawning(at(world, 100)), at(world, 100));
        server.getScheduler().performTicks(2);
        assertEquals(GameMode.SURVIVAL, player.getGameMode());
    }

    @Test
    void aPlayerWhoLeftInBetweenIsForgotten() {
        arena.setFlag(Flags.GREETING, "Welcome back");
        respawning(at(world, 100));
        server.getPluginManager().callEvent(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));

        respawned(at(world, 100), at(world, 10));
        server.getScheduler().performTicks(2);

        assertNull(player.nextComponentMessage());
    }

    @Test
    void aWorldThatSwitchesRespawnEventsOffIsLeftAlone() throws Exception {
        arena.setFlag(Flags.RESPAWN_LOCATION, "world,300.5,70,300.5");
        enterArena();
        final YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("worlds:\n  world:\n    events:\n      disabled: [PlayerRespawnEvent]\n");
        EventGate.load(config, Logger.getAnonymousLogger());

        assertEquals(at(world, 100), respawning(at(world, 100)));
    }

    @Test
    void aServerWithoutTheEventsIsNotCanvas() {
        assertFalse(CanvasRespawns.register(MockBukkit.createMockPlugin("other"), null, null, "no.such.Event", "no.such.Event"));
    }
}

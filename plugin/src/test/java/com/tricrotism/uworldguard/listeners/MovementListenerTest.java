package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.service.*;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.text.ChatTags;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.util.BlockVector3;
import io.papermc.paper.entity.TeleportFlag;
import io.papermc.paper.event.entity.EntityMoveEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Pig;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.RegisteredListener;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Movement does only the work that changes something: riding a boat or a player leaves the server-wide
 * {@link EntityMoveEvent} unheard, a speed region matching the player's speed owes no restore, and a
 * reload that keeps the movement settings leaves the polls running.
 */
class MovementListenerTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    private ServerMock server;
    private PluginMock plugin;
    private WorldMock world;
    private RegionContainerImpl container;
    private RegionManager manager;
    private PendingRestores restores;
    private PlayerMock player;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("world");

        final File dataFolder = plugin.getDataFolder();
        assertTrue(dataFolder.exists() || dataFolder.mkdirs());
        Files.writeString(new File(dataFolder, "messages.yml").toPath(),
            "cooldown-seconds: 0\nmessages:\n  entry-denied: \"<red>You may not enter.\"\n"
                + "  bypass-auto: \"Bypass on.\"\n",
            StandardCharsets.UTF_8);

        container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        manager = container.get(world);
        assertNotNull(manager);
        restores = new PendingRestores(plugin);

        player = server.addPlayer();
        player.setLocation(new Location(world, 100.5, 64, 100.5));
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private MovementListener listener(final Settings settings) {
        return new MovementListener(plugin, container.createQuery(), new MessageService(plugin),
            new CollisionService(plugin), new ChamberedPearlTracker(plugin), new ChatTags(), restores,
            new PlayerTickService(plugin, container, container.createQuery(),
                new ChunkUnloadService(plugin, container)), settings);
    }

    private void register() {
        server.getPluginManager().registerEvents(listener(new Settings()), plugin);
    }

    private ProtectedCuboidRegion spawn() {
        final ProtectedCuboidRegion region = new ProtectedCuboidRegion("spawn",
            BlockVector3.at(0, 0, 0), BlockVector3.at(32, 255, 32));
        manager.addRegion(region);
        return region;
    }

    private boolean hearsEntityMoves() {
        for (final RegisteredListener registration : EntityMoveEvent.getHandlerList().getRegisteredListeners()) {
            if (registration.getPlugin() == plugin) {
                return true;
            }
        }
        return false;
    }

    @Test
    void ridingABoatLeavesEntityMoveEventUnheard() {
        register();
        final Boat boat = world.spawn(player.getLocation(), Boat.class);

        assertTrue(boat.addPassenger(player));
        server.getScheduler().performTicks(1);

        assertFalse(hearsEntityMoves(), "a boat never fires EntityMoveEvent");
    }

    @Test
    void ridingAPigListensForEntityMoveEvent() {
        register();
        final Pig pig = world.spawn(player.getLocation(), Pig.class);

        assertTrue(pig.addPassenger(player));
        server.getScheduler().performTicks(1);

        assertTrue(hearsEntityMoves());
    }

    @Test
    void ridingAPlayerLeavesEntityMoveEventUnheard() {
        register();
        final PlayerMock carrier = server.addPlayer();

        assertTrue(carrier.addPassenger(player));
        server.getScheduler().performTicks(1);

        assertFalse(hearsEntityMoves(), "a player fires PlayerMoveEvent, never EntityMoveEvent");
    }

    @Test
    void aSpeedRegionMatchingThePlayersSpeedOwesNothing() {
        final ProtectedCuboidRegion spawn = spawn();
        spawn.setFlag(Flags.WALK_SPEED, (double) player.getWalkSpeed());
        spawn.setFlag(Flags.FLY_SPEED, (double) player.getFlySpeed());
        register();

        assertTrue(player.teleport(new Location(world, 10.5, 64, 10.5)));
        server.getScheduler().performTicks(2);

        assertTrue(restores.outstanding().isEmpty(), "nothing was overridden, so nothing is owed");
    }

    @Test
    void aBypassingPlayerKeepsFlightInANoFlyRegion() {
        spawn().setFlag(Flags.FLY, false);
        player.setAllowFlight(true);
        player.addAttachment(plugin, Bypass.NODE, true);
        assertTrue(Bypass.toggle(player));
        register();

        try {
            assertTrue(player.teleport(new Location(world, 10.5, 64, 10.5)));
            server.getScheduler().performTicks(2);

            assertTrue(player.getAllowFlight(), "fly is a region restriction, so bypass lifts it");
        } finally {
            Bypass.clear(player.getUniqueId());
        }
    }

    /**
     * MockBukkit has no {@code teleportAsync}, and a test that reaches it is skipped, not failed.
     */
    private static final class AsyncTeleportPlayer extends PlayerMock {

        private AsyncTeleportPlayer(final ServerMock server) {
            super(server, "joiner", UUID.randomUUID());
        }

        @Override
        public CompletableFuture<Boolean> teleportAsync(
            final Location target, final PlayerTeleportEvent.TeleportCause cause, final TeleportFlag... flags
        ) {
            setLocation(target);
            return CompletableFuture.completedFuture(true);
        }
    }

    private double xAfterJoiningInAJoinLocationRegion(final MovementListener movement, final PlayerMock joiner) {
        joiner.setLocation(new Location(world, 10.5, 64, 10.5));
        final PlayerJoinEvent join = new PlayerJoinEvent(joiner, Component.empty());
        try {
            movement.onJoinAutoBypass(join);
            movement.onJoin(join);
            server.getScheduler().performTicks(2);
            return joiner.getLocation().getX();
        } finally {
            Bypass.clear(joiner.getUniqueId());
        }
    }

    @Test
    void joinLocationSkipsAutoBypassOnlyWhenTheSettingIsOn() {
        spawn().setFlag(Flags.JOIN_LOCATION, "world,200.5,64,200.5");
        final MovementListener movement = listener(new Settings());
        final YamlConfiguration config = new YamlConfiguration();
        config.set("regions.bypass-join-location", true);
        final Settings skipping = new Settings();
        skipping.load(config);

        final PlayerMock joiner = new AsyncTeleportPlayer(server);
        server.addPlayer(joiner);
        joiner.addAttachment(plugin, Bypass.NODE, true);
        final PermissionAttachment auto = joiner.addAttachment(plugin, Bypass.AUTO_NODE, true);
        assertEquals(200.5, xAfterJoiningInAJoinLocationRegion(movement, joiner), "off by default");

        movement.applySettings(skipping);
        assertEquals(10.5, xAfterJoiningInAJoinLocationRegion(movement, joiner), "a reload turns it on");

        auto.setPermission(Bypass.AUTO_NODE, false);
        assertEquals(200.5, xAfterJoiningInAJoinLocationRegion(movement, joiner), "nobody else is skipped");
    }

    @Test
    void togglingBypassInsideANoFlyRegionAppliesWithoutMoving() {
        spawn().setFlag(Flags.FLY, false);
        player.setAllowFlight(true);
        player.addAttachment(plugin, Bypass.NODE, true);
        final MovementListener movement = listener(new Settings());
        server.getPluginManager().registerEvents(movement, plugin);
        assertTrue(player.teleport(new Location(world, 10.5, 64, 10.5)));
        server.getScheduler().performTicks(2);
        assertFalse(player.getAllowFlight(), "the region takes flight away on entry");

        try {
            assertTrue(Bypass.toggle(player));
            movement.refresh(player);
            server.getScheduler().performTicks(1);
            assertTrue(player.getAllowFlight(), "arming bypass hands flight back in place");

            assertFalse(Bypass.toggle(player));
            movement.refresh(player);
            server.getScheduler().performTicks(1);
            assertFalse(player.getAllowFlight(), "disarming it takes flight away again in place");
        } finally {
            Bypass.clear(player.getUniqueId());
        }
    }

    @Test
    void joiningWithTheAutoNodeArmsBypass() {
        player.addAttachment(plugin, Bypass.NODE, true);
        player.addAttachment(plugin, Bypass.AUTO_NODE, true);
        final AtomicBoolean armedForOthers = new AtomicBoolean();
        server.getPluginManager().registerEvent(PlayerJoinEvent.class, new Listener() {}, EventPriority.LOW,
            (_, _) -> armedForOthers.set(Bypass.has(player)), plugin);
        register();

        try {
            server.getPluginManager().callEvent(new PlayerJoinEvent(player, Component.empty()));
            assertTrue(Bypass.has(player));
            assertTrue(armedForOthers.get(), "armed before other join handlers run");
            assertEquals(Component.text("Bypass on."), player.nextComponentMessage());

            assertFalse(Bypass.toggle(player), "the command still turns an automatic bypass off");
            assertFalse(Bypass.has(player));
        } finally {
            Bypass.clear(player.getUniqueId());
        }
    }

    @Test
    void joiningWithOnlyOneOfTheNodesLeavesBypassOff() {
        final PermissionAttachment held = player.addAttachment(plugin, Bypass.NODE, true);
        register();

        try {
            server.getPluginManager().callEvent(new PlayerJoinEvent(player, Component.empty()));
            assertFalse(Bypass.has(player), "without the auto node, bypass waits for the command");

            held.setPermission(Bypass.NODE, false);
            held.setPermission(Bypass.AUTO_NODE, true);
            server.getPluginManager().callEvent(new PlayerJoinEvent(player, Component.empty()));
            held.setPermission(Bypass.NODE, true);
            assertFalse(Bypass.has(player), "the auto node alone arms nothing to be unlocked later");
            assertNull(player.nextComponentMessage());
        } finally {
            Bypass.clear(player.getUniqueId());
        }
    }

    @Test
    void aBypassingPlayerLeavingARegionRunsNoExitCommand() {
        final AtomicInteger runs = new AtomicInteger();
        server.getCommandMap().register("test", new Command("probe") {
            @Override
            public boolean execute(final CommandSender sender, final String label, final String[] args) {
                runs.incrementAndGet();
                return true;
            }
        });
        final ProtectedCuboidRegion spawn = spawn();
        spawn.setFlag(Flags.COMMAND_ON_EXIT, "probe");
        spawn.setFlag(Flags.CONSOLE_COMMAND_ON_EXIT, "probe");
        player.addAttachment(plugin, Bypass.NODE, true);
        register();
        assertTrue(player.teleport(new Location(world, 10.5, 64, 10.5)));
        server.getScheduler().performTicks(2);

        assertTrue(player.teleport(new Location(world, 100.5, 64, 100.5)));
        server.getScheduler().performTicks(2);
        assertEquals(2, runs.get(), "an ordinary player runs both exit commands");
        assertTrue(player.teleport(new Location(world, 10.5, 64, 10.5)));
        server.getScheduler().performTicks(2);

        try {
            assertTrue(Bypass.toggle(player));
            assertTrue(player.teleport(new Location(world, 100.5, 64, 100.5)));
            server.getScheduler().performTicks(2);

            assertEquals(2, runs.get(), "bypass skips both exit commands");
        } finally {
            Bypass.clear(player.getUniqueId());
        }
    }

    @Test
    void aCrossingReachesStaffOnlyOnceTheyHoldTheNotifyPermission() throws Exception {
        Files.writeString(new File(plugin.getDataFolder(), "messages.yml").toPath(),
            "cooldown-seconds: 0\nmessages:\n  notify-enter: \"<gray><player> entered <region>\"\n",
            StandardCharsets.UTF_8);
        spawn().setFlag(Flags.NOTIFY_ENTER, true);
        final PlayerTickService ticks = new PlayerTickService(plugin, container, container.createQuery(),
            new ChunkUnloadService(plugin, container));
        final MovementListener movement = new MovementListener(plugin, container.createQuery(),
            new MessageService(plugin), new CollisionService(plugin), new ChamberedPearlTracker(plugin),
            new ChatTags(), restores, ticks, new Settings());
        server.getPluginManager().registerEvents(ticks, plugin);
        movement.start();
        final PlayerMock staff = server.addPlayer();
        final Location outside = new Location(world, 100.5, 64, 100.5);
        final Location inside = new Location(world, 10.5, 64, 10.5);
        server.getScheduler().performTicks(20);

        movement.onMove(new PlayerMoveEvent(player, outside, inside));
        server.getScheduler().performTicks(1);
        assertNull(staff.nextComponentMessage(), "no permission, no announcement");

        staff.addAttachment(plugin, PlayerTickService.NOTIFY_PERMISSION, true);
        server.getScheduler().performTicks(20);
        movement.onMove(new PlayerMoveEvent(player, inside, outside));
        movement.onMove(new PlayerMoveEvent(player, outside, inside));
        server.getScheduler().performTicks(1);
        assertNotNull(staff.nextComponentMessage(), "staff hear the crossing within a second of holding it");
        assertNull(player.nextComponentMessage(), "the mover is not staff");
    }

    @Test
    void aFullRegionRefusesEntryAndOneTheWorldCannotFillDoesNot() {
        final ProtectedCuboidRegion region = spawn();
        final MovementListener movement = listener(new Settings());
        final PlayerMock inside = server.addPlayer();
        inside.setLocation(new Location(world, 5.5, 64, 5.5));
        final Location from = new Location(world, 100.5, 64, 100.5);
        final Location to = new Location(world, 10.5, 64, 10.5);

        region.setFlag(Flags.PLAYER_COUNT_LIMIT, 1);
        final PlayerMoveEvent full = new PlayerMoveEvent(player, from, to);
        movement.onMove(full);
        assertTrue(full.isCancelled(), "one inside a limit of one is full");

        region.setFlag(Flags.PLAYER_COUNT_LIMIT, 2);
        final PlayerMoveEvent room = new PlayerMoveEvent(player, from, to);
        movement.onMove(room);
        assertFalse(room.isCancelled(), "one inside a limit of two has room");

        region.setFlag(Flags.PLAYER_COUNT_LIMIT, 5);
        final PlayerMoveEvent spare = new PlayerMoveEvent(player, from, to);
        movement.onMove(spare);
        assertFalse(spare.isCancelled(), "two players in the world cannot fill five");
    }

    @Test
    void respawningOutOfAnExitDenyRegionInTaskModeIsNotSentBack() throws Exception {
        Files.writeString(new File(plugin.getDataFolder(), "messages.yml").toPath(),
            "cooldown-seconds: 0\nmessages:\n  exit-denied: \"<red>You may not leave.\"\n",
            StandardCharsets.UTF_8);
        spawn().setFlag(Flags.EXIT, State.DENY);
        world.setSpawnLocation(100, 64, 100);
        final YamlConfiguration config = new YamlConfiguration();
        config.set("movement.mode", "TASK");
        final Settings settings = new Settings();
        settings.load(config);
        final MovementListener movement = listener(settings);
        server.getPluginManager().registerEvents(movement, plugin);
        player.setLocation(new Location(world, 10.5, 64, 10.5));
        movement.start();
        server.getScheduler().performTicks(settings.movementTaskTicks());

        player.respawn();
        server.getScheduler().performTicks(40);

        assertNull(player.nextComponentMessage(), "the respawn is not judged as walking out");
        assertEquals(100, player.getLocation().getBlockX(), "the player stays at the respawn point");
    }

    private ProtectedCuboidRegion townWithVault(final PlayerMock townMember, final PlayerMock vaultMember) {
        final ProtectedCuboidRegion town = new ProtectedCuboidRegion("town",
            BlockVector3.at(0, 0, 0), BlockVector3.at(64, 255, 64));
        town.getMembers().addPlayer(townMember.getUniqueId());
        manager.addRegion(town);
        final ProtectedCuboidRegion vault = new ProtectedCuboidRegion("vault",
            BlockVector3.at(0, 0, 0), BlockVector3.at(16, 255, 16));
        vault.setPriority(10);
        vault.setFlag(Flags.ENTRY, State.DENY);
        vault.getMembers().addPlayer(vaultMember.getUniqueId());
        manager.addRegion(vault);
        return vault;
    }

    private boolean refused(final MovementListener movement, final PlayerMock mover) {
        final PlayerMoveEvent move = new PlayerMoveEvent(mover,
            new Location(world, 40.5, 64, 40.5), new Location(world, 8.5, 64, 8.5));
        movement.onMove(move);
        return move.isCancelled();
    }

    @Test
    void entryDenyExemptsOnlyMembersOfTheRegionThatDenies() {
        final PlayerMock alice = server.addPlayer("Alice");
        final PlayerMock bob = server.addPlayer("Bob");
        townWithVault(bob, alice);
        final MovementListener movement = listener(new Settings());

        assertTrue(refused(movement, bob), "membership of the town does not open the vault");
        assertFalse(refused(movement, alice), "a vault member is let in");
    }

    @Test
    void loggingInInsideTurnsCollisionOffBeforeTheFirstStep() {
        spawn().setFlag(Flags.DISABLE_COLLISION, true);
        final MovementListener movement = listener(new Settings());
        final PlayerMock joiner = server.addPlayer("Joiner");
        joiner.setLocation(new Location(world, 10.5, 64, 10.5));

        movement.onJoin(new PlayerJoinEvent(joiner, Component.empty()));
        movement.onJoin(new PlayerJoinEvent(player, Component.empty()));
        server.getScheduler().performTicks(1);

        assertEquals(Set.of("Joiner"), server.getScoreboardManager().getMainScoreboard()
            .getTeam("uwg_nocollision").getEntries());
    }

    @Test
    void entryDenyForAllRefusesMembersToo() {
        final PlayerMock alice = server.addPlayer("Alice");
        final PlayerMock bob = server.addPlayer("Bob");
        townWithVault(bob, alice).setFlagGroup(Flags.ENTRY, RegionGroup.ALL);
        final MovementListener movement = listener(new Settings());

        assertTrue(refused(movement, alice), "-g all applies to the vault's own members");
    }

    @Test
    void aReloadThatChangesNothingKeepsThePollAndItsPosition() {
        final YamlConfiguration config = new YamlConfiguration();
        config.set("movement.mode", "TASK");
        final Settings settings = new Settings();
        settings.load(config);
        final MovementListener movement = listener(settings);
        movement.start();
        server.getScheduler().performTicks(settings.movementTaskTicks());
        spawn().setFlag(Flags.GREETING, "Welcome to spawn");

        // MockBukkit's task cancel throws, so cancelling the polls fails here instead of aborting the test.
        assertDoesNotThrow(() -> movement.applySettings(settings), "unchanged settings leave the polls running");
        player.setLocation(new Location(world, 10.5, 64, 10.5));
        server.getScheduler().performTicks(settings.movementTaskTicks());

        assertNotNull(player.nextComponentMessage(), "the first crossing after the reload is still announced");
    }
}

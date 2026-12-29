package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.config.EventGate;
import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ApplicableRegionSet;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.service.*;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.text.ChatTags;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.util.BlockVector3;
import com.tricrotism.uworldguard.wgcompat.SessionDispatch;
import io.papermc.paper.entity.TeleportFlag;
import io.papermc.paper.event.entity.EntityMoveEvent;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.CamelMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Everybody on an animal is judged once when it carries them over a border: the driver by their own move
 * event, the others because the animal moved. {@link #steer} and {@link #wander} play a tick the way the
 * server does it, with a driver and without one.
 */
class MountedRidersTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    /**
     * MockBukkit's own task cannot be cancelled.
     */
    private static final class Task implements ScheduledTask {
        private final Plugin plugin;
        private final Consumer<ScheduledTask> work;
        private final @Nullable Runnable retired;
        private boolean cancelled;

        private Task(final Plugin plugin, final Consumer<ScheduledTask> work, final @Nullable Runnable retired) {
            this.plugin = plugin;
            this.work = work;
            this.retired = retired;
        }

        @Override
        public Plugin getOwningPlugin() {
            return plugin;
        }

        @Override
        public boolean isRepeatingTask() {
            return true;
        }

        @Override
        public CancelledState cancel() {
            cancelled = true;
            return CancelledState.CANCELLED_BY_CALLER;
        }

        @Override
        public ExecutionState getExecutionState() {
            return cancelled ? ExecutionState.CANCELLED : ExecutionState.IDLE;
        }
    }

    private static final class Camel extends CamelMock implements EntityScheduler {
        private final List<Task> tasks = new ArrayList<>();

        private Camel(final ServerMock server) {
            super(server, UUID.randomUUID());
        }

        @Override
        public EntityScheduler getScheduler() {
            return this;
        }

        @Override
        public boolean execute(final Plugin plugin, final Runnable run, final @Nullable Runnable retired, final long delay) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledTask run(final Plugin plugin, final Consumer<ScheduledTask> task, final @Nullable Runnable retired) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledTask runDelayed(
            final Plugin plugin, final Consumer<ScheduledTask> task, final @Nullable Runnable retired, final long delay
        ) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledTask runAtFixedRate(
            final Plugin plugin, final Consumer<ScheduledTask> task, final @Nullable Runnable retired,
            final long initialDelay, final long period
        ) {
            final Task added = new Task(plugin, task, retired);
            tasks.add(added);
            return added;
        }

        private long running() {
            return tasks.stream().filter(task -> !task.cancelled).count();
        }

        private void pulse() {
            for (final Task task : List.copyOf(tasks)) {
                if (!task.cancelled) {
                    task.work.accept(task);
                }
            }
        }
    }

    /**
     * Fires the teleport event as the server does, and obeys it.
     */
    private static final class Rider extends PlayerMock {

        /**
         * The next teleport waits for a chunk that never comes.
         */
        private boolean stuck;

        private Rider(final ServerMock server, final String name) {
            super(server, name, UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)));
        }

        @Override
        public CompletableFuture<Boolean> teleportAsync(
            final Location target, final PlayerTeleportEvent.TeleportCause cause, final TeleportFlag... flags
        ) {
            if (stuck) {
                stuck = false;
                return new CompletableFuture<>();
            }
            final boolean goes = new PlayerTeleportEvent(this, getLocation(), target, cause).callEvent();
            if (goes) {
                setLocation(target);
            }
            return CompletableFuture.completedFuture(goes);
        }
    }

    private ServerMock server;
    private PluginMock plugin;
    private WorldMock world;
    private RegionManager manager;
    private MovementListener movement;
    private ProtectedCuboidRegion keep;
    private Rider driver;
    private Rider guest;
    private Camel camel;
    private final List<String> crossings = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("world");
        world.setSpawnLocation(500, 64, 500);
        final File dataFolder = plugin.getDataFolder();
        assertTrue(dataFolder.exists() || dataFolder.mkdirs());
        Files.writeString(new File(dataFolder, "messages.yml").toPath(),
            "cooldown-seconds: 0\nmessages:\n  entry-denied: \"<red>You may not enter.\"\n"
                + "  exit-denied: \"<red>You may not leave.\"\n  region-full: \"<red>Full.\"\n", StandardCharsets.UTF_8);
        final RegionContainerImpl container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        manager = container.get(world);
        assertNotNull(manager);
        final RegionQuery query = container.createQuery();
        final MessageService messages = new MessageService(plugin);
        movement = new MovementListener(plugin, query, messages, new CollisionService(plugin),
            new ChamberedPearlTracker(plugin), new ChatTags(), new PendingRestores(plugin),
            new PlayerTickService(plugin, container, query, new ChunkUnloadService(plugin, container)), new Settings());
        server.getPluginManager().registerEvents(movement, plugin);
        server.getPluginManager().registerEvents(new PlayerStateListener(query, messages), plugin);

        driver = join("Driver");
        guest = join("Guest");
        keep = region("keep", 10, 40);
        keep.getMembers().addPlayer(driver.getUniqueId());
        camel = new Camel(server);
        camel.setLocation(at(5));
        server.registerEntity(camel);
        listenLikeASessionHandler();
    }

    @AfterEach
    void tearDown() throws Exception {
        sink(null);
        SessionDispatch.ACTIVE = false;
        EventGate.load(new YamlConfiguration(), plugin.getLogger());
        MockBukkit.unmock();
    }

    private Rider join(final String name) {
        final Rider rider = new Rider(server, name);
        server.addPlayer(rider);
        rider.setLocation(at(5));
        return rider;
    }

    private ProtectedCuboidRegion region(final String id, final int fromX, final int toX) {
        final ProtectedCuboidRegion region = new ProtectedCuboidRegion(id,
            BlockVector3.at(fromX, 0, -40), BlockVector3.at(toX, 255, 40));
        manager.addRegion(region);
        return region;
    }

    private Location at(final double x) {
        return new Location(world, x, 64, 0.5);
    }

    private static void sink(final SessionDispatch.@Nullable Sink sink) throws ReflectiveOperationException {
        final Field field = SessionDispatch.class.getDeclaredField("sink");
        field.setAccessible(true);
        field.set(null, sink);
    }

    private void listenLikeASessionHandler() throws ReflectiveOperationException {
        sink(new SessionDispatch.Sink() {
            @Override
            public @Nullable Location testMove(
                final org.bukkit.entity.Player player, final Location from, final Location to, final SessionDispatch.Move type
            ) {
                if ((from.getX() >= 10) != (to.getX() >= 10)) {
                    crossings.add(player.getName() + " " + type);
                }
                return null;
            }

            @Override
            public @Nullable Location testMove(
                final org.bukkit.entity.Player player, final Location from, final Location to, final SessionDispatch.Move type,
                final ApplicableRegionSet fromSet, final ApplicableRegionSet toSet
            ) {
                return testMove(player, from, to, type);
            }

            @Override
            public void tick(final org.bukkit.entity.Player player) {}

            @Override
            public void initialize(final org.bukkit.entity.Player player) {}

            @Override
            public void uninitialize(final org.bukkit.entity.Player player) {}

            @Override
            public void shutdown() {}
        });
        SessionDispatch.ACTIVE = true;
    }

    private void mount(final PlayerMock... riders) {
        for (final PlayerMock rider : riders) {
            assertTrue(camel.addPassenger(rider));
        }
        camel.pulse();
        crossings.clear();
    }

    /**
     * One move packet of the driver, then the animal's tick, then the riders are moved along.
     */
    private void steer(final Rider steering, final double x) {
        final Location from = steering.getLocation();
        camel.setLocation(at(x));
        steering.setLocation(at(x));
        final PlayerMoveEvent event = new PlayerMoveEvent(steering, from, at(x));
        if (!event.callEvent()) {
            steering.setLocation(from);
        }
        camel.pulse();
        carryAlong();
    }

    /**
     * The animal walks by itself and takes the riders along. Its own task sees it on the next tick.
     */
    private void wander(final double x) {
        camel.setLocation(at(x));
        carryAlong();
        camel.pulse();
    }

    private void carryAlong() {
        for (final org.bukkit.entity.Entity passenger : camel.getPassengers()) {
            ((PlayerMock) passenger).setLocation(camel.getLocation());
        }
    }

    private void assertPutOffAt(final double x, final PlayerMock rider) {
        assertNull(rider.getVehicle(), rider.getName() + " is let down");
        assertEquals(x, rider.getLocation().getX(), rider.getName() + " is back outside");
    }

    @Test
    void aSecondRiderWhoMayNotEnterIsPutOffAtTheBorder() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        mount(driver, guest);

        steer(driver, 9.5);
        steer(driver, 10.5);

        assertPutOffAt(9.5, guest);
        assertEquals(camel, driver.getVehicle(), "the driver may go on");
        assertEquals(10.5, camel.getLocation().getX());
    }

    @Test
    void bothRidersArePutOffWhenNeitherMayEnter() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        keep.getMembers().removePlayer(driver.getUniqueId());
        mount(driver, guest);

        steer(driver, 9.5);
        steer(driver, 10.5);

        assertPutOffAt(9.5, driver);
        assertPutOffAt(9.5, guest);
        assertEquals(1, camel.running(), "it ends on the next tick");
        camel.pulse();
        assertEquals(0, camel.running());
    }

    @Test
    void aRefusedDriverLeavesTheSecondRiderAlone() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        keep.getMembers().removePlayer(driver.getUniqueId());
        keep.getMembers().addPlayer(guest.getUniqueId());
        mount(driver, guest);

        steer(driver, 9.5);
        steer(driver, 10.5);

        assertPutOffAt(9.5, driver);
        assertEquals(camel, guest.getVehicle());
        assertEquals(1, camel.running());
    }

    @Test
    void aRiderOnAnAnimalNobodySteersIsPutOff() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        mount(guest);

        wander(9.5);
        wander(10.5);

        assertPutOffAt(9.5, guest);
    }

    @Test
    void theFirstPassengerIsJudgedToWhileNobodySteers() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        keep.getMembers().removePlayer(driver.getUniqueId());
        mount(driver, guest);
        steer(driver, 8.5);

        wander(9.5);
        wander(10.5);

        assertPutOffAt(9.5, driver);
        assertPutOffAt(9.5, guest);
    }

    @Test
    void sevenBlocksInOneTickStillEndOutside() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        mount(driver, guest);

        steer(driver, 8.5);
        steer(driver, 15.5);

        assertPutOffAt(8.5, guest);
    }

    @Test
    void aSteeredLeapIsNoTeleport() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        mount(driver, guest);

        steer(driver, 8.5);
        steer(driver, 25.5);

        assertPutOffAt(8.5, guest);
    }

    @Test
    void sessionHandlersHearOfEachRiderOnce() {
        mount(driver, guest);

        steer(driver, 9.5);
        steer(driver, 10.5);
        steer(driver, 11.5);
        assertEquals(List.of("Driver RIDE", "Guest RIDE"), crossings);

        steer(driver, 9.5);
        assertEquals(List.of("Driver RIDE", "Guest RIDE", "Driver RIDE", "Guest RIDE"), crossings);
    }

    @Test
    void aStepTooSmallForAMoveEventIsLeftToTheDriversNextOne() {
        mount(driver, guest);
        steer(driver, 9.98);

        camel.setLocation(at(10.02));
        camel.pulse();
        assertEquals(List.of("Guest RIDE"), crossings, "the server has not told anybody about the driver yet");

        steer(driver, 10.3);
        assertEquals(List.of("Guest RIDE", "Driver RIDE"), crossings);
    }

    @Test
    void puttingARiderBackIsNoCrossing() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        keep.setFlag(Flags.FAREWELL, "Goodbye");
        mount(guest);

        wander(9.5);
        wander(10.5);
        server.getScheduler().performTicks(3);

        assertPutOffAt(9.5, guest);
        assertEquals(List.of(), crossings, "they never entered, so they do not leave");
        assertNotNull(guest.nextComponentMessage(), "told once that they may not enter");
        assertNull(guest.nextComponentMessage(), "and no farewell");
    }

    private boolean mayTeleport(final Location to, final PlayerTeleportEvent.TeleportCause cause) {
        return new PlayerTeleportEvent(guest, guest.getLocation(), to, cause).callEvent();
    }

    /**
     * The guest is refused at the border and the way back stays open.
     */
    private void refuseTheGuestForever() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        mount(guest);
        guest.stuck = true;
        wander(9.5);
        wander(10.5);
        assertNull(guest.getVehicle());
        guest.setLocation(at(9));
        server.getScheduler().performTicks(100);
    }

    @Test
    void anyOtherTeleportIsJudgedWhileTheWayBackIsOpen() {
        refuseTheGuestForever();

        assertFalse(mayTeleport(at(20.5), PlayerTeleportEvent.TeleportCause.PLUGIN));
        assertFalse(mayTeleport(at(20.5), PlayerTeleportEvent.TeleportCause.ENDER_PEARL));
        assertFalse(mayTeleport(at(20.5), PlayerTeleportEvent.TeleportCause.COMMAND));
        assertFalse(mayTeleport(at(20.5), PlayerTeleportEvent.TeleportCause.DISMOUNT),
            "getting off something else later is not part of it");
        assertTrue(mayTeleport(at(2.5), PlayerTeleportEvent.TeleportCause.PLUGIN));
    }

    @Test
    void aLaterTripIsAnnouncedWhileTheWayBackIsOpen() {
        refuseTheGuestForever();
        final ProtectedCuboidRegion shop = region("shop", 100, 120);
        shop.setFlag(Flags.GREETING, "Welcome");
        while (guest.nextComponentMessage() != null) {
            continue;
        }

        assertTrue(mayTeleport(at(110.5), PlayerTeleportEvent.TeleportCause.PLUGIN));
        guest.setLocation(at(110.5));
        server.getScheduler().performTicks(2);

        assertNotNull(guest.nextComponentMessage());
    }

    @Test
    void theWayBackIsForgottenOnceItIsDone() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        mount(guest);
        wander(9.5);
        wander(10.5);
        server.getScheduler().performTicks(2);
        region("late", 9, 9).setFlag(Flags.ENTRY, State.DENY);
        guest.setLocation(at(2.5));

        assertFalse(mayTeleport(at(9.5), PlayerTeleportEvent.TeleportCause.PLUGIN));
    }

    @Test
    void aRiderHeldInsideIsBroughtBackInAlsoWhereEntryIsDenied() {
        keep.setFlag(Flags.EXIT, State.DENY);
        camel.setLocation(at(12.5));
        guest.setLocation(at(12.5));
        mount(guest);
        keep.setFlag(Flags.ENTRY, State.DENY);

        wander(10.5);
        wander(9.5);

        assertPutOffAt(10.5, guest);
    }

    @Test
    void aRiderRefusedWhereTheyComeFromTooGoesToSpawn() {
        camel.setLocation(at(20.5));
        guest.setLocation(at(20.5));
        mount(guest);
        keep.setFlag(Flags.ENTRY, State.DENY);
        region("vault", 22, 30).setFlag(Flags.ENTRY, State.DENY);

        wander(21.5);
        wander(22.5);

        assertPutOffAt(500, guest);
    }

    @Test
    void aFullRegionLetsInAsManyRidersAsFit() {
        keep.setFlag(Flags.PLAYER_COUNT_LIMIT, 1);
        keep.getMembers().removePlayer(driver.getUniqueId());
        mount(driver, guest);

        wander(9.5);
        wander(10.5);

        assertEquals(camel, driver.getVehicle(), "there is one place");
        assertPutOffAt(9.5, guest);
    }

    @Test
    void aBypassingRiderStaysOn() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        guest.addAttachment(plugin, Bypass.NODE, true);
        assertTrue(Bypass.toggle(guest));
        try {
            mount(driver, guest);
            steer(driver, 9.5);
            steer(driver, 10.5);
            assertEquals(camel, guest.getVehicle());
        } finally {
            Bypass.clear(guest.getUniqueId());
        }
    }

    @Test
    void aWorldThatDisablesEntityMoveEventIsLeftAlone() {
        final YamlConfiguration config = new YamlConfiguration();
        config.set("worlds.world.events.disabled", List.of("EntityMoveEvent"));
        EventGate.load(config, plugin.getLogger());
        keep.setFlag(Flags.ENTRY, State.DENY);
        mount(driver, guest);

        steer(driver, 9.5);
        steer(driver, 10.5);

        assertEquals(camel, guest.getVehicle());
    }

    @Test
    void inTaskModeThePollJudgesTheRiders() {
        final YamlConfiguration config = new YamlConfiguration();
        config.set("movement.mode", "TASK");
        final Settings settings = new Settings();
        settings.load(config);
        movement.applySettings(settings);
        server.getScheduler().performTicks(20);
        mount(driver, guest);

        steer(driver, 9.5);
        steer(driver, 10.5);
        assertEquals(List.of(), crossings, "the animal's own task leaves them to the poll");
        server.getScheduler().performTicks(settings.movementTaskTicks());

        assertEquals(List.of("Driver RIDE", "Guest RIDE"), crossings);
    }

    @Test
    void anAnimalTeleportedAcrossTheBorderIsNotRidden() {
        keep.setFlag(Flags.EXIT, State.DENY);
        camel.setLocation(at(10.5));
        guest.setLocation(at(10.5));
        mount(guest);

        assertTrue(new EntityTeleportEvent(camel, at(10.5), at(7.5)).callEvent());
        wander(7.5);
        assertEquals(camel, guest.getVehicle(), "leaving by teleport has its own flag");

        wander(200.5);
        assertEquals(camel, guest.getVehicle(), "nor is a jump no animal can make");
    }

    @Test
    void oneTaskAnAnimalUntilItsLastRiderIsGone() {
        mount(driver, guest);
        assertEquals(1, camel.running());

        assertTrue(driver.leaveVehicle());
        camel.pulse();
        assertEquals(1, camel.running(), "the second rider is still aboard");

        assertTrue(guest.leaveVehicle());
        camel.pulse();
        assertEquals(0, camel.running());

        mount(guest);
        assertEquals(1, camel.running(), "mounting again starts over");
    }

    @Test
    void anAnimalThatIsGoneIsForgotten() {
        mount(guest);
        camel.tasks.forEach(task -> {
            task.cancelled = true;
            assertNotNull(task.retired);
            task.retired.run();
        });

        assertTrue(guest.leaveVehicle());
        mount(guest);
        assertEquals(1, camel.running());
    }

    @Test
    void disablingEndsEveryTask() {
        mount(driver, guest);
        movement.stop();
        assertEquals(0, camel.running());
    }

    @Test
    void ridersAreFollowedAgainAfterAHotSwap() {
        keep.setFlag(Flags.ENTRY, State.DENY);
        mount(driver, guest);
        movement.stop();
        movement.replayOnlineRestores();
        server.getScheduler().performTicks(1);
        assertEquals(1, camel.running());

        steer(driver, 9.5);
        steer(driver, 10.5);
        assertPutOffAt(9.5, guest);
    }

    @Test
    void nobodyListensToTheMoveEventOfEveryMob() {
        mount(driver, guest);
        server.getScheduler().performTicks(2);
        assertEquals(0, EntityMoveEvent.getHandlerList().getRegisteredListeners().length);
    }
}

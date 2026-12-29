package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.service.*;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.text.ChatTags;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.util.BlockVector3;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import org.bukkit.Location;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PigMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The server stores what a player rides when they log out. Right after the join event it spawns it again
 * and puts them back on, and it deletes the animal, saddle and chest included, when a plugin refuses
 * either. {@link #logInRiding} plays those steps in the server's order.
 */
class RiderLoginTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    private ServerMock server;
    private WorldMock world;
    private RegionManager manager;
    private PlayerMock player;
    private ProtectedCuboidRegion claim;
    private @Nullable Location cartSentTo;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("world");
        final File dataFolder = plugin.getDataFolder();
        assertTrue(dataFolder.exists() || dataFolder.mkdirs());
        Files.writeString(new File(dataFolder, "messages.yml").toPath(),
            "cooldown-seconds: 0\nmessages:\n  entry-denied: \"<red>You may not enter.\"\n",
            StandardCharsets.UTF_8);

        final RegionContainerImpl container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        final RegionManager loaded = container.get(world);
        assertNotNull(loaded);
        manager = loaded;
        final RegionQuery query = container.createQuery();
        final MessageService messages = new MessageService(plugin);
        server.getPluginManager().registerEvents(new MovementListener(plugin, query, messages,
            new CollisionService(plugin), new ChamberedPearlTracker(plugin), new ChatTags(),
            new PendingRestores(plugin), new PlayerTickService(plugin, container, query,
            new ChunkUnloadService(plugin, container)), new Settings()), plugin);
        server.getPluginManager().registerEvents(new PlayerStateListener(query, messages), plugin);
        server.getPluginManager().registerEvents(new EntityListener(container, query), plugin);

        player = server.addPlayer();
        player.setLocation(at(10));
        server.getScheduler().performTicks(5);

        claim = new ProtectedCuboidRegion("claim", BlockVector3.at(0, 0, 0), BlockVector3.at(32, 255, 32));
        claim.getOwners().addPlayer(UUID.randomUUID());
        manager.addRegion(claim);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private Location at(final int x) {
        return new Location(world, x + 0.5, 64, 10.5);
    }

    private void join() {
        server.getPluginManager().callEvent(new PlayerJoinEvent(player, net.kyori.adventure.text.Component.empty()));
    }

    private boolean spawns(final LivingEntity animal, final SpawnReason reason) {
        return new CreatureSpawnEvent(animal, reason).callEvent();
    }

    private boolean mounts(final Pig animal) {
        if (!new VehicleEnterEvent((Vehicle) animal, player).callEvent()
            || !new EntityMountEvent(player, animal).callEvent()) {
            return false;
        }
        assertTrue(animal.addPassenger(player));
        return true;
    }

    /**
     * Whether the animal is still there once the server has put the player back on it.
     */
    private boolean logInRiding(final Pig animal) {
        join();
        return spawns(animal, SpawnReason.MOUNT) && mounts(animal);
    }

    private Pig pig(final int x) {
        return CancellableScheduler.pig(server, at(x));
    }

    @Test
    void anAnimalIsKeptAndItsRiderLetDownWhereRidingIsRefused() {
        final Pig pig = pig(10);

        assertTrue(logInRiding(pig), "refusing the mount deletes the animal");
        server.getScheduler().performTicks(2);

        assertNull(player.getVehicle());
        assertTrue(pig.isValid());
    }

    @Test
    void anAnimalIsKeptAndItsRiderLetDownWhereEntryIsRefused() {
        claim.setFlag(Flags.RIDE, State.ALLOW);
        claim.setFlag(Flags.ENTRY, State.DENY);
        final Pig pig = pig(10);

        assertTrue(logInRiding(pig), "refusing the mount deletes the animal");
        server.getScheduler().performTicks(2);

        assertNull(player.getVehicle());
        assertTrue(pig.isValid());
    }

    @Test
    void aRiderIsLetDownBeforeTheirClientCanSteerOrOpenTheChest() {
        final Pig pig = pig(10);
        assertTrue(logInRiding(pig));

        new PlayerClientLoadedWorldEvent(player, false).callEvent();

        assertNull(player.getVehicle(), "from here on the server takes what the client sends");
        assertFalse(mounts(pig), "the login is over for this rider");
    }

    @Test
    void aRiderWhoMayRideStaysOnWhenTheirClientIsReady() {
        claim.setFlag(Flags.RIDE, State.ALLOW);
        final Pig pig = pig(10);
        assertTrue(logInRiding(pig));

        new PlayerClientLoadedWorldEvent(player, false).callEvent();

        assertEquals(pig, player.getVehicle());
    }

    @Test
    void aRiderWhoMayRideStaysOn() {
        claim.setFlag(Flags.RIDE, State.ALLOW);
        final Pig pig = pig(10);

        assertTrue(logInRiding(pig));
        server.getScheduler().performTicks(2);

        assertEquals(pig, player.getVehicle());
    }

    @Test
    void anAnimalIsKeptWhereMobsMayNotSpawn() {
        claim.setFlag(Flags.RIDE, State.ALLOW);
        claim.setFlag(Flags.MOB_SPAWNING, State.DENY);

        assertTrue(logInRiding(pig(10)), "refusing the spawn deletes the animal");
    }

    @Test
    void anAnimalIsKeptWhereItsKindMayNotSpawn() {
        claim.setFlag(Flags.RIDE, State.ALLOW);
        claim.setFlag(Flags.DENY_SPAWN, java.util.Set.of(EntityType.PIG));

        assertTrue(logInRiding(pig(10)), "refusing the spawn deletes the animal");
    }

    @Test
    void nobodyMountsByHandAfterTheLogin() {
        join();
        server.getScheduler().performTicks(2);

        assertFalse(mounts(pig(10)));
    }

    @Test
    void aMobsMountIsStillRefusedWhenNobodyLogsIn() {
        claim.setFlag(Flags.MOB_SPAWNING, State.DENY);
        join();
        server.getScheduler().performTicks(2);

        assertFalse(spawns(pig(10), SpawnReason.MOUNT));
    }

    @Test
    void aMobsMountIsStillRefusedWhileSomebodyLogsInInAnotherWorld() {
        claim.setFlag(Flags.MOB_SPAWNING, State.DENY);
        player.setLocation(new Location(server.addSimpleWorld("other"), 10, 64, 10));
        join();

        assertFalse(spawns(pig(10), SpawnReason.MOUNT));
    }

    /**
     * What the server spawns under a baby zombie, with the same reason as a mount that comes back.
     */
    private Chicken jockeyChicken() {
        final Chicken chicken = world.spawn(at(10), Chicken.class);
        chicken.setIsChickenJockey(true);
        assertEquals(0, chicken.getTicksLived());
        return chicken;
    }

    @Test
    void aNewMobsMountIsRefusedInTheTickOfALogin() {
        claim.setFlag(Flags.MOB_SPAWNING, State.DENY);
        join();

        assertFalse(spawns(jockeyChicken(), SpawnReason.MOUNT));
    }

    @Test
    void anOldMobsMountComesBackWithItsRider() {
        claim.setFlag(Flags.MOB_SPAWNING, State.DENY);
        join();
        final Chicken chicken = jockeyChicken();
        chicken.setTicksLived(40);

        assertTrue(spawns(chicken, SpawnReason.MOUNT), "refusing the spawn deletes the animal");
    }

    @Test
    void anAnimalStoredWithoutItsAgeComesBackToo() {
        claim.setFlag(Flags.MOB_SPAWNING, State.DENY);
        join();
        final Chicken chicken = jockeyChicken();
        chicken.setIsChickenJockey(false);

        assertTrue(spawns(pig(10), SpawnReason.MOUNT));
        assertTrue(spawns(chicken, SpawnReason.MOUNT));
    }

    @Test
    void otherSpawnsStayRefusedDuringALogin() {
        claim.setFlag(Flags.MOB_SPAWNING, State.DENY);
        join();

        assertFalse(spawns(pig(10), SpawnReason.NATURAL));
    }

    @Test
    void anAnimalStoredFarAwayIsBroughtToTheRiderBeforeTheySit() {
        final PigMock cart = new PigMock(server, UUID.randomUUID()) {
            // MockBukkit refuses to teleport anything with passengers, the server does not
            @Override
            public boolean teleport(final Location location) {
                cartSentTo = location;
                return true;
            }
        };
        cart.setLocation(at(20));
        final Pig pig = pig(20);
        assertTrue(cart.addPassenger(pig));
        player.setLocation(at(200));

        assertTrue(logInRiding(pig));

        assertNotNull(cartSentTo, "by the next tick the server may have dropped it with its chunk");
        assertEquals(200, cartSentTo.getBlockX());
        server.getScheduler().performTicks(2);
        assertNull(player.getVehicle());
    }

    @Test
    void anAnimalStoredFarAwayIsLeftToTheServerWhereRidingIsAllowed() {
        claim.setFlag(Flags.RIDE, State.ALLOW);
        final Pig pig = pig(20);
        player.setLocation(at(200));

        assertTrue(logInRiding(pig));

        assertEquals(20, pig.getLocation().getBlockX());
    }
}

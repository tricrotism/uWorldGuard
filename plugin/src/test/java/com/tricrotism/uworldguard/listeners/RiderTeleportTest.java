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
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Pig;
import org.bukkit.event.entity.EntityTeleportEvent;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * A teleported vehicle takes its riders along even when their own teleport is refused, so the vehicle's
 * teleport has to be refused for them.
 */
class RiderTeleportTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    private WorldMock world;
    private PlayerMock player;
    private ProtectedCuboidRegion spawn;

    @BeforeEach
    void setUp() throws Exception {
        final ServerMock server = MockBukkit.mock();
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("world");
        final File dataFolder = plugin.getDataFolder();
        assertTrue(dataFolder.exists() || dataFolder.mkdirs());
        Files.writeString(new File(dataFolder, "messages.yml").toPath(),
            "cooldown-seconds: 0\nmessages:\n  entry-denied: \"<red>You may not enter.\"\n", StandardCharsets.UTF_8);
        final RegionContainerImpl container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        final RegionQuery query = container.createQuery();
        final MessageService messages = new MessageService(plugin);
        final MovementListener movement = new MovementListener(plugin, query, messages, new CollisionService(plugin),
            new ChamberedPearlTracker(plugin), new ChatTags(), new PendingRestores(plugin),
            new PlayerTickService(plugin, container, query, new ChunkUnloadService(plugin, container)), new Settings());
        server.getPluginManager().registerEvents(new RiderTeleportListener(new PlayerStateListener(query, messages), movement), plugin);
        player = server.addPlayer();

        spawn = new ProtectedCuboidRegion("spawn", BlockVector3.at(0, 0, 0), BlockVector3.at(20, 255, 20));
        manager.addRegion(spawn);
        final ProtectedCuboidRegion vault = new ProtectedCuboidRegion("vault", BlockVector3.at(300, 0, 0), BlockVector3.at(320, 255, 20));
        vault.setFlag(Flags.ENTRY, State.DENY);
        manager.addRegion(vault);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private Location at(final int x) {
        return new Location(world, x + 0.5, 64, 5.5);
    }

    private static boolean refused(final Entity vehicle, final Location to) {
        return !new EntityTeleportEvent(vehicle, vehicle.getLocation(), to).callEvent();
    }

    private Pig ridden(final int x) {
        player.setLocation(at(x));
        final Pig pig = world.spawn(at(x), Pig.class);
        assertTrue(pig.addPassenger(player));
        return pig;
    }

    @Test
    void aVehicleIntoARegionDenyingItsRiderEntryStays() {
        assertTrue(refused(ridden(200), at(310)));
    }

    @Test
    void aVehicleOutOfARegionThatHoldsItsRiderStays() {
        spawn.setFlag(Flags.EXIT, State.DENY);
        spawn.setFlag(Flags.EXIT_VIA_TELEPORT, State.DENY);

        assertTrue(refused(ridden(5), at(200)));
    }

    @Test
    void aRiderOnAnotherPassengerIsAskedToo() {
        final Pig cart = world.spawn(at(200), Pig.class);
        assertTrue(cart.addPassenger(ridden(200)));

        assertTrue(refused(cart, at(310)));
    }

    @Test
    void aVehicleWhoseRiderMayGoThereGoes() {
        assertFalse(refused(ridden(200), at(210)));
    }

    @Test
    void anEmptyVehicleGoesAnywhere() {
        assertFalse(refused(world.spawn(at(200), Pig.class), at(310)));
    }
}

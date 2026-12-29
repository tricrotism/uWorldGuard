package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.service.*;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.text.ChatTags;
import com.tricrotism.uworldguard.text.MessageService;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.entity.Pig;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A rider who logs in in a locked world, or on a server where uWorldGuard failed to start, keeps the
 * animal and is let down. See {@link RiderLoginTest} for the order the server works in.
 */
class LockedRiderLoginTest {

    private ServerMock server;
    private PluginMock plugin;
    private WorldMock world;
    private PlayerMock player;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("locked");
        Files.createDirectories(plugin.getDataFolder().toPath());
        Files.writeString(plugin.getDataFolder().toPath().resolve("messages.yml"),
            "cooldown-seconds: 0\nmessages:\n  world-locked: \"the world is locked\"\n");
        player = server.addPlayer();
        player.setLocation(new Location(world, 10.5, 64, 10.5));
        server.getScheduler().performTicks(3);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private void lockTheWorld() {
        final RegionContainerImpl container = new RegionContainerImpl(plugin, new RegionStore() {
            @Override
            public void load(final String worldName, final RegionManager manager) throws Exception {
                throw new IOException("damaged");
            }

            @Override
            public void save(final String worldName, final RegionManager manager) {}
        });
        container.loadAll();
        assertTrue(container.get(world).isLocked());
        final RegionQuery query = container.createQuery();
        final MessageService messages = new MessageService(plugin);
        server.getPluginManager().registerEvents(new MovementListener(plugin, query, messages,
            new CollisionService(plugin), new ChamberedPearlTracker(plugin), new ChatTags(),
            new PendingRestores(plugin), new PlayerTickService(plugin, container, query,
            new ChunkUnloadService(plugin, container)), new Settings()), plugin);
        server.getPluginManager().registerEvents(new PlayerStateListener(query, messages), plugin);
        server.getPluginManager().registerEvents(new EntityListener(container, query), plugin);
        container.listenWhileLocked(new LockedWorldListener(container, messages));
    }

    private boolean mounts(final Pig pig) {
        return new VehicleEnterEvent(pig, player).callEvent() && new EntityMountEvent(player, pig).callEvent()
            && pig.addPassenger(player);
    }

    private void assertARiderKeepsTheAnimalAndGetsOff() {
        final Pig pig = CancellableScheduler.pig(server, player.getLocation());
        server.getPluginManager().callEvent(new PlayerJoinEvent(player, Component.empty()));
        assertTrue(new CreatureSpawnEvent(pig, CreatureSpawnEvent.SpawnReason.MOUNT).callEvent(), "refusing the spawn deletes it");
        assertTrue(mounts(pig), "refusing the mount deletes it");
        server.getScheduler().performTicks(2);
        assertNull(player.getVehicle());
        assertTrue(pig.isValid());
        assertFalse(mounts(pig), "riding stays refused");

        server.getPluginManager().callEvent(new PlayerJoinEvent(player, Component.empty()));
        assertTrue(mounts(pig));
        new PlayerClientLoadedWorldEvent(player, false).callEvent();
        assertNull(player.getVehicle(), "their client can steer from here on");
    }

    @Test
    void inALockedWorld() {
        lockTheWorld();
        assertARiderKeepsTheAnimalAndGetsOff();
    }

    @Test
    void afterAFailedStart() {
        new LockdownListener(plugin).register();
        assertARiderKeepsTheAnimalAndGetsOff();
    }
}

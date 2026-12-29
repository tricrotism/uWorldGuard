package com.tricrotism.uworldguard.listeners;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockIgniteEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.lang.reflect.Proxy;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LockdownListenerTest {

    private ServerMock server;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    /**
     * WorldEdit's item brush clicks through such a player. The server throws when anything is sent to it.
     */
    @Test
    void aPlayerNobodyIsConnectedAsIsRefusedWithoutAMessage() {
        new LockdownListener(MockBukkit.createMockPlugin("uWorldGuard")).register();
        final WorldMock world = server.addSimpleWorld("world");
        final Player nobody = (Player) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Player.class},
            (_, method, _) -> switch (method.getName()) {
                case "isOnline", "hasPermission" -> false;
                case "getUniqueId" -> new UUID(0, 0);
                default -> throw new IllegalStateException(method.getName() + " on a player nobody is connected as");
            });
        final BlockIgniteEvent event = new BlockIgniteEvent(world.getBlockAt(0, 64, 0),
            BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL, nobody);
        world.getBlockAt(0, 64, 0).setType(Material.AIR);

        assertDoesNotThrow(() -> server.getPluginManager().callEvent(event));
        assertTrue(event.isCancelled());
    }
}

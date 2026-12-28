package com.tricrotism.uworldguard.gui;

import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClickCooldownTest {

    private static final long MILLI = 1_000_000L;

    @Test
    void oneBouncingClickCountsOnce() {
        final UUID player = UUID.randomUUID();
        assertTrue(MenuItems.accepts(player, ClickType.LEFT, 0L));
        assertFalse(MenuItems.accepts(player, ClickType.LEFT, 50 * MILLI));
        assertTrue(MenuItems.accepts(UUID.randomUUID(), ClickType.LEFT, 50 * MILLI), "another player is not held up");
        assertTrue(MenuItems.accepts(player, ClickType.LEFT, 200 * MILLI), "a rejected click must not extend the wait");
    }

    @Test
    void theClientsDoubleClickEchoNeverCounts() {
        final UUID player = UUID.randomUUID();
        assertTrue(MenuItems.accepts(player, ClickType.LEFT, 0L));
        assertFalse(MenuItems.accepts(player, ClickType.DOUBLE_CLICK, 1_000 * MILLI));
    }
}

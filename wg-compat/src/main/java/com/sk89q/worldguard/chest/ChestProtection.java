// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Sage Kummer
// Clean-room reimplementation of the public WorldGuard 7 API for interoperability.
// Not derived from WorldGuard source code.

package com.sk89q.worldguard.chest;

import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.world.block.BlockType;
import com.sk89q.worldguard.LocalPlayer;

/**
 * WorldGuard's protection of chests by a {@code [Lock]} sign. uWorldGuard does not have it, so the one
 * it hands out guards no block. Regions protect chests all the same, which plugins ask for apart from
 * this.
 */
public interface ChestProtection {

    boolean isProtected(Location block, LocalPlayer player);

    boolean isProtectedPlacement(Location block, LocalPlayer player);

    boolean isAdjacentChestProtected(Location searchBlock, LocalPlayer player);

    /**
     * Whether a sign can protect blocks of this type, which is never the case here.
     */
    default boolean isChest(final BlockType blockType) {
        return false;
    }
}

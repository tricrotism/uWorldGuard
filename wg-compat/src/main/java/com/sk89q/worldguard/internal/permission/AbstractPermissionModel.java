// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Sage Kummer
// Clean-room reimplementation of the public WorldGuard 7 API for interoperability.
// Not derived from WorldGuard source code.

package com.sk89q.worldguard.internal.permission;

import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldguard.internal.PermissionModel;

/**
 * A {@link PermissionModel} over one sender's {@code worldguard.*} permissions.
 */
public abstract class AbstractPermissionModel implements PermissionModel {

    private final Actor sender;

    protected AbstractPermissionModel(final Actor sender) {
        this.sender = sender;
    }

    public Actor getSender() {
        return sender;
    }

    /**
     * Whether the sender has {@code worldguard.<permission>}.
     */
    protected boolean hasPluginPermission(final String permission) {
        return sender.hasPermission("worldguard." + permission);
    }
}

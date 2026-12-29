// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Sage Kummer
// Clean-room reimplementation of the public WorldGuard 7 API for interoperability.
// Not derived from WorldGuard source code.

package com.sk89q.worldguard.internal.permission;

import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldguard.protection.flags.Flag;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.tricrotism.uworldguard.wgcompat.SessionBridge;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * What a sender may do with regions, for plugins that offer region commands of their own or let staff
 * past their protection.
 *
 * <p>Each question is answered by the permission WorldGuard documents for it, such as
 * {@code worldguard.region.claim}, or by uWorldGuard's own permission for the same command. The
 * documented one takes {@code .own.<id>} or {@code .member.<id>} for an owner, {@code .member.<id>}
 * for a member and {@code .<id>} for anybody else. Two questions are stricter:
 * {@link #mayIgnoreRegionProtection} goes by uWorldGuard's bypass alone, and flags that run commands
 * always need {@code uworldguard.region.flag.console}.
 *
 * <p>A sender that is not a player, such as the console, may do anything to a given region. For the
 * other questions its permissions decide.
 */
public class RegionPermissionModel extends AbstractPermissionModel {

    private static final String OWN = "uworldguard.region.";
    private static final int LONGEST_VALUE = 20;
    private static final Set<String> COMMAND_FLAGS = Set.of(
        "command-on-entry", "command-on-exit", "console-command-on-entry", "console-command-on-exit");

    public RegionPermissionModel(final Actor sender) {
        super(sender);
    }

    /**
     * Whether the player has uWorldGuard's bypass on and still holds the permission for it. Having the
     * permission is not enough, and neither is {@code worldguard.region.bypass.<world>}. Bypass is not
     * per world. A sender that is not a player needs only the permission, as it cannot switch bypass.
     */
    public boolean mayIgnoreRegionProtection(final World world) {
        return getSender().isPlayer()
            ? SessionBridge.INSTANCE.hasBypass(getSender().getUniqueId())
            : getSender().hasPermission("uworldguard.bypass");
    }

    public boolean mayForceLoadRegions() {
        return hasPluginPermission("region.load");
    }

    public boolean mayForceSaveRegions() {
        return hasPluginPermission("region.save");
    }

    public boolean mayMigrateRegionStore() {
        return hasPluginPermission("region.migratedb");
    }

    public boolean mayMigrateRegionNames() {
        return hasPluginPermission("region.migrateuuid");
    }

    public boolean mayMigrateRegionHeights() {
        return hasPluginPermission("region.migrateheights");
    }

    public boolean mayDefine() {
        return may("define", "define");
    }

    public boolean mayRedefine(final ProtectedRegion region) {
        return may("redefine", region, "redefine");
    }

    public boolean mayClaim() {
        return hasPluginPermission("region.claim");
    }

    /**
     * Whether claiming limits do not apply to the sender.
     */
    public boolean mayClaimRegionsUnbounded() {
        return hasPluginPermission("region.unlimited");
    }

    public boolean mayDelete(final ProtectedRegion region) {
        return may("remove", region, "remove");
    }

    public boolean maySetPriority(final ProtectedRegion region) {
        return may("setpriority", region, "priority");
    }

    /**
     * @param parent the new parent, or {@code null} to remove the current one
     */
    public boolean maySetParent(final ProtectedRegion child, final ProtectedRegion parent) {
        return may("setparent", child, "setparent") && (parent == null || may("setparent", parent, "setparent"));
    }

    public boolean maySelect(final ProtectedRegion region) {
        return may("select", region, "select");
    }

    public boolean mayLookup(final ProtectedRegion region) {
        return may("info", region, "info");
    }

    public boolean mayTeleportTo(final ProtectedRegion region) {
        return may("teleport", region, "teleport");
    }

    public boolean mayTeleportToCenter(final ProtectedRegion region) {
        return may("teleportcenter", region, null);
    }

    public boolean mayOverrideLocationFlagBounds(final ProtectedRegion region) {
        return may("locationoverride", region, null);
    }

    public boolean mayList() {
        return may("list", "list");
    }

    /**
     * Whether the sender may list the regions of the player named {@code targetPlayer}.
     */
    public boolean mayList(final String targetPlayer) {
        return may(getSender().getName().equalsIgnoreCase(targetPlayer) ? "list.own" : "list", "list");
    }

    public boolean maySetFlag(final ProtectedRegion region) {
        return may("flag.regions", region, "flag");
    }

    public boolean maySetFlag(final ProtectedRegion region, final Flag<?> flag) {
        return mayRunCommandsWith(flag) && may("flag.flags." + nameOf(flag), region, "flag");
    }

    /**
     * @param value what the flag would be set to as typed, or {@code null} to unset it
     */
    public boolean maySetFlag(final ProtectedRegion region, final Flag<?> flag, final String value) {
        return mayRunCommandsWith(flag)
            && may("flag.flags." + nameOf(flag) + '.' + permissionPart(value), region, "flag");
    }

    public boolean mayAddMembers(final ProtectedRegion region) {
        return may("addmember", region, "members");
    }

    public boolean mayAddOwners(final ProtectedRegion region) {
        return may("addowner", region, "members");
    }

    public boolean mayRemoveMembers(final ProtectedRegion region) {
        return may("removemember", region, "members");
    }

    public boolean mayRemoveOwners(final ProtectedRegion region) {
        return may("removeowner", region, "members");
    }

    /**
     * @param own the last part of uWorldGuard's permission for the same command, or {@code null} when
     *            it has no such command
     */
    private boolean may(final String action, final String own) {
        return hasPluginPermission("region." + action) || own != null && getSender().hasPermission(OWN + own);
    }

    private boolean may(final String action, final ProtectedRegion region, final String own) {
        if (!getSender().isPlayer()) {
            return true;
        }
        final UUID player = getSender().getUniqueId();
        final String id = region.getId().toLowerCase(Locale.ROOT);
        if (region.isOwner(player)) {
            return may(action + ".own." + id, own) || hasPluginPermission("region." + action + ".member." + id);
        }
        return may(action + (region.isMember(player) ? ".member." : ".") + id, own);
    }

    private boolean mayRunCommandsWith(final Flag<?> flag) {
        return !getSender().isPlayer() || !COMMAND_FLAGS.contains(nameOf(flag))
            || getSender().hasPermission(OWN + "flag.console");
    }

    private static String nameOf(final Flag<?> flag) {
        return flag.getName().toLowerCase(Locale.ROOT);
    }

    private static String permissionPart(final String value) {
        if (value == null) {
            return "unset";
        }
        final String letters = value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return letters.length() > LONGEST_VALUE ? letters.substring(0, LONGEST_VALUE) : letters;
    }
}

// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Sage Kummer
// Clean-room reimplementation of the public WorldGuard 7 API for interoperability.
// Not derived from WorldGuard source code.

package com.tricrotism.uworldguard.wgcompat;

import com.sk89q.worldguard.domains.Association;
import com.sk89q.worldguard.protection.FlagValueCalculator.Result;
import com.sk89q.worldguard.protection.association.RegionAssociable;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * What WorldGuard answers when a plugin asks for the {@code build} flag itself, the one flag that
 * membership decides when no region sets it.
 *
 * <p>Regions are asked from the highest priority down. A {@code build} value that covers the subject
 * counts, and a deny beats an allow within one priority. A region without one ends the search below
 * its priority unless it is {@code passthrough}, so a claim is not opened by the {@code build: allow}
 * of a region under it. A region's parents are not asked beside it. The global region can only deny,
 * and does so for everyone. Without any value, membership decides.
 *
 * <p>This is the answer for plugins. uWorldGuard's own block protection asks the engine's
 * {@code ApplicableRegionSet}.
 *
 * <p>Every method takes regions sorted by priority descending, and the subject as a player's id or as
 * an associable to ask. With neither, the subject is a member of nothing.
 */
@NullMarked
public final class BuildAnswer {

    private BuildAnswer() {
    }

    /**
     * The subject's answer over layer regions.
     *
     * @param values receives every value that took part, or {@code null} when only the answer matters
     * @return {@code null} for a subject that is not a member where no region sets the flag
     */
    static StateFlag.@Nullable State state(
        final List<com.sk89q.worldguard.protection.regions.ProtectedRegion> regions,
        final com.sk89q.worldguard.protection.regions.@Nullable ProtectedRegion global,
        final @Nullable RegionAssociable subject, final @Nullable Collection<StateFlag.State> values
    ) {
        final UUID player = subject instanceof UuidSubject known ? known.uwgUuid() : null;
        return state(engineRegions(regions), global == null ? null : global.uwgBacking(), player,
            player == null ? subject : null, values);
    }

    /**
     * Whether the subject is a member of the regions that decide building, over layer regions.
     *
     * @return {@link Result#NO_REGIONS} where every region is passthrough
     */
    public static Result membership(
        final List<com.sk89q.worldguard.protection.regions.ProtectedRegion> regions,
        final com.sk89q.worldguard.protection.regions.@Nullable ProtectedRegion global,
        final @Nullable RegionAssociable subject
    ) {
        final UUID player = subject instanceof UuidSubject known ? known.uwgUuid() : null;
        return membership(engineRegions(regions), global == null ? null : global.uwgBacking(), player,
            player == null ? subject : null);
    }

    static StateFlag.@Nullable State state(
        final List<ProtectedRegion> regions, final @Nullable ProtectedRegion global,
        final @Nullable UUID player, final @Nullable RegionAssociable other,
        final @Nullable Collection<StateFlag.State> values
    ) {
        boolean decided = false;
        int deciding = 0;
        State result = null;
        for (int i = 0, n = regions.size(); i < n; i++) {
            final ProtectedRegion region = regions.get(i);
            final int priority = region.getPriority();
            if (decided && priority < deciding) {
                break;
            }
            if (isParentOfAny(region, regions, priority)) {
                continue;
            }
            final State value = valueFor(region, Flags.BUILD, player, other);
            if (value != null) {
                if (values != null) {
                    values.add(shim(value));
                } else if (value == State.DENY) {
                    return StateFlag.State.DENY;
                }
                result = result == State.DENY ? State.DENY : value;
            } else if (valueFor(region, Flags.PASSTHROUGH, player, other) == State.ALLOW) {
                continue;
            }
            decided = true;
            deciding = priority;
        }
        if (!decided && global != null && global.getFlag(Flags.BUILD) == State.DENY) {
            result = State.DENY;
            if (values != null) {
                values.add(StateFlag.State.DENY);
            }
        }
        if (result != null) {
            return shim(result);
        }
        if (membership(regions, global, player, other) == Result.FAIL) {
            return null;
        }
        if (values != null) {
            values.add(StateFlag.State.ALLOW);
        }
        return StateFlag.State.ALLOW;
    }

    private static Result membership(
        final List<ProtectedRegion> regions, final @Nullable ProtectedRegion global,
        final @Nullable UUID player, final @Nullable RegionAssociable other
    ) {
        boolean decided = false;
        int deciding = 0;
        for (int i = 0, n = regions.size(); i < n; i++) {
            final ProtectedRegion region = regions.get(i);
            if (decided && region.getPriority() < deciding) {
                break;
            }
            if (valueFor(region, Flags.PASSTHROUGH, player, other) == State.ALLOW) {
                continue;
            }
            decided = true;
            deciding = region.getPriority();
            if (!isMember(region, player, other) && !isParentOfMember(region, regions, player, other)) {
                return Result.FAIL;
            }
        }
        if (decided) {
            return Result.SUCCESS;
        }
        final State open = global == null ? State.ALLOW : global.getFlag(Flags.PASSTHROUGH);
        if (open == State.ALLOW
            || open == null && global.getOwners().isEmpty() && global.getMembers().isEmpty()) {
            return Result.NO_REGIONS;
        }
        return isMember(global, player, other) ? Result.SUCCESS : Result.FAIL;
    }

    /**
     * The nearest value on the region or its parents whose group covers the subject. A value for
     * another group does not hide the one on the parent.
     */
    private static @Nullable State valueFor(
        final ProtectedRegion region, final com.tricrotism.uworldguard.flags.StateFlag flag,
        final @Nullable UUID player, final @Nullable RegionAssociable other
    ) {
        for (ProtectedRegion current = region; current != null; current = current.getParent()) {
            final State value = current.getOwnFlag(flag);
            if (value == null) {
                continue;
            }
            final RegionGroup group = current.getExplicitFlagGroup(flag);
            if (group == null || group.contains(association(region, current, player, other))) {
                return value;
            }
        }
        return null;
    }

    /**
     * How the subject relates to {@code region} together with its parents up to {@code last}.
     */
    private static com.tricrotism.uworldguard.domain.Association association(
        final ProtectedRegion region, final ProtectedRegion last,
        final @Nullable UUID player, final @Nullable RegionAssociable other
    ) {
        if (other == null) {
            return player == null ? com.tricrotism.uworldguard.domain.Association.NON_MEMBER
                : region.getAssociation(player);
        }
        final List<com.sk89q.worldguard.protection.regions.ProtectedRegion> chain = new ArrayList<>(2);
        for (com.sk89q.worldguard.protection.regions.ProtectedRegion view = RegionAdapters.region(region, null);
             view != null; view = view.getParent()) {
            chain.add(view);
            if (view.uwgBacking() == last) {
                break;
            }
        }
        return switch (FlagQueryAlgorithms.association(other, chain)) {
            case OWNER -> com.tricrotism.uworldguard.domain.Association.OWNER;
            case MEMBER -> com.tricrotism.uworldguard.domain.Association.MEMBER;
            case NON_MEMBER -> com.tricrotism.uworldguard.domain.Association.NON_MEMBER;
        };
    }

    private static boolean isMember(
        final ProtectedRegion region, final @Nullable UUID player, final @Nullable RegionAssociable other
    ) {
        if (other == null) {
            return player != null && region.isMember(player);
        }
        return FlagQueryAlgorithms.association(other, List.of(RegionAdapters.region(region, null)))
            != Association.NON_MEMBER;
    }

    /**
     * Whether {@code region} is a parent of another region here that is asked no later than itself.
     */
    private static boolean isParentOfAny(
        final ProtectedRegion region, final List<ProtectedRegion> regions, final int priority
    ) {
        if (!region.uwgHasChildren()) {
            return false;
        }
        for (int i = 0, n = regions.size(); i < n; i++) {
            final ProtectedRegion child = regions.get(i);
            if (child.getPriority() < priority) {
                return false;
            }
            if (isParent(region, child)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether membership of a child at the same priority stands in for membership of {@code region}.
     */
    private static boolean isParentOfMember(
        final ProtectedRegion region, final List<ProtectedRegion> regions,
        final @Nullable UUID player, final @Nullable RegionAssociable other
    ) {
        if (!region.uwgHasChildren()) {
            return false;
        }
        for (int i = 0, n = regions.size(); i < n; i++) {
            final ProtectedRegion child = regions.get(i);
            if (child.getPriority() == region.getPriority() && isParent(region, child)
                && isMember(child, player, other)
                && valueFor(child, Flags.PASSTHROUGH, player, other) != State.ALLOW) {
                return true;
            }
        }
        return false;
    }

    private static boolean isParent(final ProtectedRegion region, final ProtectedRegion child) {
        for (ProtectedRegion parent = child.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == region) {
                return true;
            }
        }
        return false;
    }

    private static List<ProtectedRegion> engineRegions(
        final List<com.sk89q.worldguard.protection.regions.ProtectedRegion> regions
    ) {
        final List<ProtectedRegion> engine = new ArrayList<>(regions.size());
        for (int i = 0, n = regions.size(); i < n; i++) {
            engine.add(regions.get(i).uwgBacking());
        }
        return engine;
    }

    private static StateFlag.State shim(final State state) {
        return state == State.ALLOW ? StateFlag.State.ALLOW : StateFlag.State.DENY;
    }
}

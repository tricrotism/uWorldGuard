package com.tricrotism.uworldguard.shared;

import com.tricrotism.uworldguard.domain.DefaultDomain;
import com.tricrotism.uworldguard.flags.Flag;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Makes a region say what another one says, without replacing it. Somebody editing it at that moment
 * would otherwise edit a region that has just left the world, and nobody would ever see that edit.
 */
@NullMarked
final class RegionUpdate {

    private RegionUpdate() {}

    /**
     * New values go in before old ones go out, so the region never protects less than both versions do.
     */
    static void apply(final RegionManager manager, final ProtectedRegion region, final ProtectedRegion wanted) {
        final Map<Flag<?>, RegionGroup> groups = wanted.getFlagGroups();
        groups.forEach((flag, group) -> {
            if (region.getFlagGroups().get(flag) != group) {
                region.setFlagGroup(flag, group);
            }
        });
        final Map<Flag<?>, Object> flags = wanted.getFlags();
        flags.forEach((flag, value) -> {
            if (!value.equals(region.getFlags().get(flag))) {
                set(region, flag, value);
            }
        });
        for (final Flag<?> flag : List.copyOf(region.getFlags().keySet())) {
            if (!flags.containsKey(flag)) {
                set(region, flag, null);
            }
        }
        for (final Flag<?> flag : List.copyOf(region.getFlagGroups().keySet())) {
            if (!groups.containsKey(flag)) {
                region.setFlagGroup(flag, null);
            }
        }
        final Map<String, Object> unresolved = wanted.getUnresolvedFlags();
        unresolved.forEach(region::putUnresolvedFlag);
        for (final String key : List.copyOf(region.getUnresolvedFlags().keySet())) {
            if (!unresolved.containsKey(key)) {
                region.removeUnresolvedFlag(key);
            }
        }
        domain(region.getOwners(), wanted.getOwners());
        domain(region.getMembers(), wanted.getMembers());
        if (region.getPriority() != wanted.getPriority()) {
            region.setPriority(wanted.getPriority());
        }
        if (region.getParent() != wanted.getParent()) {
            region.setParent(wanted.getParent());
        }
        manager.addRegion(region);
    }

    @SuppressWarnings("unchecked")
    private static <T> void set(final ProtectedRegion region, final Flag<T> flag, final @Nullable Object value) {
        region.setFlag(flag, (T) value);
    }

    private static void domain(final DefaultDomain domain, final DefaultDomain wanted) {
        domain.addPlayers(wanted.getPlayers());
        for (final String group : wanted.getGroups()) {
            domain.addGroup(group);
        }
        for (final UUID player : List.copyOf(domain.getPlayers())) {
            if (!wanted.containsPlayer(player)) {
                domain.removePlayer(player);
            }
        }
        for (final String group : List.copyOf(domain.getGroups())) {
            if (!wanted.containsGroup(group)) {
                domain.removeGroup(group);
            }
        }
    }
}

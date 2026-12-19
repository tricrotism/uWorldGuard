package com.tricrotism.uworldguard.integration;

import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import com.tricrotism.uworldguard.wgcompat.RegionAdapters;
import com.tricrotism.uworldguard.wgcompat.WrappedRegionSet;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * WorldGuard API answers that must match WorldGuard 7: region removal, multi-value queries and
 * flags uWorldGuard splits in two.
 */
class CompatWgParityTest {

    private final RegionManager manager = new RegionManager();

    private ProtectedCuboidRegion add(final String id, final int priority, final String timeLock) {
        final ProtectedCuboidRegion region =
            new ProtectedCuboidRegion(id, BlockVector3.at(0, 0, 0), BlockVector3.at(15, 255, 15));
        region.setPriority(priority);
        if (timeLock != null) {
            region.setFlag(com.tricrotism.uworldguard.flags.Flags.TIME_LOCK, timeLock);
        }
        manager.addRegion(region);
        return region;
    }

    @Test
    void removingAMissingRegionGivesAnEmptySet() {
        final com.sk89q.worldguard.protection.managers.RegionManager compat =
            new com.sk89q.worldguard.protection.managers.RegionManager(manager, "world");
        final Set<com.sk89q.worldguard.protection.regions.ProtectedRegion> removed = compat.removeRegion("nope");
        assertNotNull(removed);
        assertTrue(removed.isEmpty());
    }

    @Test
    void removingARegionRemovesItsChildrenByDefault() {
        final ProtectedCuboidRegion parent = add("parent", 0, null);
        final ProtectedCuboidRegion child = add("child", 0, null);
        child.setParent(parent);
        final com.sk89q.worldguard.protection.managers.RegionManager compat =
            new com.sk89q.worldguard.protection.managers.RegionManager(manager, "world");

        assertEquals(2, compat.removeRegion("parent").size());
        assertNull(manager.getRegion("child"));
    }

    @Test
    void queryAllValuesStopsBelowTheHighestPriorityThatSetOne() {
        add("a", 10, "1000");
        add("b", 10, "2000");
        add("low", 0, "3000");
        final WrappedRegionSet set = WrappedRegionSet.of(manager.getApplicableRegions(3, 64, 3), manager);

        final Collection<String> values = set.queryAllValues(null, Flags.TIME_LOCK);

        assertEquals(2, values.size());
        assertFalse(values.contains("3000"));
    }

    @Test
    void queryAllValuesIsEmptyWhenNothingIsSetAndTheFlagHasNoDefault() {
        add("a", 0, null);
        final WrappedRegionSet set = WrappedRegionSet.of(manager.getApplicableRegions(3, 64, 3), manager);

        assertEquals(List.of(), List.copyOf(set.queryAllValues(null, Flags.TIME_LOCK)));
    }

    @Test
    void blockTramplingThroughTheApiCoversCropsAndEggs() {
        final ProtectedCuboidRegion plot = add("plot", 0, null);

        RegionAdapters.region(plot, manager).setFlag(Flags.TRAMPLE_BLOCKS, StateFlag.State.DENY);

        assertEquals(State.DENY, plot.getFlag(com.tricrotism.uworldguard.flags.Flags.CROP_TRAMPLE));
        assertEquals(State.DENY, plot.getFlag(com.tricrotism.uworldguard.flags.Flags.EGG_TRAMPLE));
    }
}

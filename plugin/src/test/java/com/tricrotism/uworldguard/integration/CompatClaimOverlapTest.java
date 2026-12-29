package com.tricrotism.uworldguard.integration;

import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.protection.ApplicableRegionSet;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.GlobalProtectedRegion;
import com.sk89q.worldguard.protection.regions.ProtectedCuboidRegion;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.tricrotism.uworldguard.region.Membership;
import com.tricrotism.uworldguard.wgcompat.RegionAdapters;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The two WorldGuard calls claim plugins make before creating a region, against a scan of every region.
 */
class CompatClaimOverlapTest {

    private final com.tricrotism.uworldguard.region.RegionManager engine =
        new com.tricrotism.uworldguard.region.RegionManager();
    private final RegionManager compat = RegionAdapters.manager(engine, "world");
    private final UUID uuid = new UUID(1, 1);
    private final LocalPlayer player = (LocalPlayer) Proxy.newProxyInstance(LocalPlayer.class.getClassLoader(),
        new Class<?>[]{LocalPlayer.class}, (_, method, _) -> method.getName().equals("getUniqueId") ? uuid : null);

    @AfterEach
    void restoreMembership() {
        Membership.set(true);
    }

    private static ProtectedCuboidRegion box(final String id, final int x, final int z, final int width) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(x, 0, z), BlockVector3.at(x + width - 1, 255, z + width - 1));
    }

    @Test
    void aFreeBoxInALoadedWorldOverlapsNothing() {
        final GlobalProtectedRegion global = new GlobalProtectedRegion("__global__");
        global.setFlag(Flags.PVP, StateFlag.State.DENY);
        compat.addRegion(global);
        compat.addRegion(box("near", 0, 0, 5));

        for (final int width : new int[]{10, 41, 5000}) {
            final ProtectedRegion claim = box("claim", 9000, 9000, width);
            final ApplicableRegionSet set = compat.getApplicableRegions(claim);

            assertEquals(0, set.size(), "width " + width);
            assertFalse(compat.overlapsUnownedRegion(claim, player), "width " + width);
            assertEquals(StateFlag.State.DENY, set.queryState(null, Flags.PVP), "the global region still supplies its flags");
        }
    }

    @Test
    void noLandIsFreeInALockedWorld() {
        final com.tricrotism.uworldguard.region.RegionManager locked =
            com.tricrotism.uworldguard.region.RegionManager.uwgLocked("This world");
        final RegionManager stoodIn = RegionAdapters.manager(locked, "locked");

        for (final int width : new int[]{1, 10, 41, 5000}) {
            final ProtectedRegion claim = box("claim", 9000, -9000, width);

            assertEquals(1, stoodIn.getApplicableRegions(claim).size(), "width " + width);
            assertTrue(stoodIn.overlapsUnownedRegion(claim, player), "width " + width);
            assertThrows(IllegalStateException.class, () -> stoodIn.addRegion(claim));
        }
        assertThrows(IllegalStateException.class, () -> stoodIn.removeRegion("__locked__"));
        assertEquals(2, locked.size());
    }

    @Test
    void onlyTheSameInstanceIsLeftOut() {
        final ProtectedCuboidRegion plot = box("plot", 0, 0, 41);
        compat.addRegion(plot);

        assertEquals(0, compat.getApplicableRegions(plot).size());
        assertFalse(compat.overlapsUnownedRegion(plot, player));

        final ProtectedCuboidRegion sameId = box("plot", 0, 0, 41);
        assertSame(plot, compat.getApplicableRegions(sameId).iterator().next());
        assertTrue(compat.overlapsUnownedRegion(sameId, player));
    }

    @Test
    void ownershipThroughAParentCountsUntilTrustIsOff() {
        final ProtectedCuboidRegion town = box("town", 5000, 5000, 10);
        town.getOwners().addPlayer(uuid);
        final ProtectedCuboidRegion plot = box("plot", 0, 0, 41);
        compat.addRegion(town);
        compat.addRegion(plot);
        final ProtectedCuboidRegion claim = box("claim", 20, 20, 41);
        assertTrue(compat.overlapsUnownedRegion(claim, player));

        assertDoesNotThrow(() -> plot.setParent(town));
        assertFalse(compat.overlapsUnownedRegion(claim, player));

        Membership.set(false);
        assertTrue(compat.overlapsUnownedRegion(claim, player));
    }

    @Test
    void aRegionOfAnotherWorldIsCheckedByItsBounds() {
        final RegionManager other = RegionAdapters.manager(new com.tricrotism.uworldguard.region.RegionManager(), "other");
        final ProtectedCuboidRegion elsewhere = box("plot", 0, 0, 41);
        other.addRegion(elsewhere);
        final ProtectedCuboidRegion here = box("here", 30, 30, 41);
        compat.addRegion(here);

        assertEquals(List.of(here), List.copyOf(compat.getApplicableRegions(elsewhere).getRegions()));
        assertSame(engine, here.uwgManager());
    }

    @Test
    void randomClaimsMatchAScanInTheSameOrder() {
        final Random random = new Random(17);
        compat.addRegion(new GlobalProtectedRegion("__global__"));
        final List<ProtectedRegion> live = new ArrayList<>();
        for (int i = 0; i < 1500; i++) {
            final ProtectedCuboidRegion region = box("r" + i, random.nextInt(6000) - 3000, random.nextInt(6000) - 3000,
                1 + random.nextInt(i % 50 == 0 ? 3000 : 60));
            region.setPriority(random.nextInt(4));
            if (random.nextInt(3) > 0) {
                region.getOwners().addPlayer(uuid);
            }
            compat.addRegion(region);
            live.add(region);
        }
        for (int i = 0; i < 3000; i++) {
            final ProtectedRegion claim = i % 4 == 0 ? live.get(random.nextInt(live.size()))
                : box("claim", random.nextInt(8000) - 4000, random.nextInt(8000) - 4000,
                    1 + random.nextInt(i % 25 == 1 ? 5000 : 80));
            final List<ProtectedRegion> expected = new ArrayList<>();
            boolean unowned = false;
            for (final ProtectedRegion region : live) {
                if (region != claim && overlaps(region, claim)) {
                    expected.add(region);
                    unowned |= !region.isOwner(uuid);
                }
            }
            expected.sort(null);

            assertEquals(expected, List.copyOf(compat.getApplicableRegions(claim).getRegions()));
            assertEquals(unowned, compat.overlapsUnownedRegion(claim, player));
        }
    }

    private static boolean overlaps(final ProtectedRegion a, final ProtectedRegion b) {
        final BlockVector3 aMin = a.getMinimumPoint();
        final BlockVector3 aMax = a.getMaximumPoint();
        final BlockVector3 bMin = b.getMinimumPoint();
        final BlockVector3 bMax = b.getMaximumPoint();
        return aMax.x() >= bMin.x() && aMin.x() <= bMax.x()
            && aMax.y() >= bMin.y() && aMin.y() <= bMax.y()
            && aMax.z() >= bMin.z() && aMin.z() <= bMax.z();
    }
}

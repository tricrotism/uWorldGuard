package com.tricrotism.uworldguard.gui;

import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Which regions the menu lists and in what order, against filtering and sorting the whole world.
 */
class RegionMenuListTest {

    private static ProtectedRegion region(final String id) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(0, 0, 0), BlockVector3.at(5, 5, 5));
    }

    private static List<ProtectedRegion> expected(final RegionManager manager, final String search) {
        final List<ProtectedRegion> regions = new ArrayList<>(manager.getRegions());
        regions.removeIf(region -> !region.getId().toLowerCase(Locale.ROOT).contains(search));
        regions.sort(Comparator.comparing(region -> region.getId().toLowerCase(Locale.ROOT)));
        return regions;
    }

    @Test
    void listsTheSameRegionsInTheSameOrder() {
        final String[] stems = {"claim-", "Claim_", "shop", "0", "_", "-", "é", "É-", "ß", "ж", "ı", "I", "ſ", "S", "µ", "İ"};
        for (int seed = 0; seed < 60; seed++) {
            final Random random = new Random(seed);
            final RegionManager manager = new RegionManager();
            for (int round = 0; round < 20; round++) {
                for (int i = 0; i < 20; i++) {
                    final int known = round < 10 ? 6 : stems.length;
                    final String id = stems[random.nextInt(known)] + random.nextInt(60);
                    if (random.nextInt(4) == 0) {
                        manager.removeRegion(id);
                    } else {
                        manager.addRegion(region(id));
                    }
                }
                for (final String search : List.of("", "1", "claim", "é", "i", "nothing")) {
                    assertEquals(expected(manager, search), RegionMenu.listed(manager, search), "seed " + seed + " '" + search + "'");
                }
            }
        }
    }

    @Test
    void anOpenMenuKeepsItsRegions() {
        final RegionManager manager = new RegionManager();
        for (int i = 0; i < 100; i++) {
            manager.addRegion(region("r" + i));
        }
        final List<ProtectedRegion> open = RegionMenu.listed(manager, "");
        final List<ProtectedRegion> copy = List.copyOf(open);

        manager.removeRegion("r5");
        manager.addRegion(region("a"));
        RegionMenu.listed(manager, "");

        assertEquals(copy, open);
    }
}

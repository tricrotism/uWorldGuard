package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The id order behind completion, the list and the menu, against sorting the manager's own regions,
 * through every kind of edit and from several threads.
 */
class RegionOrderTest {

    private static final String[] STEMS = {
        "claim-", "Claim-", "CLAIM_", "shop", "Shop", "z", "0", "9-", "_", "-", "é", "É", "ß", "ж", "Ж", "ı", "i", "I", "ſ", "s", "µ", "μ", "İ"
    };

    private static ProtectedRegion region(final String id) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(0, 0, 0), BlockVector3.at(5, 5, 5));
    }

    private static List<ProtectedRegion> sortedNow(final RegionManager manager) {
        final List<ProtectedRegion> all = new ArrayList<>(manager.getRegions());
        all.sort(Comparator.comparing(ProtectedRegion::getId,
            String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder())));
        return all;
    }

    private static void edit(final RegionManager manager, final Random random, final int ids) {
        final String id = STEMS[random.nextInt(STEMS.length)] + random.nextInt(ids);
        switch (random.nextInt(5)) {
            case 0, 1 -> manager.addRegion(region(id));
            case 2 -> manager.addRegionIfAbsent(region(id));
            case 3 -> manager.redefineRegion(region(id));
            default -> manager.removeRegion(id);
        }
    }

    @Test
    void matchesAFullSortThroughRandomEdits() {
        for (int seed = 0; seed < 40; seed++) {
            final Random random = new Random(seed);
            final RegionManager manager = new RegionManager();
            for (int round = 0; round < 100; round++) {
                for (int i = random.nextInt(30); i > 0; i--) {
                    edit(manager, random, 40);
                }
                assertEquals(sortedNow(manager), manager.uwgRegionsById(), "seed " + seed + " round " + round);
            }
        }
    }

    @Test
    void aBulkImportWithNobodyReadingIsNotMissed() {
        final RegionManager manager = new RegionManager();
        manager.addRegion(region("first"));
        assertEquals(1, manager.uwgRegionsById().size());

        for (int i = 0; i < 10_000; i++) {
            manager.addRegion(region("import-" + i));
        }
        assertEquals(sortedNow(manager), manager.uwgRegionsById());

        manager.addRegion(region("last"));
        manager.removeRegion("IMPORT-77");
        assertEquals(sortedNow(manager), manager.uwgRegionsById());
    }

    @Test
    void aSnapshotDoesNotChangeAfterwards() {
        final RegionManager manager = new RegionManager();
        for (int i = 0; i < 50; i++) {
            manager.addRegion(region("r" + i));
        }
        final List<ProtectedRegion> held = manager.uwgRegionsById();
        final List<ProtectedRegion> copy = List.copyOf(held);

        manager.addRegion(region("r0a"));
        manager.removeRegion("r1");
        manager.redefineRegion(region("R2"));
        manager.uwgRegionsById();

        assertEquals(copy, held);
        assertThrows(UnsupportedOperationException.class, () -> held.set(0, region("x")));
    }

    @Test
    void anEditIsInTheNextSnapshotWhileOtherThreadsEditAndRead() throws InterruptedException {
        final RegionManager manager = new RegionManager();
        for (int i = 0; i < 2_000; i++) {
            manager.addRegion(region("base-" + i));
        }
        final AtomicBoolean stop = new AtomicBoolean();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            final int who = t;
            threads.add(Thread.ofPlatform().start(() -> {
                try {
                    final Random random = new Random(who);
                    for (int i = 0; !stop.get(); i++) {
                        final ProtectedRegion mine = region("own-" + who + "-" + random.nextInt(50));
                        manager.addRegion(mine);
                        assertTrue(manager.uwgRegionsById().contains(mine), "added region missing");
                        manager.removeRegion(mine.getId());
                        assertFalse(manager.uwgRegionsById().contains(mine), "removed region still listed");
                        if (i % 50 == 0) {
                            for (int k = 0; k < 1_500; k++) {
                                manager.addRegion(region("bulk-" + who + "-" + k));
                            }
                        }
                    }
                } catch (final Throwable e) {
                    failure.compareAndSet(null, e);
                }
            }));
        }
        Thread.sleep(2_000);
        stop.set(true);
        for (final Thread thread : threads) {
            thread.join();
        }

        assertNull(failure.get(), () -> String.valueOf(failure.get()));
        assertEquals(sortedNow(manager), manager.uwgRegionsById());
    }
}

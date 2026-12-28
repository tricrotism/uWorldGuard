package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.flags.StateFlag;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Box queries of every width against a scan of every region, while regions come, go and move.
 */
class RegionBoxQueryTest {

    private static ProtectedCuboidRegion cuboid(final String id, final int x1, final int z1, final int x2, final int z2) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(x1, 0, z1), BlockVector3.at(x2, 255, z2));
    }

    private static ProtectedRegion random(final String id, final Random random) {
        final int x = random.nextInt(6000) - 3000;
        final int y = random.nextInt(200);
        final int z = random.nextInt(6000) - 3000;
        final int span = random.nextInt(12) == 0 ? 3000 : 90;
        final ProtectedRegion region = random.nextInt(5) == 0
            ? new ProtectedSphereRegion(id, x, y, z, 1 + random.nextInt(40), 1 + random.nextInt(40), 1 + random.nextInt(40))
            : new ProtectedCuboidRegion(id, BlockVector3.at(x, y, z),
                BlockVector3.at(x + random.nextInt(span), y + random.nextInt(60), z + random.nextInt(span)));
        region.setPriority(random.nextInt(5));
        return region;
    }

    private static Set<ProtectedRegion> scan(final RegionManager manager, final BlockVector3 lo, final BlockVector3 hi) {
        final Set<ProtectedRegion> found = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final ProtectedRegion region : manager.getRegions()) {
            final BlockVector3 min = region.getMinimumPoint();
            final BlockVector3 max = region.getMaximumPoint();
            if (!(region instanceof GlobalProtectedRegion)
                && max.x() >= lo.x() && min.x() <= hi.x() && max.y() >= lo.y() && min.y() <= hi.y()
                && max.z() >= lo.z() && min.z() <= hi.z()) {
                found.add(region);
            }
        }
        return found;
    }

    private static void assertMatchesScan(final RegionManager manager, final BlockVector3 lo, final BlockVector3 hi) {
        final List<ProtectedRegion> hits = manager.getRegionsIntersecting(hi, lo);
        final Set<ProtectedRegion> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
        distinct.addAll(hits);
        assertEquals(hits.size(), distinct.size(), "each region is reported once");
        assertEquals(scan(manager, lo, hi), distinct, "box " + lo + " to " + hi);
        for (int i = 1; i < hits.size(); i++) {
            assertTrue(hits.get(i - 1).getPriority() >= hits.get(i).getPriority(), "highest priority first");
        }
    }

    @Test
    void boxesOfEveryWidthMatchAScanBetweenEdits() {
        final RegionManager manager = new RegionManager();
        final Random random = new Random(23);
        manager.addRegion(new GlobalProtectedRegion());
        for (int i = 0; i < 1200; i++) {
            manager.addRegion(random("r" + i, random));
        }
        final int[] widths = {1, 16, 41, 64, 200, 1000, 5000, 60_000_000};
        for (int round = 0; round < 4000; round++) {
            final String id = "r" + random.nextInt(1400);
            switch (random.nextInt(6)) {
                case 0 -> manager.removeRegion(id);
                case 1 -> manager.redefineRegion(random(id, random));
                case 2 -> manager.addRegion(random(id, random));
                case 3 -> manager.addRegionIfAbsent(random(id, random));
                default -> {
                }
            }
            final int width = widths[random.nextInt(widths.length)];
            final int x = random.nextInt(8000) - 4000;
            final int y = random.nextInt(300) - 20;
            final int z = random.nextInt(8000) - 4000;
            assertMatchesScan(manager, BlockVector3.at(x, y, z),
                BlockVector3.at(x + width - 1, y + random.nextInt(100), z + width - 1));
        }
        assertMatchesScan(manager, BlockVector3.at(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE),
            BlockVector3.at(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    /**
     * Whichever shape a region has at the moment of the query, it overlaps the box, so no answer may
     * leave it out. The shapes sit in different grid cells, and one is wide enough for the large list.
     */
    @Test
    @Timeout(60)
    void aRegionRedefinedDuringAQueryIsNeverMissed() throws InterruptedException {
        final RegionManager manager = new RegionManager();
        for (int i = 0; i < 2000; i++) {
            manager.addRegion(cuboid("far" + i, 20_000 + i * 20, 20_000, 20_010 + i * 20, 20_010));
        }
        final ProtectedRegion[][] shapes = {
            {cuboid("claim", 0, 0, 10, 10)}, {cuboid("claim", 600, 600, 610, 610)}, {cuboid("claim", -900, 300, 900, 310)}
        };
        manager.addRegion(cuboid("claim", 0, 0, 10, 10));
        final AtomicBoolean stop = new AtomicBoolean();
        final AtomicReference<@Nullable String> wrong = new AtomicReference<>();
        final Thread[] readers = new Thread[2];
        for (int t = 0; t < readers.length; t++) {
            readers[t] = Thread.ofPlatform().start(() -> {
                while (!stop.get()) {
                    int found = 0;
                    for (final ProtectedRegion region : manager.getRegionsIntersecting(
                        BlockVector3.at(0, 0, 0), BlockVector3.at(610, 255, 610))) {
                        found += region.getId().equals("claim") ? 1 : 0;
                    }
                    if (found != 1) {
                        wrong.set("found the region " + found + " times");
                    }
                }
            });
        }
        final long end = System.nanoTime() + 1_500_000_000L;
        for (int i = 0; System.nanoTime() < end && wrong.get() == null; i++) {
            final ProtectedRegion shape = shapes[i % shapes.length][0];
            manager.redefineRegion(cuboid("claim", shape.getMinimumPoint().x(), shape.getMinimumPoint().z(),
                shape.getMaximumPoint().x(), shape.getMaximumPoint().z()));
        }
        stop.set(true);
        for (final Thread reader : readers) {
            reader.join();
        }
        assertNull(wrong.get());
    }

    /**
     * Racing edits of one id have to reach the grid in the order they reached the map, or it keeps a
     * region the world no longer holds.
     */
    @Test
    @Timeout(60)
    void racingEditsOfOneIdLeaveNoRegionBehind() throws InterruptedException {
        final RegionManager manager = new RegionManager();
        for (int i = 0; i < 200; i++) {
            manager.addRegion(cuboid("far" + i, 20_000 + i * 20, 20_000, 20_010 + i * 20, 20_010));
        }
        manager.getApplicableRegions(0, 64, 0);
        final Thread[] editors = new Thread[4];
        for (int t = 0; t < editors.length; t++) {
            final int seed = t;
            editors[t] = Thread.ofPlatform().start(() -> {
                final Random random = new Random(seed);
                for (int i = 0; i < 60_000; i++) {
                    final int x = random.nextInt(4) * 100;
                    switch (random.nextInt(3)) {
                        case 0 -> manager.removeRegion("claim");
                        case 1 -> manager.redefineRegion(cuboid("claim", x, 0, x + 80, 80));
                        default -> manager.addRegion(cuboid("claim", x, 0, x + 80, 80));
                    }
                }
            });
        }
        for (final Thread editor : editors) {
            editor.join();
        }
        assertMatchesScan(manager, BlockVector3.at(0, 0, 0), BlockVector3.at(400, 255, 90));
    }

    /**
     * Reports every region it holds, the global one included, as a backend may while an edit is queued.
     */
    private static final class LooseIndex implements SpatialIndex {
        private final Map<String, ProtectedRegion> known = new HashMap<>();

        @Override
        public void put(final ProtectedRegion region) {
            known.put(region.getId(), region);
        }

        @Override
        public void remove(final ProtectedRegion region) {
            known.remove(region.getId());
        }

        @Override
        public List<ProtectedRegion> candidatesAt(final int x, final int y, final int z) {
            return new ArrayList<>(known.values());
        }

        @Override
        public List<ProtectedRegion> intersecting(
            final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ
        ) {
            return List.copyOf(known.values());
        }

        @Override
        public @Nullable State stateAcross(
            final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ,
            final StateFlag flag, final boolean groups
        ) {
            return null;
        }
    }

    @Test
    void anIndexThatOverReportsIsFiltered() {
        final RegionManager manager = new RegionManager();
        manager.uwgUseIndex(new LooseIndex());
        final Random random = new Random(29);
        manager.addRegion(new GlobalProtectedRegion());
        for (int i = 0; i < 200; i++) {
            manager.addRegion(random("r" + i, random));
        }
        for (int i = 0; i < 1000; i++) {
            final int x = random.nextInt(8000) - 4000;
            final int z = random.nextInt(8000) - 4000;
            final int width = 1 + random.nextInt(600);
            assertMatchesScan(manager, BlockVector3.at(x, 0, z), BlockVector3.at(x + width, 100, z + width));
        }
    }
}

package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A polygon answers for every column as a walk over its whole outline does.
 */
class PolygonContainsTest {

    private static final int WORLD_EDGE = 30_000_000;

    @Test
    void randomOutlinesMatchTheFullWalk() {
        final Random random = new Random(7);
        for (int round = 0; round < 3_000; round++) {
            final int corners = 3 + random.nextInt(round % 20 == 0 ? 600 : 45);
            final int width = 1 + random.nextInt(60);
            final int depth = 1 + random.nextInt(round % 3 == 0 ? 2_000 : 60);
            final int[][] outline = new int[corners][];
            for (int i = 0; i < corners; i++) {
                final int[] corner = {random.nextInt(width), random.nextInt(depth) - depth / 2};
                switch (i == 0 ? 0 : random.nextInt(8)) {
                    case 1, 2 -> corner[1] = outline[i - 1][1];
                    case 3, 4 -> corner[0] = outline[i - 1][0];
                    case 5 -> outline[i] = outline[random.nextInt(i)];
                    default -> {
                    }
                }
                if (outline[i] == null) {
                    outline[i] = corner;
                }
            }
            assertMatches(outline, random);
        }
    }

    @Test
    void starsSpiralsAndZigzagsMatchTheFullWalk() {
        final Random random = new Random(8);
        for (final int corners : new int[]{3, 4, 5, 8, 20, 100, 1_000, 10_000}) {
            final int[][] star = new int[corners][];
            final int[][] spiral = new int[corners][];
            final int[][] zigzag = new int[corners][];
            for (int i = 0; i < corners; i++) {
                final double angle = 2 * Math.PI * i / corners;
                final double starRadius = i % 2 == 0 ? 500 : 200;
                star[i] = new int[]{(int) (starRadius * Math.cos(angle)), (int) (starRadius * Math.sin(angle))};
                final double turn = 8 * angle;
                spiral[i] = new int[]{(int) (60 * turn * Math.cos(turn)), (int) (60 * turn * Math.sin(turn))};
                zigzag[i] = new int[]{i, i % 2 == 0 ? 0 : 1_000_000};
            }
            assertMatches(star, random);
            assertMatches(spiral, random);
            assertMatches(zigzag, random);
        }
    }

    @Test
    void outlinesAtTheLimitsMatchTheFullWalk() {
        final Random random = new Random(9);
        for (int round = 0; round < 500; round++) {
            for (final int limit : new int[]{WORLD_EDGE, Integer.MAX_VALUE}) {
                final int[][] outline = new int[3 + random.nextInt(60)][];
                for (int i = 0; i < outline.length; i++) {
                    outline[i] = new int[]{farCoordinate(random, limit), farCoordinate(random, limit)};
                }
                assertMatches(outline, random);
            }
        }
    }

    @Test
    void threadsThatAskFirstAtTheSameTimeAgree() throws Exception {
        final int threads = 8;
        final Random random = new Random(10);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int round = 0; round < 200; round++) {
                final int[][] outline = new int[300][];
                for (int i = 0; i < outline.length; i++) {
                    outline[i] = new int[]{random.nextInt(200), random.nextInt(200)};
                }
                final ProtectedPolygonRegion region = region(outline);
                final CountDownLatch start = new CountDownLatch(1);
                final List<Future<?>> askers = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    final int x = 20 * t;
                    askers.add(pool.submit(() -> {
                        start.await();
                        for (int z = -1; z <= 200; z++) {
                            assertEquals(fullWalk(outline, x, z), region.contains(x, 64, z));
                        }
                        return null;
                    }));
                }
                start.countDown();
                for (final Future<?> asker : askers) {
                    asker.get();
                }
            }
        }
    }

    private static int farCoordinate(final Random random, final int limit) {
        return switch (random.nextInt(4)) {
            case 0 -> limit - random.nextInt(3);
            case 1 -> -limit + random.nextInt(3);
            case 2 -> random.nextInt(200) - 100;
            default -> (int) (random.nextDouble(-1, 1) * limit);
        };
    }

    private static void assertMatches(final int[][] outline, final Random random) {
        final ProtectedPolygonRegion region = region(outline);
        final BlockVector3 min = region.getMinimumPoint();
        final BlockVector3 max = region.getMaximumPoint();
        final int step = Math.max(1, outline.length / 50);
        for (int i = random.nextInt(step); i < outline.length; i += step) {
            final int[] a = outline[i];
            final int[] b = outline[(i + 1) % outline.length];
            final double along = random.nextDouble();
            assertAround(region, outline, a[0], a[1]);
            assertAround(region, outline,
                (int) (a[0] + along * ((double) b[0] - a[0])), (int) (a[1] + along * ((double) b[1] - a[1])));
        }
        for (int i = 0; i < 100; i++) {
            assertSame(region, outline,
                (int) random.nextLong((long) min.x() - 2, (long) max.x() + 3),
                (int) random.nextLong((long) min.z() - 2, (long) max.z() + 3));
        }
    }

    private static void assertAround(
        final ProtectedPolygonRegion region, final int[][] outline, final int x, final int z
    ) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                assertSame(region, outline, x + dx, z + dz);
            }
        }
    }

    private static void assertSame(
        final ProtectedPolygonRegion region, final int[][] outline, final int x, final int z
    ) {
        assertEquals(fullWalk(outline, x, z), region.contains(x, 64, z),
            () -> outline.length + " corners at " + x + "," + z);
    }

    private static ProtectedPolygonRegion region(final int[][] outline) {
        final List<BlockVector3> points = new ArrayList<>(outline.length);
        for (final int[] corner : outline) {
            points.add(BlockVector3.at(corner[0], 0, corner[1]));
        }
        return new ProtectedPolygonRegion("polygon", points, 0, 255);
    }

    private static boolean fullWalk(final int[][] outline, final int x, final int z) {
        boolean inside = false;
        for (int i = 0, j = outline.length - 1; i < outline.length; j = i++) {
            final int xi = outline[i][0];
            final int zi = outline[i][1];
            final int xj = outline[j][0];
            final int zj = outline[j][1];
            if (x >= Math.min(xi, xj) && x <= Math.max(xi, xj) && z >= Math.min(zi, zj) && z <= Math.max(zi, zj)
                && (long) (x - xi) * (zj - zi) == (long) (z - zi) * (xj - xi)) {
                return true;
            }
            if ((zi > z) != (zj > z) && x < (double) (xj - xi) * (z - zi) / (zj - zi) + xi) {
                inside = !inside;
            }
        }
        return inside;
    }
}

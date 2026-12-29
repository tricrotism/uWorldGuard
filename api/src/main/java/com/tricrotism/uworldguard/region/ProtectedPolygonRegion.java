package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.util.BlockVector3;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * A 2D polygon footprint (X/Z) extruded between a minimum and maximum Y.
 */
@NullMarked
public final class ProtectedPolygonRegion extends ProtectedRegion {

    private final int[] pointsX;
    private final int[] pointsZ;
    private final int minY;
    private final int maxY;
    private final BlockVector3 min;
    private final BlockVector3 max;
    private @Nullable EdgeBands edgeBands;

    public ProtectedPolygonRegion(final String id, final List<BlockVector3> points, final int minY, final int maxY) {
        super(id);
        if (points.size() < 3) {
            throw new IllegalArgumentException("Polygon needs at least 3 points");
        }
        final int n = points.size();
        this.pointsX = new int[n];
        this.pointsZ = new int[n];
        int loX = Integer.MAX_VALUE;
        int loZ = Integer.MAX_VALUE;
        int hiX = Integer.MIN_VALUE;
        int hiZ = Integer.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            final BlockVector3 p = points.get(i);
            pointsX[i] = p.x();
            pointsZ[i] = p.z();
            loX = Math.min(loX, p.x());
            loZ = Math.min(loZ, p.z());
            hiX = Math.max(hiX, p.x());
            hiZ = Math.max(hiZ, p.z());
        }
        this.minY = Math.min(minY, maxY);
        this.maxY = Math.max(minY, maxY);
        this.min = BlockVector3.at(loX, this.minY, loZ);
        this.max = BlockVector3.at(hiX, this.maxY, hiZ);
    }

    @Override
    public RegionType getType() {
        return RegionType.POLYGON;
    }

    @Override
    public boolean contains(final int x, final int y, final int z) {
        if (y < minY || y > maxY || z < min.z() || z > max.z()) {
            return false;
        }
        EdgeBands bands = edgeBands;
        if (bands == null) {
            bands = new EdgeBands(pointsZ, min.z(), max.z());
            edgeBands = bands;
        }
        final int[] edges = bands.edges;
        final int band = EdgeBands.bandOf(z, min.z(), bands.shift);
        final int end = bands.starts[band + 1];
        // Even-odd ray casting in the X/Z plane, with the outline itself counted as inside.
        boolean inside = false;
        for (int k = bands.starts[band]; k < end; k++) {
            final int i = edges[k];
            final int j = (i == 0 ? pointsX.length : i) - 1;
            final int xi = pointsX[i];
            final int zi = pointsZ[i];
            final int xj = pointsX[j];
            final int zj = pointsZ[j];
            if (onEdge(x, z, xi, zi, xj, zj)) {
                return true;
            }
            if ((zi > z) != (zj > z)) {
                final double crossX = (double) (xj - xi) * (z - zi) / (zj - zi) + xi;
                if (x < crossX) {
                    inside = !inside;
                }
            }
        }
        return inside;
    }

    /**
     * Whether the column at {@code x,z} lies on the segment between two vertices.
     *
     * <p>Ray casting alone treats the outline as half-open: it accepts the low-X and low-Z sides of a
     * footprint and rejects the opposite two, so the whole {@code x == maxX} column and
     * {@code z == maxZ} row of a polygon region read as wilderness while
     * {@link #getMaximumPoint()} still reports them as in bounds. WorldGuard counts a point on the
     * outline as contained, and so does this.
     */
    private static boolean onEdge(
        final int x, final int z, final int xi, final int zi, final int xj, final int zj
    ) {
        if (x < Math.min(xi, xj) || x > Math.max(xi, xj)
            || z < Math.min(zi, zj) || z > Math.max(zi, zj)) {
            return false;
        }
        return (long) (x - xi) * (zj - zi) == (long) (z - zi) * (xj - xi);
    }

    @Override
    public BlockVector3 getMinimumPoint() {
        return min;
    }

    @Override
    public BlockVector3 getMaximumPoint() {
        return max;
    }

    /**
     * The footprint vertices (Y set to the region's minimum) — used for persistence.
     */
    public List<BlockVector3> getPoints() {
        final List<BlockVector3> points = new ArrayList<>(pointsX.length);
        for (int i = 0; i < pointsX.length; i++) {
            points.add(BlockVector3.at(pointsX[i], minY, pointsZ[i]));
        }
        return points;
    }

    /**
     * The edges that reach each band of {@code 1 << shift} Z rows, so a lookup tests only the edges near
     * its row. An edge is known by the corner it ends at. Bands get taller until there are at most as many
     * as corners and at most {@link #MAX_ENTRIES_PER_CORNER} entries per corner, which bounds the memory
     * for any outline.
     *
     * <p>Built on the first lookup. Every field is final, so threads that race there may each build one,
     * but none can see it half built.
     */
    private static final class EdgeBands {

        private static final int MAX_ENTRIES_PER_CORNER = 4;

        private final int shift;
        private final int[] starts;
        private final int[] edges;

        EdgeBands(final int[] pointsZ, final int minZ, final int maxZ) {
            final int n = pointsZ.length;
            int s = 0;
            while ((long) maxZ - minZ >> s >= n) {
                s++;
            }
            long entries = countEntries(pointsZ, minZ, s);
            while (entries > (long) MAX_ENTRIES_PER_CORNER * n) {
                entries = countEntries(pointsZ, minZ, ++s);
            }
            final int bands = bandOf(maxZ, minZ, s) + 1;
            final int[] from = new int[bands + 1];
            for (int i = 0, j = n - 1; i < n; j = i++) {
                final int last = bandOf(Math.max(pointsZ[i], pointsZ[j]), minZ, s);
                for (int band = bandOf(Math.min(pointsZ[i], pointsZ[j]), minZ, s); band <= last; band++) {
                    from[band]++;
                }
            }
            for (int band = 1; band <= bands; band++) {
                from[band] += from[band - 1];
            }
            final int[] list = new int[(int) entries];
            for (int i = 0, j = n - 1; i < n; j = i++) {
                final int last = bandOf(Math.max(pointsZ[i], pointsZ[j]), minZ, s);
                for (int band = bandOf(Math.min(pointsZ[i], pointsZ[j]), minZ, s); band <= last; band++) {
                    list[--from[band]] = i;
                }
            }
            this.shift = s;
            this.starts = from;
            this.edges = list;
        }

        static int bandOf(final int z, final int minZ, final int shift) {
            return (int) ((long) z - minZ >> shift);
        }

        private static long countEntries(final int[] pointsZ, final int minZ, final int shift) {
            long entries = 0;
            for (int i = 0, j = pointsZ.length - 1; i < pointsZ.length; j = i++) {
                entries += Math.abs(bandOf(pointsZ[i], minZ, shift) - bandOf(pointsZ[j], minZ, shift)) + 1;
            }
            return entries;
        }
    }
}

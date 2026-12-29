package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.SpatialIndex;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Persistence backend for regions, one logical store per world. Implementations must be
 * safe to call off the main thread (loading/saving is done on the async scheduler).
 * The default is {@link YamlRegionStore}; a SQL backend is an optional, disabled-by-default
 * implementation behind this same interface.
 */
@NullMarked
public interface RegionStore {

    /**
     * Load all regions for a world into {@code manager}, which must be empty. A world nothing is stored
     * for has no regions. Anything that is stored and cannot be read completely has to throw, since the
     * world is then locked instead of opened without the missing regions, and never saved over them.
     */
    void load(String worldName, RegionManager manager) throws Exception;

    /**
     * Where a world's regions are stored, in words for a server admin who has to repair them.
     */
    default String location(final String worldName) {
        return "the region storage";
    }

    /**
     * What a world's file looked like at one moment, to tell whether somebody has changed it since.
     *
     * @param size         in bytes, or one of the two below
     * @param modified     when it was last written, in nanoseconds
     * @param provesItsEnd whether {@link #load} is sure to refuse the file when a part at its end is missing
     */
    record Stamp(long size, long modified, boolean provesItsEnd) {

        /**
         * There is no file, which {@link #load} takes for a new world.
         */
        public static final Stamp MISSING = new Stamp(-1, 0, false);
        /**
         * Nobody can tell whether there is one.
         */
        public static final Stamp UNREADABLE = new Stamp(-2, 0, false);
    }

    /**
     * A cheap look at the file a world's regions are in, or {@code null} for a backend without files.
     */
    default @Nullable Stamp stamp(final String worldName) {
        return null;
    }

    /**
     * Persist all regions currently in {@code manager}, whatever the backend holds already.
     */
    void save(String worldName, RegionManager manager) throws Exception;

    /**
     * The same for a world nobody marked as edited. A backend may skip the write when it holds exactly
     * these regions already. It has to compare them, since an edit made directly on a region's members
     * leaves no mark.
     */
    default void saveIfChanged(final String worldName, final RegionManager manager) throws Exception {
        save(worldName, manager);
    }

    /**
     * Whether the backend is known to hold exactly these regions already, so nothing is lost with a save
     * that failed. Only asked then, about a world nobody marked as edited.
     */
    default boolean holds(final String worldName, final RegionManager manager) throws Exception {
        return false;
    }

    /**
     * The index that should answer {@code manager}'s point lookups, or {@code null} to keep its own
     * chunk cache. Asked once per world load, after {@link #load} has filled the manager.
     */
    default @Nullable SpatialIndex index(final String worldName, final RegionManager manager) {
        return null;
    }

    /**
     * The world's manager is gone. Drop anything {@link #index} kept for it.
     */
    default void unload(final String worldName) {}

    /**
     * The worlds present at startup have loaded, so drop anything kept only to load them faster. Runs
     * off the main thread.
     */
    default void startupDone() {}

    /**
     * Whether the backend as a whole is not open. It then tells the console so itself, once for every
     * world, and the worlds do not each repeat it.
     */
    default boolean isDown() {
        return false;
    }

    /**
     * An admin asked for another try, so the next load must not be answered from an earlier failure.
     */
    default void retryNow() {}

    /**
     * The server is stopping and the final saves come next, so a save already running may take at most
     * {@code seconds} more. One that hangs would otherwise use up the time the final save of the same
     * world needs. Saves that begin later are not affected.
     */
    default void stopping(final long seconds) {}

    /**
     * Release anything the backend registered outside this plugin, after the final save. A file-backed
     * store holds nothing, so the default does nothing.
     */
    default void close() {}
}

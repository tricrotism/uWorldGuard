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
     * Load all regions for a world into {@code manager}, which must be empty.
     */
    void load(String worldName, RegionManager manager) throws Exception;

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
     * Release anything the backend registered outside this plugin, after the final save. A file-backed
     * store holds nothing, so the default does nothing.
     */
    default void close() {}
}

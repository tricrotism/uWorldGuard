package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionType;
import com.tricrotism.uworldguard.region.SpatialIndex;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Warns about a world that has no regions in the storage in use but has some in the other one, as every
 * world has after an admin changed {@code storage.type}. Such a world is open, since it looks like a new
 * one, and nothing else would say so. Nothing is moved, as a fresh start can be meant.
 */
@NullMarked
final class OtherStorageNotice implements RegionStore {

    private final RegionStore store;
    private final Logger log;
    private final Callable<@Nullable RegionStore> other;
    private final Set<String> told = ConcurrentHashMap.newKeySet();

    /**
     * @param other opens the storage that is not in use, or answers {@code null} when there is none.
     *              Asked only about a world without regions, and closed again each time
     */
    OtherStorageNotice(final RegionStore store, final Logger log, final Callable<@Nullable RegionStore> other) {
        this.store = store;
        this.log = log;
        this.other = other;
    }

    @Override
    public void load(final String worldName, final RegionManager manager) throws Exception {
        store.load(worldName, manager);
        if (holdsNothing(manager) && !told.contains(worldName)) {
            lookInTheOther(worldName);
        }
    }

    /**
     * A storage that is not in use may be broken or gone, which must not touch the world's own load.
     */
    private void lookInTheOther(final String worldName) {
        try {
            final RegionStore unused = other.call();
            if (unused == null) {
                return;
            }
            try {
                final RegionManager found = new RegionManager();
                unused.load(worldName, found);
                if (!holdsNothing(found) && told.add(worldName)) {
                    tell(worldName, found, unused.location(worldName));
                }
            } finally {
                unused.close();
            }
        } catch (final Exception e) {
            log.fine("Could not look for regions of world " + worldName + " in the storage that is not in use: " + e);
        }
    }

    private void tell(final String worldName, final RegionManager found, final String place) {
        final long regions = found.getRegions().stream().filter(region -> region.getType() != RegionType.GLOBAL).count();
        log.warning("World '" + worldName + "' has no regions, but " + (regions == 0 ? "settings for the whole world"
            : regions + (regions == 1 ? " region" : " regions")) + " for it " + (regions == 1 ? "is" : "are") + " stored in " + place + ". They are NOT in"
            + " force, because config.yml selects another storage. If you have changed storage.type, set it back, or"
            + " move the regions by hand as the README explains under Storage. If they are not wanted, delete them"
            + " there and this warning stops.");
    }

    private static boolean holdsNothing(final RegionManager manager) {
        for (final ProtectedRegion region : manager.getRegions()) {
            if (region.getType() != RegionType.GLOBAL || !region.getFlags().isEmpty() || !region.getUnresolvedFlags().isEmpty()
                || region.getOwners().size() > 0 || region.getMembers().size() > 0) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String location(final String worldName) {
        return store.location(worldName);
    }

    @Override
    public void save(final String worldName, final RegionManager manager) throws Exception {
        store.save(worldName, manager);
    }

    @Override
    public void saveIfChanged(final String worldName, final RegionManager manager) throws Exception {
        store.saveIfChanged(worldName, manager);
    }

    @Override
    public @Nullable SpatialIndex index(final String worldName, final RegionManager manager) {
        return store.index(worldName, manager);
    }

    @Override
    public void unload(final String worldName) {
        store.unload(worldName);
    }

    @Override
    public void startupDone() {
        store.startupDone();
    }

    @Override
    public boolean isDown() {
        return store.isDown();
    }

    @Override
    public void retryNow() {
        store.retryNow();
    }

    @Override
    public void close() {
        store.close();
    }
}

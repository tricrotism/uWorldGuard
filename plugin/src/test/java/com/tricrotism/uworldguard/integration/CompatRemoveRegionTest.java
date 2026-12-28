package com.tricrotism.uworldguard.integration;

import com.sk89q.worldguard.protection.managers.RemovalStrategy;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.flags.StateFlag;
import com.tricrotism.uworldguard.region.GlobalProtectedRegion;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.SpatialIndex;
import com.tricrotism.uworldguard.util.BlockVector3;
import com.tricrotism.uworldguard.wgcompat.RegionAdapters;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Removing a region with its children through the WorldGuard API, compared with the original
 * removal: walk every region once per removed region, then remove parents before children.
 */
class CompatRemoveRegionTest {

    private static final int REGIONS = 80;

    @Test
    void randomTreesMatchTheOriginalRemoval() {
        int cascades = 0;
        for (int seed = 0; seed < 1500; seed++) {
            final World expected = new World(seed);
            final World actual = new World(seed);
            final Random random = new Random(seed * 31L);
            for (int k = 0; k < 8; k++) {
                final String id = "REG" + random.nextInt(REGIONS);
                final RemovalStrategy strategy = random.nextInt(4) == 0
                    ? RemovalStrategy.UNSET_PARENT_IN_CHILDREN : RemovalStrategy.REMOVE_CHILDREN;
                expected.manager.clearDirty();
                actual.manager.clearDirty();

                final List<ProtectedRegion> before = originalRemoval(expected.manager, id, strategy);
                final List<ProtectedRegion> after = remove(actual.manager, id, strategy);

                final String where = "seed " + seed + ", removal " + k + " of " + id + ", " + strategy;
                assertEquals(describe(before), describe(after), where);
                assertEquals(expected.manager.clearDirty(), actual.manager.clearDirty(), where);
                assertEquals(expected.state(), actual.state(), where);
                if (after.size() > 1) {
                    cascades++;
                }
            }
        }
        assertTrue(cascades > 1000, "only " + cascades + " removals took children along");
    }

    @Test
    void childrenLeaveBeforeTheirParentsAndAreNeverReindexed() {
        final RegionManager manager = new RegionManager();
        final ProtectedRegion town = add(manager, "town", null);
        final ProtectedRegion district = add(manager, "district", town);
        add(manager, "plot", district);
        add(manager, "other", null);
        final List<String> calls = new ArrayList<>();
        manager.uwgUseIndex(new RecordingIndex(calls));

        final List<ProtectedRegion> removed = remove(manager, "town", RemovalStrategy.REMOVE_CHILDREN);

        assertEquals(List.of("remove plot", "remove district", "remove town"), calls);
        assertEquals(List.of("town", "district", "plot"), removed.stream().map(ProtectedRegion::getId).toList());
    }

    @Test
    void aVeryDeepChainIsRemovedWhole() {
        final int depth = 20_000;
        final RegionManager manager = new RegionManager();
        final ProtectedRegion[] chain = new ProtectedRegion[depth];
        for (int i = depth - 1; i >= 0; i--) {
            chain[i] = add(manager, "c" + i, null);
            if (i < depth - 1) {
                chain[i + 1].setParent(chain[i]);
            }
        }

        final List<ProtectedRegion> removed = assertTimeoutPreemptively(Duration.ofSeconds(20),
            () -> remove(manager, "c0", RemovalStrategy.REMOVE_CHILDREN));

        assertEquals(List.of(chain), removed);
        assertEquals(0, manager.size());
    }

    /**
     * An edit that finished while its parent was still in the world came before that parent's
     * removal, so the removal has to have unparented or removed the child.
     */
    @Test
    void noChildLinkedDuringTheRemovalKeepsARemovedParent() throws Exception {
        for (int round = 0; round < 60; round++) {
            final RegionManager manager = new RegionManager();
            final ProtectedRegion town = add(manager, "town", null);
            final List<ProtectedRegion> plots = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                plots.add(add(manager, "plot" + i, i % 5 == 0 || i < 5 ? town : plots.get(i / 5)));
            }
            for (int i = 0; i < 1000; i++) {
                add(manager, "free" + i, null);
            }
            final Queue<Link> links = new ConcurrentLinkedQueue<>();
            final AtomicReference<Throwable> failure = new AtomicReference<>();
            final CountDownLatch started = new CountDownLatch(3);
            final List<Thread> editors = new ArrayList<>();
            for (int t = 0; t < 3; t++) {
                final int editor = t;
                final Random random = new Random(round * 7L + t);
                editors.add(Thread.ofPlatform().start(() -> {
                    try {
                        for (int i = 0; i < 300; i++) {
                            final ProtectedRegion parent = random.nextInt(4) == 0 ? town : plots.get(random.nextInt(400));
                            final ProtectedRegion child;
                            if (editor == 0) {
                                child = region("late" + i);
                                child.setParent(parent);
                                manager.addRegion(child);
                            } else if (editor == 1) {
                                child = manager.getRegion("free" + i);
                                child.setParent(parent);
                            } else {
                                child = plots.get(random.nextInt(400));
                                try {
                                    child.setParent(parent);
                                } catch (final IllegalArgumentException circular) {
                                    continue;
                                }
                            }
                            if (manager.getRegion(parent.getId()) == parent) {
                                links.add(new Link(child, parent));
                            }
                            if (i == 20) {
                                started.countDown();
                            }
                        }
                    } catch (final Throwable t2) {
                        failure.set(t2);
                    } finally {
                        started.countDown();
                    }
                }));
            }
            started.await();
            remove(manager, "town", RemovalStrategy.REMOVE_CHILDREN);
            for (final Thread editor : editors) {
                editor.join();
            }

            assertNull(failure.get());
            assertNull(manager.getRegion("town"));
            final Map<ProtectedRegion, ProtectedRegion> last = new IdentityHashMap<>();
            for (final Link link : links) {
                last.put(link.child, link.parent);
            }
            for (final Map.Entry<ProtectedRegion, ProtectedRegion> link : last.entrySet()) {
                final ProtectedRegion child = link.getKey();
                final ProtectedRegion parent = link.getValue();
                if (manager.getRegion(child.getId()) == child && manager.getRegion(parent.getId()) != parent) {
                    assertNotSame(parent, child.getParent(), child.getId() + " kept removed parent " + parent.getId());
                }
            }
        }
    }

    private record Link(ProtectedRegion child, ProtectedRegion parent) {}

    /**
     * The removal as it was before the parent index, on the engine's own regions.
     */
    private static List<ProtectedRegion> originalRemoval(
        final RegionManager manager, final String id, final RemovalStrategy strategy
    ) {
        final ProtectedRegion target = manager.getRegion(id);
        if (target == null) {
            return List.of();
        }
        final List<ProtectedRegion> doomed = new ArrayList<>();
        doomed.add(target);
        if (strategy == RemovalStrategy.REMOVE_CHILDREN) {
            originalDescendants(manager, target, doomed);
        }
        for (final ProtectedRegion region : doomed) {
            manager.removeRegion(region.getId());
        }
        return doomed;
    }

    private static void originalDescendants(
        final RegionManager manager, final ProtectedRegion parent, final List<ProtectedRegion> out
    ) {
        for (final ProtectedRegion candidate : manager.getRegions()) {
            if (candidate.getParent() == parent && !out.contains(candidate)) {
                out.add(candidate);
                originalDescendants(manager, candidate, out);
            }
        }
    }

    private static List<ProtectedRegion> remove(
        final RegionManager manager, final String id, final RemovalStrategy strategy
    ) {
        final List<ProtectedRegion> out = new ArrayList<>();
        for (final com.sk89q.worldguard.protection.regions.ProtectedRegion region :
            RegionAdapters.manager(manager, "world").removeRegion(id, strategy)) {
            out.add(region.uwgBacking());
        }
        return out;
    }

    private static List<String> describe(final Collection<ProtectedRegion> regions) {
        final List<String> out = new ArrayList<>(regions.size());
        for (final ProtectedRegion r : regions) {
            out.add(r.getId() + " parent=" + (r.getParent() == null ? null : r.getParent().getId())
                + " held=" + (r.uwgOwner() != null) + " children=" + r.uwgHasChildren()
                + " pvp=" + r.getFlag(Flags.PVP) + " group=" + r.getFlagGroup(Flags.PVP));
        }
        return out;
    }

    private static ProtectedCuboidRegion region(final String id) {
        final int x = Math.floorMod(id.hashCode(), 40) * 7;
        return new ProtectedCuboidRegion(id, BlockVector3.at(x, 0, 0), BlockVector3.at(x + 20, 255, 40));
    }

    private static ProtectedRegion add(final RegionManager manager, final String id, final ProtectedRegion parent) {
        final ProtectedRegion region = region(id);
        region.setParent(parent);
        manager.addRegion(region);
        return region;
    }

    /**
     * A world of random trees, with children held by another world and by none, and links that run
     * through them back into this one.
     */
    private static final class World {
        private final RegionManager manager = new RegionManager();
        private final RegionManager elsewhere = new RegionManager();
        private final List<ProtectedRegion> outside = new ArrayList<>();

        World(final int seed) {
            final Random random = new Random(seed);
            final int rootOdds = 2 + random.nextInt(8);
            final List<ProtectedRegion> all = new ArrayList<>();
            if (random.nextBoolean()) {
                final GlobalProtectedRegion global = new GlobalProtectedRegion();
                manager.addRegion(global);
                all.add(global);
            }
            for (int i = 0; i < REGIONS; i++) {
                final ProtectedRegion region = region((random.nextBoolean() ? "Reg" : "reg") + i);
                if (!all.isEmpty() && random.nextInt(rootOdds) > 0) {
                    region.setParent(all.get(random.nextInt(all.size())));
                }
                if (random.nextInt(3) == 0) {
                    region.setFlag(Flags.PVP, random.nextBoolean() ? State.ALLOW : State.DENY);
                }
                if (random.nextInt(10) == 0) {
                    region.setFlagGroup(Flags.PVP, com.tricrotism.uworldguard.flags.RegionGroup.MEMBERS);
                }
                region.setPriority(random.nextInt(3));
                switch (random.nextInt(12)) {
                    case 0 -> {
                        elsewhere.addRegion(region);
                        outside.add(region);
                    }
                    case 1 -> outside.add(region);
                    default -> manager.addRegion(region);
                }
                all.add(region);
            }
            manager.getApplicableRegions(5, 64, 5).queryState(Flags.PVP);
        }

        List<String> state() {
            final List<String> out = describe(manager.getRegions());
            out.addAll(describe(outside));
            for (int x = -8; x < 300; x += 8) {
                final com.tricrotism.uworldguard.region.ApplicableRegionSet set = manager.getApplicableRegions(x, 64, 5);
                final StringBuilder at = new StringBuilder().append(x).append(' ').append(set.queryState(Flags.PVP));
                final List<String> ids = new ArrayList<>();
                for (int i = 0; i < set.size(); i++) {
                    ids.add(set.get(i).getId());
                }
                Collections.sort(ids);
                out.add(at.append(ids).toString());
            }
            return out;
        }
    }

    private record RecordingIndex(List<String> calls) implements SpatialIndex {
        @Override
        public void put(final ProtectedRegion region) {
            calls.add("put " + region.getId());
        }

        @Override
        public void remove(final ProtectedRegion region) {
            calls.add("remove " + region.getId());
        }

        @Override
        public List<ProtectedRegion> candidatesAt(final int x, final int y, final int z) {
            return List.of();
        }

        @Override
        public List<ProtectedRegion> intersecting(
            final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ
        ) {
            return List.of();
        }

        @Override
        public State stateAcross(
            final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ,
            final StateFlag flag, final boolean groups
        ) {
            return null;
        }
    }
}

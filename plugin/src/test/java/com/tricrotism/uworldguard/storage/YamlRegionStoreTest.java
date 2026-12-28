package com.tricrotism.uworldguard.storage;

import com.sun.management.ThreadMXBean;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A saved file has a comment line at each end, which {@link RegionReader} refuses. Left on, every world
 * would load through SnakeYAML again, at many times the time and memory and without any other sign.
 */
class YamlRegionStoreTest {

    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    private interface Load {
        void into(RegionManager manager) throws Exception;
    }

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    /**
     * What the second of two loads allocates, as the first also loads classes.
     */
    private static long allocated(final RegionManager expected, final Load load) throws Exception {
        long bytes = 0;
        for (int i = 0; i < 2; i++) {
            final RegionManager loaded = new RegionManager();
            final long before = THREADS.getCurrentThreadAllocatedBytes();
            load.into(loaded);
            bytes = THREADS.getCurrentThreadAllocatedBytes() - before;
            assertEquals(expected.size(), loaded.size());
        }
        return bytes;
    }

    @Test
    void aSavedFileIsReadWithoutAYamlTree(@TempDir final Path folder) throws Exception {
        final RegionManager world = new RegionManager();
        for (int i = 0; i < 2_000; i++) {
            final ProtectedRegion region = RegionDocuments.cuboid("claim-" + i, i * 20);
            region.setFlag(Flags.PVP, State.DENY);
            world.addRegion(region);
        }
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", world);
        final RegionSerializer serializer = new RegionSerializer();
        final String text = serializer.toYaml(world);

        final long file = allocated(world, manager -> store.load("world", manager));
        final long tree = allocated(world, manager -> serializer.fromYamlTree(text, manager));

        assertTrue(file * 4 < tree, "loading the file allocated " + file + " bytes, a YAML tree of it " + tree);
    }
}

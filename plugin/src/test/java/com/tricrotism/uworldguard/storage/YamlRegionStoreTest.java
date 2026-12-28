package com.tricrotism.uworldguard.storage;

import com.sun.management.ThreadMXBean;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import org.bukkit.configuration.InvalidConfigurationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A saved file has a comment line at each end, which show that nothing is missing and which
 * {@link RegionReader} refuses. Left on, every world would load through SnakeYAML again, at many times
 * the time and memory and without any other sign.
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

    private static RegionManager threeClaims() {
        final RegionManager world = new RegionManager();
        for (int i = 0; i < 3; i++) {
            final ProtectedRegion region = RegionDocuments.cuboid("claim-" + i, i * 20);
            region.getOwners().addPlayer(new UUID(1, i));
            region.getMembers().addGroup("staff");
            region.setFlag(Flags.PVP, State.DENY);
            region.setFlag(Flags.BUILD, State.DENY);
            world.addRegion(region);
        }
        return world;
    }

    private static boolean loads(final YamlRegionStore store, final Path file, final String text) throws Exception {
        Files.writeString(file, text);
        try {
            store.load("world", new RegionManager());
            return true;
        } catch (final IOException | InvalidConfigurationException _) {
            return false;
        }
    }

    @Test
    void aFileThatLostItsLastLineIsNeverRead(@TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        final String whole = Files.readString(file);
        final RegionSerializer serializer = new RegionSerializer();

        for (int end = whole.indexOf('\n'); end < whole.length() - 1; end++) {
            final String cut = whole.substring(0, end);
            assertFalse(loads(store, file, cut), "cut at " + end);
            assertFalse(serializer.fromStreamed(cut, new RegionManager()), "cut at " + end);
        }
        assertTrue(loads(store, file, whole));
    }

    /**
     * A file from before there was a last line gives no sign that something is missing when it stops
     * where a region or one of its flags ends, and SnakeYAML also reads a region that stops halfway.
     */
    @Test
    void anOlderFileThatLostItsEndIsReadFastOnlyWhereSomethingEnded(@TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        final RegionSerializer serializer = new RegionSerializer();
        final String whole = serializer.toYaml(threeClaims());
        RegionDocuments.captureLogs();
        try {
            int fast = 0;
            for (int end = 0; end < whole.length(); end++) {
                final String cut = whole.substring(0, end);
                final boolean ended = cut.endsWith(": deny\n");
                assertEquals(ended, serializer.fromStreamed(cut, new RegionManager()), "cut at " + end);
                fast += ended ? 1 : 0;
                if (cut.stripTrailing().endsWith(":")) {
                    assertFalse(loads(store, file, cut), "cut after a name, at " + end);
                }
            }
            assertEquals(5, fast);
        } finally {
            RegionDocuments.releaseLogs();
        }
    }
}

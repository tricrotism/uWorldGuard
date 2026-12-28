package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.abort;

/**
 * A region file, or the folder of them, can be a link to another drive. While that drive is missing the
 * world must not pass for a new one without regions. Skipped where links may not be created, as on
 * Windows without developer mode.
 */
class LinkedRegionFileTest {

    @TempDir
    private Path root;
    private Path data;
    private Path drive;
    private YamlRegionStore store;

    @BeforeEach
    void setUp() throws IOException {
        data = Files.createDirectories(root.resolve("uWorldGuard"));
        drive = root.resolve("drive");
        store = new YamlRegionStore(data.toFile());
    }

    private static void link(final Path link, final Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (final IOException | UnsupportedOperationException e) {
            abort("links cannot be created here: " + e);
        }
    }

    private static RegionManager one() {
        final RegionManager manager = new RegionManager();
        manager.addRegion(new ProtectedCuboidRegion("arena", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));
        return manager;
    }

    private boolean loadsArena() throws Exception {
        final RegionManager loaded = new RegionManager();
        store.load("world", loaded);
        return loaded.hasRegion("arena");
    }

    private void assertRefused(final Path link) {
        final IOException load = assertThrows(IOException.class, () -> store.load("world", new RegionManager()));
        assertTrue(load.getMessage().contains("is a link to") && load.getMessage().contains("drive"), load.getMessage());
        assertThrows(IOException.class, () -> store.save("world", one()));
        assertTrue(Files.isSymbolicLink(link), "the link was replaced");
        assertFalse(Files.exists(drive), "something was written where the drive should be");
    }

    @Test
    void aFolderLinkedToAMissingDriveIsNotAnEmptyOne() throws Exception {
        final Path link = data.resolve("regions");
        link(link, drive);
        assertRefused(link);

        Files.createDirectories(drive);
        assertFalse(loadsArena());
        store.save("world", one());
        assertTrue(loadsArena());
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.isRegularFile(drive.resolve("world.yml")));
    }

    @Test
    void aFileLinkedToAMissingDriveIsNotANewWorld() throws Exception {
        final Path link = Files.createDirectories(data.resolve("regions")).resolve("world.yml");
        link(link, drive.resolve("world.yml"));
        assertRefused(link);

        Files.createDirectories(drive);
        Files.writeString(drive.resolve("world.yml"), new RegionSerializer().toYaml(one()));
        assertTrue(loadsArena(), "a link to a file that is there works");
        store.save("world", new RegionManager());
        assertFalse(loadsArena());
    }

    @Test
    void aWorldWhoseNameLeadsOutIsNoticedToo() throws Exception {
        final Path folder = Files.createDirectories(data.resolve("regions"));
        final Path old = data.resolve("w_out.yml");
        link(old, drive.resolve("w_out.yml"));
        assertThrows(IOException.class, () -> store.load("../w_out", new RegionManager()), "the old place");
        Files.delete(old);

        final Path link = folder.resolve("..%2Fw_out.yaml");
        link(link, drive.resolve("w_out.yml"));
        assertThrows(IOException.class, () -> store.load("../w_out", new RegionManager()));
        assertThrows(IOException.class, () -> store.save("../w_out", one()));
        assertTrue(Files.isSymbolicLink(link), "the link was replaced");
    }

    @Test
    void aWholePluginFolderLinkedToAMissingDriveIsNoticedToo() throws Exception {
        final Path link = root.resolve("linked");
        link(link, drive);
        store = new YamlRegionStore(link.toFile());
        assertRefused(link);
    }
}

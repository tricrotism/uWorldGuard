package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Which file a world's regions go to. World managers create worlds in subfolders, whose names hold a
 * slash, and some load worlds from beside the server folder, whose names lead out of it.
 */
class WorldFileTest {

    @TempDir
    private Path server;
    private Path data;

    @BeforeEach
    void setUp() throws IOException {
        data = Files.createDirectories(server.resolve("plugins/uWorldGuard"));
    }

    private static RegionManager one() {
        final RegionManager manager = new RegionManager();
        manager.addRegion(new ProtectedCuboidRegion("arena", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9)));
        return manager;
    }

    private boolean loadsArena(final String world) throws Exception {
        final RegionManager manager = new RegionManager();
        new YamlRegionStore(data.toFile()).load(world, manager);
        return manager.hasRegion("arena");
    }

    @ParameterizedTest
    @ValueSource(strings = {"world", "w_sub/arena", "a/b/c", "world..old", "a/../b"})
    void aWorldIsStoredInsideTheRegionsFolderAndReadBack(final String world) throws Exception {
        assertFalse(loadsArena(world), "a new world has no regions");
        new YamlRegionStore(data.toFile()).save(world, one());

        assertTrue(loadsArena(world));
        assertTrue(Files.isRegularFile(data.resolve("regions").resolve(world + ".yml").normalize()));
        new YamlRegionStore(data.toFile()).save(world, one());
        assertTrue(loadsArena(world), "saved over an earlier file");
    }

    @Test
    void worldsThatShareTheirLastNameKeepTheirOwnFiles() throws Exception {
        final YamlRegionStore store = new YamlRegionStore(data.toFile());
        store.save("a/arena", one());
        store.save("arena", new RegionManager());

        assertTrue(loadsArena("a/arena"));
        assertFalse(loadsArena("arena"));
        assertFalse(loadsArena("b/arena"));
    }

    /**
     * Where the version before this one kept a world whose name leads out of the regions folder.
     */
    private Path oldPlace(final String world) throws IOException {
        Files.createDirectories(data.resolve("regions"));
        return data.resolve("regions").resolve(world + ".yml").normalize();
    }

    private long filesInRegionsFolder() throws IOException {
        try (Stream<Path> files = Files.walk(data.resolve("regions"))) {
            return files.filter(Files::isRegularFile).count();
        }
    }

    private static String arenaDocument() {
        return new RegionSerializer().toYaml(one());
    }

    @ParameterizedTest
    @ValueSource(strings = {"../w_out", "../../w_out", "a/../../w_out", "../worlds/w_out"})
    void aNameThatLeadsOutOfTheRegionsFolderIsStoredInsideIt(final String world) throws Exception {
        final Path outside = oldPlace(world);
        assertFalse(loadsArena(world), "a new world has no regions");
        new YamlRegionStore(data.toFile()).save(world, one());

        assertTrue(loadsArena(world));
        assertFalse(Files.exists(outside), "written outside the regions folder");
        assertEquals(1, filesInRegionsFolder());
    }

    @Test
    void noOtherWorldSharesTheFileOfANameThatLeadsOut() throws Exception {
        final YamlRegionStore store = new YamlRegionStore(data.toFile());
        store.save("../w_out", one());
        final String[] others = {"w_out", "..%2Fw_out", "../../w_out", "../regions/w_out", "..", "..w_out", "%2E%2E%2Fw_out"};
        for (final String other : others) {
            assertFalse(loadsArena(other), other);
            store.save(other, new RegionManager());
        }

        assertTrue(loadsArena("../w_out"));
        assertEquals(1 + others.length, filesInRegionsFolder());
    }

    @Test
    void theFileOfAnEarlierVersionOutsideTheFolderIsReadUntilTheFirstSave() throws Exception {
        final Path old = oldPlace("../w_out");
        Files.writeString(old, arenaDocument());
        assertTrue(loadsArena("../w_out"), "the regions of an earlier version are gone");
        assertTrue(loadsArena("../w_out"), "still there after a start without a save");

        new YamlRegionStore(data.toFile()).save("../w_out", new RegionManager());

        assertFalse(loadsArena("../w_out"), "the old file came back over a later save");
        assertEquals(arenaDocument(), Files.readString(old), "the old file is left alone");
    }

    @ParameterizedTest
    @ValueSource(strings = {"../config", "a/../../config", "../messages", "../pending-restores"})
    void theOwnFilesOfThePluginAreNeitherReadAsRegionsNorWritten(final String world) throws Exception {
        final Path own = oldPlace(world);
        Files.createDirectories(data.resolve("regions/a"));
        Files.writeString(own, arenaDocument());

        assertFalse(loadsArena(world));
        new YamlRegionStore(data.toFile()).save(world, one());

        assertTrue(loadsArena(world));
        assertEquals(arenaDocument(), Files.readString(own));
    }

    @Test
    void aFileOutsideWithoutARegionsSectionIsNotTakenForRegions() throws Exception {
        Files.writeString(oldPlace("../../config"), "settings:\n  regions: 5\n");

        assertFalse(loadsArena("../../config"));
    }

    @Test
    void theConsoleNamesTheFileThatNeedsRepair() throws Exception {
        final YamlRegionStore store = new YamlRegionStore(data.toFile());
        final Path old = oldPlace("../w_out");
        Files.writeString(old, "regions:\n  arena: [\n");
        assertThrows(Exception.class, () -> store.load("../w_out", new RegionManager()));
        assertTrue(store.location("../w_out").endsWith("w_out.yml"), store.location("../w_out"));

        store.save("../w_out", one());
        assertTrue(store.location("../w_out").endsWith("..%2Fw_out.yaml"), store.location("../w_out"));
    }

    @Test
    void aNameWithALeadingSlashKeepsItsFile() throws Exception {
        new YamlRegionStore(data.toFile()).save("/srv/w", one());

        assertTrue(loadsArena("/srv/w"));
        assertTrue(Files.isRegularFile(data.resolve("regions/srv/w.yml")));
    }
}

package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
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
 * slash.
 */
class WorldFileTest {

    @TempDir
    private Path data;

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

    @ParameterizedTest
    @ValueSource(strings = {"../config", "../../outside", "a/../../config"})
    void aNameThatLeavesTheRegionsFolderIsNeitherReadNorWritten(final String world) throws Exception {
        Files.createDirectories(data.resolve("regions"));
        final Path target = data.resolve("regions").resolve(world + ".yml").normalize();
        Files.writeString(target, "regions: {}\n");
        final YamlRegionStore store = new YamlRegionStore(data.toFile());

        assertThrows(IOException.class, () -> store.save(world, one()));
        assertThrows(IOException.class, () -> store.load(world, new RegionManager()));
        assertEquals("regions: {}\n", Files.readString(target));
        try (Stream<Path> files = Files.list(data.resolve("regions"))) {
            assertEquals(0, files.count());
        }
    }
}

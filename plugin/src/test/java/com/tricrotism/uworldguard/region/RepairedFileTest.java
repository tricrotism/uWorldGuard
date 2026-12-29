package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.InlineAsync;
import com.tricrotism.uworldguard.storage.RegionSerializer;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.storage.YamlRegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A repaired file opens its world soon and without a command, but never while it is still being written.
 */
class RepairedFileTest {

    private static final int REGIONS = 12;
    private static final int LONGEST_PAUSE = 300;

    @TempDir
    private Path folder;
    private Path file;
    private ServerMock server;
    private PluginMock plugin;
    private World world;
    private YamlRegionStore store;
    private RegionContainerImpl container;
    /**
     * Written by a version that ends its files with a last line, and by one that does not.
     */
    private String withLastLine;
    private String without;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        InlineAsync.install(server);
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("world");
        store = new YamlRegionStore(folder.toFile());
        file = folder.resolve("regions").resolve("world.yml");

        final RegionManager regions = new RegionManager();
        for (int i = 0; i < REGIONS; i++) {
            regions.addRegion(new ProtectedCuboidRegion(claim(i),BlockVector3.at(i * 20, 0, 0), BlockVector3.at(i * 20 + 9, 9, 9)));
        }
        without = new RegionSerializer().toYaml(regions);
        store.save("world", regions);
        withLastLine = Files.readString(file);
        assertTrue(withLastLine.length() > without.length());
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private static String claim(final int number) {
        return "claim" + number;
    }

    private void bootWith(final String text) throws Exception {
        Files.writeString(file, text);
        container = new RegionContainerImpl(plugin, store);
        container.loadAll();
        seconds(1);
        assertTrue(isLocked());
    }

    private void seconds(final int count) {
        server.getScheduler().performTicks(20L * count);
    }

    private boolean isLocked() {
        return container.get(world).isLocked();
    }

    private void assertLockedOrComplete(final String when) {
        if (!isLocked()) {
            for (int i = 0; i < REGIONS; i++) {
                assertTrue(container.get(world).hasRegion(claim(i)), "open without " + claim(i) + " " + when);
            }
        }
    }

    /**
     * @return after how many seconds the world was open, or -1
     */
    private int secondsUntilOpen(final int most) {
        for (int i = 1; i <= most; i++) {
            seconds(1);
            assertLockedOrComplete("after " + i + " seconds");
            if (!isLocked()) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Cut before each region, where what is there so far reads as a complete file of an old version.
     */
    private static List<String> pieces(final String text) {
        final List<String> pieces = List.of(text.split("(?<=\n)(?=  \\S)"));
        assertEquals(REGIONS + 1, pieces.size());
        return pieces;
    }

    @Test
    void aRepairedFileOpensItsWorldWithinSeconds() throws Exception {
        bootWith("regions: [broken");
        seconds(3 * LONGEST_PAUSE);
        Files.writeString(file, withLastLine);

        final int opened = secondsUntilOpen(20);
        assertTrue(opened > 0, "still locked after 20 seconds");
        assertEquals(REGIONS + 1, container.get(world).size());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 6, 11, 40, 70})
    void aFileUploadedInSlowPiecesOpensItsWorldOnlyWhenItIsThere(final int pause) throws Exception {
        bootWith("regions: [broken");
        final StringBuilder there = new StringBuilder();
        for (final String piece : pieces(withLastLine)) {
            assertTrue(isLocked());
            Files.writeString(file, there.append(piece));
            for (int i = 0; i < pause; i++) {
                seconds(1);
                assertLockedOrComplete("while it is uploaded");
            }
        }
        assertTrue(!isLocked() || secondsUntilOpen(20) > 0, "still locked");
        assertEquals(REGIONS + 1, container.get(world).size());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 6, 11, 25, 50})
    void anOldFileUploadedInSlowPiecesNeverOpensItsWorldWithRegionsMissing(final int pause) throws Exception {
        bootWith("regions: [broken");
        final StringBuilder there = new StringBuilder();
        for (final String piece : pieces(without)) {
            Files.writeString(file, there.append(piece));
            for (int i = 0; i < pause; i++) {
                seconds(1);
                assertLockedOrComplete("while it is uploaded");
            }
        }
        assertTrue(!isLocked() || secondsUntilOpen(2 * LONGEST_PAUSE) > 0, "still locked");
        assertEquals(REGIONS + 1, container.get(world).size());
    }

    @Test
    void aReloadTakesARepairedOldFileAtOnce() throws Exception {
        bootWith("regions: [broken");
        Files.writeString(file, without);
        container.retryLocked((_, _) -> {});
        seconds(1);

        assertFalse(isLocked());
        assertEquals(REGIONS + 1, container.get(world).size());
    }

    /**
     * An admin who deletes the damaged file is about to upload another one, and until then the world would
     * be open and empty.
     */
    @Test
    void aWorldWhoseDamagedFileIsDeletedStaysLockedUntilAnAdminSaysSo() throws Exception {
        bootWith("regions: [broken");
        Files.delete(file);
        assertEquals(-1, secondsUntilOpen(4 * LONGEST_PAUSE));

        container.retryLocked((_, _) -> {});
        seconds(1);
        assertFalse(isLocked());
    }

    @Test
    void aFileThatIsDeletedAndReplacedOpensItsWorld() throws Exception {
        bootWith("regions: [broken");
        Files.delete(file);
        seconds(2 * LONGEST_PAUSE);
        assertTrue(isLocked());
        Files.writeString(file, withLastLine);

        assertTrue(secondsUntilOpen(20) > 0, "still locked");
        assertEquals(REGIONS + 1, container.get(world).size());
    }

    @Test
    void aFileThatChangesWhileItIsReadIsReadAgain() throws Exception {
        final int[] loads = {0};
        final RegionStore changing = (RegionStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{RegionStore.class}, (_, method, arguments) -> {
                try {
                    final Object answer = method.invoke(store, arguments);
                    if (method.getName().equals("load") && loads[0]++ == 0) {
                        Files.writeString(file, without);
                    }
                    return answer;
                } catch (final InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        Files.writeString(file, String.join("", pieces(without).subList(0, 3)));
        container = new RegionContainerImpl(plugin, changing);
        container.loadAll();
        assertTrue(isLocked());

        assertTrue(secondsUntilOpen(LONGEST_PAUSE) > 0, "still locked");
        assertEquals(REGIONS + 1, container.get(world).size());
    }
}

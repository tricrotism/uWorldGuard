package com.tricrotism.uworldguard.storage;

import com.sun.management.ThreadMXBean;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.configuration.InvalidConfigurationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
     * What an admin or an editor puts above the first line must not switch the check off.
     */
    @ParameterizedTest
    @ValueSource(strings = {"# main world\n", "\n\n", "\ufeff", "\ufeff# main world\r\n\r\n", "   # notes: a\n# regions: 3\n"})
    void theFirstLineMayHaveSomethingAboveIt(final String above, @TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        final String whole = above + Files.readString(file);

        for (int end = whole.indexOf('\n', above.length()); end < whole.length() - 1; end += 3) {
            assertFalse(loads(store, file, whole.substring(0, end)), "cut at " + end);
        }
        assertEquals(3, ids(store, file, whole).size());
        assertEquals(3, ids(store, file, whole.replaceAll("\r?\n", "\r\n")).size());
        assertFalse(loads(store, file, whole.replaceAll("\r?\n", "\r\n").replace("# end of regions", "")));
    }

    private static Set<String> ids(final YamlRegionStore store, final Path file, final String text) throws Exception {
        Files.writeString(file, text);
        final RegionManager loaded = new RegionManager();
        store.load("world", loaded);
        final Set<String> ids = new TreeSet<>();
        loaded.getRegions().forEach(region -> ids.add(region.getId()));
        return ids;
    }

    /**
     * With both lines there nothing is missing, so an admin has taken the regions out.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "\n\n", "regions:\n", "regions:", "regions:   # none left\n\n", "# all gone\nregions:\n  # spawn:\n",
        "regions: {}\n", "regions:\r\n"})
    void aCompleteFileWithoutRegionsIsAWorldWithoutRegions(final String between, @TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        final String whole = Files.readString(file);
        final String first = whole.substring(0, whole.indexOf('\n') + 1);
        final String emptied = first + between + (between.endsWith("\n") || between.isEmpty() ? "" : "\n") + "# end of regions\n";

        assertEquals(Set.of(), ids(store, file, emptied));
        assertEquals(Set.of(), ids(store, file, "# main world\n" + emptied));
        assertFalse(loads(store, file, first + between), "without the last line it may have lost them");
        if (between.startsWith("regions:") && !between.contains("{}")) {
            assertEquals(Set.of("shop"), ids(store, file, emptied + SHOP));
        }
    }

    /**
     * Regions that are there but not under {@code regions:} are not an empty world.
     */
    @ParameterizedTest
    @ValueSource(strings = {"regions:\nspawn:\n  type: cuboid\n", "region:\n  spawn:\n    type: cuboid\n", "regions:\n  spawn:\n"})
    void aCompleteFileWhoseRegionsCannotBeFoundIsRefused(final String between, @TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        final String whole = Files.readString(file);

        assertFalse(loads(store, file, whole.substring(0, whole.indexOf('\n') + 1) + between + "# end of regions\n"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n", "regions:\n", "regions:\n  # spawn:\n"})
    void anOlderFileWithoutRegionsSaysWhatToWriteInstead(final String text, @TempDir final Path folder) throws Exception {
        final Path file = Files.createDirectories(folder.resolve("regions")).resolve("world.yml");
        Files.writeString(file, text);
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());

        final Exception refused = assertThrows(InvalidConfigurationException.class, () -> store.load("world", new RegionManager()));
        assertTrue(refused.getMessage().contains("regions: {}"), refused.getMessage());
        assertEquals(Set.of(), ids(store, file, "regions: {}\n"));
    }

    private static final String SHOP = "  shop:\n    type: cuboid\n    min: [900, 0, 0]\n    max: [909, 9, 9]\n";

    @Test
    void whatStandsBelowTheLastLineIsReadToo(@TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        final String whole = Files.readString(file);

        final List<String> logged = RegionDocuments.logged(() -> {
            for (final String harmless : List.of("\n\n", "# done, ask Bob about:\n", "\r\n# a\r\n", "version: 1\n")) {
                assertEquals(Set.of("claim-0", "claim-1", "claim-2"), ids(store, file, whole + harmless), harmless);
            }
            assertEquals(Set.of("claim-0", "claim-1", "claim-2", "shop"), ids(store, file, whole + SHOP));
        });
        assertEquals(List.of(), logged);
    }

    private static final String CLAIM = "    type: cuboid\n    min: [0, 0, 0]\n    max: [9, 9, 9]\n";

    /**
     * Opening the world without that text would let the next save erase it.
     */
    @ParameterizedTest
    @ValueSource(strings = {"hello world\n", "  shop:\n", "  shop:\n    type: cone\n", "regions:\n" + SHOP, "\t- x: [\n",
        "  shop:\n    type: cuboid\n    min: [0, 0, 0]\n    max: [9, 9, 9\n", "  claim-1:\n" + CLAIM, "  Claim-1:\n" + CLAIM})
    void whatCannotBeReadBelowTheLastLineRefusesTheFileAndSaysWhere(final String below, @TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        Files.writeString(file, Files.readString(file) + below);

        final Exception refused = assertThrows(InvalidConfigurationException.class, () -> store.load("world", new RegionManager()));
        assertTrue(refused.getMessage().startsWith("what stands below its last line ('# end of regions') is wrong"),
            refused.getMessage());
    }

    @Test
    void aMistakeAboveTheLastLineIsNotBlamedOnWhatStandsBelow(@TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        Files.writeString(file, Files.readString(file).replaceFirst("type: cuboid", "type: cone") + SHOP);

        final Exception refused = assertThrows(InvalidConfigurationException.class, () -> store.load("world", new RegionManager()));
        assertFalse(refused.getMessage().contains("below"), refused.getMessage());
    }

    /**
     * YAML keeps the last of two sections, or of two regions of one name, and drops the other.
     */
    @Test
    void twoFilesPastedIntoOneAreRefused(@TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        final RegionSerializer serializer = new RegionSerializer();
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        final String whole = Files.readString(file);
        final String old = serializer.toYaml(threeClaims());
        final String shop = "regions:\n" + SHOP;

        for (final String pasted : List.of(whole + whole, old + old, old + whole, whole + "\n\n" + whole, old + shop, shop + old,
            shop + "\"regions\":\n" + SHOP, "{regions: {}, regions: {}}\n", "# a\nregions: {}\n" + shop)) {
            assertFalse(serializer.fromStreamed(pasted, new RegionManager()), pasted);
            Files.writeString(file, pasted);
            final Exception refused = assertThrows(InvalidConfigurationException.class,
                () -> store.load("world", new RegionManager()), pasted);
            assertTrue(refused.getMessage().contains("more than one 'regions:' section"), refused.getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"regions:\n" + SHOP + "  spawn:\n" + CLAIM + SHOP, "regions:\n" + SHOP + "  \"shop\":\n" + CLAIM,
        "regions:\n" + SHOP + "  Shop:\n" + CLAIM, "regions: {a: {type: global}, a: {type: global}}\n",
        "regions:\n" + SHOP + "  \"sh\\u006fp\":\n" + CLAIM, "regions:\n  yes:\n" + CLAIM + "  true:\n" + CLAIM,
        "regions:\n  7:\n" + CLAIM + "  07:\n" + CLAIM, "regions:\n  7:\n" + CLAIM + "  \"7\":\n" + CLAIM})
    void twoRegionsOfOneNameAreRefused(final String text, @TempDir final Path folder) throws Exception {
        final Path file = Files.createDirectories(folder.resolve("regions")).resolve("world.yml");
        Files.writeString(file, text);

        final Exception refused = assertThrows(InvalidConfigurationException.class,
            () -> new YamlRegionStore(folder.toFile()).load("world", new RegionManager()));
        assertTrue(refused.getMessage().contains("is there twice"), refused.getMessage());
    }

    @Test
    void aNameThatIsThereTwiceInARegionIsRefusedAndNamed(@TempDir final Path folder) throws Exception {
        final Path file = Files.createDirectories(folder.resolve("regions")).resolve("world.yml");
        final String part = "        type: cuboid\n        min: [0, 0, 0]\n        max: [9, 9, 9]\n";
        final String shop = "regions:\n" + SHOP;
        final Map<String, String> twice = Map.of(
            "flags", shop + "    flags:\n      pvp: deny\n    flags:\n      use: deny\n",
            "owners", shop + "    owners: {groups: [a]}\n    owners: {groups: [b]}\n",
            "members", shop + "    members:\n      groups: [a]\n    priority: 1\n    members:\n      groups: [b]\n",
            "pvp", shop + "    flags:\n      pvp: deny\n      use: deny\n      pvp: allow\n",
            "PVP", shop + "    flags:\n      pvp: deny\n      PVP: allow\n",
            "max", shop + "    max: [5, 5, 5]\n",
            "groups", shop + "    owners:\n      groups: [a]\n      groups: [b]\n",
            "b", shop + "    flags:\n      custom:\n        b: 1\n        b: 2\n",
            "a", "regions:\n  shop:\n    type: composite\n    parts:\n      a:\n" + part + "      a:\n" + part);

        for (final Map.Entry<String, String> each : twice.entrySet()) {
            Files.writeString(file, each.getValue());
            final Exception refused = assertThrows(InvalidConfigurationException.class,
                () -> new YamlRegionStore(folder.toFile()).load("world", new RegionManager()), each.getKey());
            assertTrue(refused.getMessage().startsWith("'" + each.getKey() + "' is there twice in region 'shop'"),
                refused.getMessage());
        }
    }

    /**
     * Shared parts and merged ones load completely, also when a region sets again what it merges.
     */
    @Test
    void anchorsAndMergesAreNotTakenForRepeatedNames(@TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        final Path file = Files.createDirectories(folder.resolve("regions")).resolve("world.yml");
        final String merged = "base: &base\n  type: cuboid\n  min: [0, 0, 0]\nmore: &more\n  priority: 3\nregions:\n"
            + "  one:\n    <<: *base\n    max: [9, 9, 9]\n    flags: &rules\n      pvp: deny\n"
            + "  two:\n    <<: *base\n    <<: *more\n    min: [5, 0, 5]\n    max: [9, 9, 9]\n    flags: *rules\n"
            + "  three:\n    <<: [*base, *more]\n    max: [9, 9, 9]\n    flags:\n      <<: *rules\n      pvp: allow\n";
        Files.writeString(file, merged);
        final RegionManager loaded = new RegionManager();
        store.load("world", loaded);

        assertEquals(3, loaded.size());
        assertEquals(State.DENY, loaded.getRegion("two").getFlag(Flags.PVP));
        assertEquals(5, loaded.getRegion("two").getMinimumPoint().x());
        assertEquals(State.ALLOW, loaded.getRegion("three").getFlag(Flags.PVP));
        assertEquals(3, loaded.getRegion("three").getPriority());
    }

    @ParameterizedTest
    @ValueSource(strings = {"  spawn:\n" + CLAIM, "\"regions\":\n  spawn:\n" + CLAIM, "\ufeffregions:\n  spawn:\n" + CLAIM,
        "hello world\n", "\ufeff  spawn:\n" + CLAIM})
    void aRegionAboveTheFirstLineIsNotDroppedWithoutAWord(final String above, @TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        store.save("world", threeClaims());
        final Path file = folder.resolve("regions").resolve("world.yml");
        Files.writeString(file, above + Files.readString(file));

        assertThrows(InvalidConfigurationException.class, () -> store.load("world", new RegionManager()));
    }

    /**
     * What only looks like a second section or name: in a text, a comment, another section or deeper down.
     */
    @Test
    void whatOnlyLooksLikeASecondRegionIsNotRefused(@TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        final Path file = Files.createDirectories(folder.resolve("regions")).resolve("world.yml");
        final String greeting = "    flags:\n      greeting: 'a\n\n  shop:\n\nregions:\n\n  b'\n";
        final String nested = "    flags:\n      regions: x\n      shop: y\n";

        assertEquals(Set.of("shop"), ids(store, file, "regions:\n" + SHOP + greeting));
        assertEquals(Set.of("shop"), ids(store, file, "#regions:\nregions:\n  #shop:\n" + SHOP + nested + "# shop:\n"));
        assertEquals(Set.of("shop"), ids(store, file, "version: 1\nregions:\n" + SHOP + "other:\n  shop: 1\n  regions: 2\n"));
    }

    /**
     * A file from before there was a last line gives no sign that something is missing when it stops
     * where a region or one of its flags ends, and SnakeYAML also reads a region that stops halfway.
     */
    @Test
    void aFileIsKnownToHoldTheRegionsUntilOneChanges(@TempDir final Path folder) throws Exception {
        final YamlRegionStore store = new YamlRegionStore(folder.toFile());
        final RegionManager manager = new RegionManager();
        for (int i = 0; i < 50; i++) {
            final ProtectedRegion claim = new ProtectedCuboidRegion("claim-" + i, BlockVector3.at(i, 0, 0), BlockVector3.at(i + 9, 9, 9));
            claim.setFlag(Flags.PVP, State.DENY);
            manager.addRegion(claim);
        }
        store.save("world", manager);
        assertTrue(store.holds("world", manager));

        manager.getRegion("claim-7").getMembers().addPlayer(new UUID(1, 1));
        assertFalse(store.holds("world", manager), "an edit that marks nothing");
        assertFalse(store.holds("elsewhere", manager));
    }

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
                if (cut.stripTrailing().matches("(?s)(.*\n {2}\\S+|regions):")) {
                    assertFalse(loads(store, file, cut), "cut after a region's name, at " + end);
                }
            }
            assertEquals(5, fast);
        } finally {
            RegionDocuments.releaseLogs();
        }
    }
}

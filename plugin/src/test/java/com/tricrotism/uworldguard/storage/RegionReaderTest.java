package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.flags.Flag;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.*;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.yaml.snakeyaml.error.YAMLException;

import java.util.*;

import static com.tricrotism.uworldguard.storage.RegionDocuments.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link RegionReader} accepts everything the streamed writer produces, bar the numbers it leaves to
 * SnakeYAML, and whatever it accepts loads exactly as SnakeYAML and Bukkit load it.
 */
class RegionReaderTest {

    private final RegionSerializer serializer = new RegionSerializer();

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        captureLogs();
    }

    @AfterEach
    void tearDown() {
        releaseLogs();
        MockBukkit.unmock();
    }

    private String written(final RegionManager manager) {
        final String text = serializer.streamed(manager);
        assertNotNull(text);
        return text;
    }

    private String home() {
        final RegionManager manager = new RegionManager();
        final ProtectedRegion home = cuboid("home", 0);
        home.setFlag(Flags.PVP, State.DENY);
        manager.addRegion(home);
        return written(manager);
    }

    private static RegionManager one(final String flag, final Object value) {
        final RegionManager manager = new RegionManager();
        final ProtectedRegion region = cuboid("a", 0);
        region.putUnresolvedFlag(flag, value);
        manager.addRegion(region);
        return manager;
    }

    @Test
    void anEmptyWorldIsRead() {
        assertTrue(sameBothWays("empty", written(new RegionManager())));
    }

    @Test
    void everyFlagAndGroupIsRead() {
        final RegionManager manager = new RegionManager();
        for (final Flag<?> flag : Flags.all()) {
            final ProtectedRegion region = cuboid("r-" + flag.getName(), flag.getIndex() * 20);
            assertTrue(setAny(region, flag, 0), flag.getName() + " takes none of the sample values");
            manager.addRegion(region);
        }
        for (final RegionGroup group : RegionGroup.values()) {
            final ProtectedRegion region = cuboid("g-" + group, 0);
            region.setFlagGroup(Flags.PVP, group);
            region.setFlagGroup(Flags.ENTRY, group);
            region.setFlag(Flags.ENTRY, State.DENY);
            manager.addRegion(region);
        }
        assertTrue(sameBothWays("flags", written(manager)));
    }

    @Test
    void everyShapeIsRead() {
        final List<BlockVector3> corners = List.of(BlockVector3.at(0, 0, 0), BlockVector3.at(10, 0, 0),
            BlockVector3.at(0, 10, 0), BlockVector3.at(0, 0, 10));
        final Map<String, ProtectedRegion> shapes = new LinkedHashMap<>();
        shapes.put("cuboid", cuboid("cuboid", -40));
        shapes.put("polygon", new ProtectedPolygonRegion("polygon",
            List.of(BlockVector3.at(0, 0, 0), BlockVector3.at(10, 0, 0), BlockVector3.at(-5, 0, 10)), -64, 319));
        shapes.put("cylinder", new ProtectedCylinderRegion("cylinder", -50, 50, 5, 7, -5, 100));
        shapes.put("sphere", new ProtectedSphereRegion("sphere", 80, 64, -80, 4, 5, 6));
        shapes.put("polyhedron", new ProtectedPolyhedronRegion("polyhedron", corners));
        shapes.put("composite: 1", new ProtectedCompositeRegion("composite: 1", new LinkedHashMap<>(shapes)));
        shapes.put("carved", new ProtectedCarvedRegion("carved", shapes.get("composite: 1"), new LinkedHashMap<>(shapes)));
        final RegionManager manager = new RegionManager();
        assertEquals(RegionType.values().length, shapes.size() + 1, "a shape is missing here");
        shapes.values().forEach(manager::addRegion);
        manager.addRegion(new GlobalProtectedRegion());

        assertTrue(sameBothWays("shapes", written(manager)));
    }

    @Test
    void aParentLaterInTheDocumentIsLinked() {
        final RegionManager manager = new RegionManager();
        for (int i = 0; i < 200; i++) {
            manager.addRegion(cuboid("Claim-" + i, i * 20));
        }
        for (int i = 1; i < 200; i++) {
            Objects.requireNonNull(manager.getRegion("claim-" + i)).setParent(manager.getRegion("claim-" + i / 3));
        }
        final String text = written(manager);
        assertTrue(sameBothWays("parents", text));

        final RegionManager loaded = new RegionManager();
        assertTrue(serializer.fromStreamed(text, loaded));
        assertEquals(199, loaded.getRegions().stream().filter(region -> region.getParent() != null).count());
        assertTrue(new ArrayList<>(loaded.getRegions()).indexOf(loaded.getRegion("claim-0")) > 0,
            "the shared root should not come first, or this proves nothing");
    }

    @Test
    void randomWorldsAreReadAndDamagedOnesNeverLoadDifferently() {
        int accepted = 0;
        for (int seed = 0; seed < 400; seed++) {
            final Random r = new Random(seed);
            final String text = written(random(r, seed % 20 == 0 ? 60 : 4));
            assertTrue(sameBothWays("seed " + seed, text), () -> "the writer wrote what the reader refuses:\n" + text);
            for (int i = 0; i < 10; i++) {
                accepted += sameBothWays("seed " + seed + " corrupted " + i, corrupt(text, r)) ? 1 : 0;
                accepted += sameBothWays("seed " + seed + " rearranged " + i, rearrange(text, r)) ? 1 : 0;
            }
        }
        assertTrue(accepted > 100, "only " + accepted + " damaged documents were accepted, so little was compared");
    }

    @Test
    void aTruncatedDocumentIsReadOnlyWhereARegionEnds() {
        final RegionManager manager = new RegionManager();
        manager.addRegion(cuboid("a", 0));
        manager.addRegion(cuboid("b", 20));
        final String text = written(manager);
        for (int end = 0; end < text.length(); end++) {
            final boolean accepted = sameBothWays("cut at " + end, text.substring(0, end));
            assertEquals(text.startsWith("  b:", end), accepted, "cut at " + end);
        }
    }

    @Test
    void whatTheReaderLeavesToSnakeYamlStillLoads() throws Exception {
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put("small", 1.0E-7);
        kept.put("large", 1.0E10);
        kept.put("endless", Double.POSITIVE_INFINITY);
        kept.put("nan", Double.NaN);
        for (final Map.Entry<String, Object> entry : kept.entrySet()) {
            final RegionManager manager = one(entry.getKey(), entry.getValue());
            final String text = written(manager);
            assertFalse(sameBothWays(entry.getKey(), text));
            final RegionManager loaded = new RegionManager();
            serializer.fromYaml(text, loaded);
            manager.clearDirty();
            assertEquals(state(manager), state(loaded));
        }
    }

    @Test
    void numbersAtTheEdgesAreRead() {
        for (final Object value : new Object[]{0, -1, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE + 1L,
            Long.MIN_VALUE, Long.MAX_VALUE, 0.0, -0.0, 0.1F, 9999999.0, 0.001, 123456.789012345}) {
            assertTrue(sameBothWays("number " + value, written(one("n", value))));
        }
    }

    @Test
    void keysBukkitTreatsSpeciallyAreRefused() {
        for (final String key : new String[]{"", "==", "a\0b", "k".repeat(1100)}) {
            assertFalse(sameBothWays("key '" + key + "'", written(one(key, 1))));
        }
    }

    @Test
    void aMapUnderAFlagSomeoneRegisteredIsRefused() {
        assertFalse(sameBothWays("map", home().replace("pvp: deny", "pvp:\n        a: 1")));
        assertFalse(sameBothWays("group map", home() + "      pvp-group:\n        a: 1\n"));
    }

    @Test
    void handEditsAreRefusedOrReadTheSame() {
        final String home = home();
        final String body = home.substring(home.indexOf('\n') + 1);
        for (final String refused : new String[]{
            "", "\n", "regions:\n", "regions: null\n", "\ufeff" + home, "# note\n" + home, home + "# note\n", home + "\n",
            home + "extra: 1\n", home + body, home + body.replace("  home", "  Home"), home.replace("\n", "\r\n"),
            home.replace("cuboid", "cuboid # note"),
            home.replace("cuboid", "cuboid "), home.replace("cuboid", "Cuboid"), home.replace("cuboid", "'cuboid'"),
            home.replace("cuboid", "cone"), home.replace("  home", "  'home'"), home.replace("  home", "\thome"),
            home.replace("    priority", "\n    priority"), home.replace("priority: 0", "priority: 010"),
            home.replace("priority: 0", "priority: +1"), home.replace("priority: 0", "priority: 0x1F"),
            home.replace("priority: 0", "priority: 1_0"), home.replace("priority: 0", "priority: -0"),
            home.replace("priority: 0", "priority: 99999999999"), home.replace("priority: 0", "priority: 1.0"),
            home.replace("priority: 0", "priority: \u0661"), home.replace("    priority: 0\n", ""),
            home.replaceFirst("min:\n {4}- 0\n {4}- 0\n {4}- 0", "min: [0, 0, 0]"),
            home.replaceFirst(" {4}- 255\n {4}- 15\n", "    - 255\n    - 15\n    - 9\n"),
            home.replaceFirst("players: \\[]", "players:\n      - Notch"),
            home.replaceFirst("players: \\[]", "players:\n      - 1-2-3-4-5"),
            home.replaceFirst("players: \\[]", "players:\n      - 51460127-E567-461A-8379-1E3AD4C403F1"),
            home.replaceFirst("players: \\[]", "players:"), home.replaceFirst("groups: \\[]", "groups:\n      - 12"),
            home + "      pvp: allow\n", home + "      PVP: allow\n",
            home.replace("pvp: deny", "pvp: &a deny"), home.replace("pvp: deny", "pvp: yes"),
            home.replace("pvp: deny", "pvp: 'deny'"), home.replace("pvp: deny", "pvp: \"\\x41\""),
            home.replace("pvp: deny", "pvp:"), home.replace("pvp: deny", "greeting: |\n        hi\n        there"),
            home.replace("pvp: deny", "greeting: hi\n        there"), home.replace("pvp: deny", "custom: -Infinity"),
            home.replace("pvp: deny", "custom: 1.50"), home.replace("pvp: deny", "custom: 1.5d"),
        }) {
            assertFalse(sameBothWays("hand edit", refused), refused);
        }
        for (final String read : new String[]{
            home.replace("    owners", "    parent: ghost\n    owners"),
            home.replace("    owners", "    parent: home\n    owners"), home.replace("deny", "maybe"),
            home.replace("deny", "5"), home + "      pvp-group: nobodyknows\n",
            home + "      other-group: members\n",
        }) {
            assertTrue(sameBothWays("hand edit", read), read);
        }
    }

    /**
     * SnakeYAML cannot write a lone surrogate, so the worlds holding one have no old file. It writes a
     * control character as binary, which Bukkit reads back as a different key on every load.
     */
    @Test
    void aFileFromTheOldWriterLoadsAsBefore() throws Exception {
        int files = 0;
        for (int seed = 0; seed < 150; seed++) {
            final String text;
            try {
                text = serializer.toYamlTree(random(new Random(seed), 4));
            } catch (final YAMLException _) {
                continue;
            }
            if (text.contains("!!binary")) {
                continue;
            }
            files++;
            sameBothWays("old writer, seed " + seed, text);
            final RegionManager loaded = new RegionManager();
            final RegionManager tree = new RegionManager();
            serializer.fromYaml(text, loaded);
            serializer.fromYamlTree(text, tree);
            assertEquals(state(tree), state(loaded));
        }
        assertTrue(files > 50, "only " + files + " old files to compare");
    }
}

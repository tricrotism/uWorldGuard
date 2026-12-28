package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.*;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The streamed save writes the document SnakeYAML would have: the same data comes back when Bukkit
 * reads either one, for every shape, flag kind and awkward string.
 */
class RegionSerializerTest {

    private static ProtectedCuboidRegion cuboid(final String id, final int x1, final int z1, final int x2, final int z2) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(x1, 0, z1), BlockVector3.at(x2, 255, z2));
    }

    private static RegionManager everything() {
        final RegionManager manager = new RegionManager();
        final ProtectedRegion parent = cuboid("district", -100, -100, 100, 100);
        parent.setFlag(Flags.PVP, State.DENY);
        manager.addRegion(parent);

        final ProtectedRegion claim = cuboid("claim_1-a", 0, 0, 15, 15);
        claim.setPriority(-3);
        claim.setParent(parent);
        claim.getOwners().addPlayer(UUID.fromString("51460127-e567-461a-8379-1e3ad4c403f1"));
        claim.getOwners().addPlayer(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        claim.getMembers().addGroup("Staff");
        claim.setFlag(Flags.GREETING, "<yellow>Welcome: it's \"home\" # here\n\tsecond line ünï ✓");
        claim.setFlag(Flags.HEAL_AMOUNT, 1.5);
        claim.setFlag(Flags.HEAL_DELAY, 3);
        claim.setFlag(Flags.NOTIFY_ENTER, true);
        claim.setFlag(Flags.NONPLAYER_PROTECTION_DOMAINS, Set.of("on", "<<", "plain words"));
        claim.setFlag(Flags.PVP, State.ALLOW);
        claim.setFlagGroup(Flags.PVP, RegionGroup.NON_MEMBERS);
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put("a", 1);
        kept.put("b", List.of("x", "-1", "x#y", " lead", "trail ", "", "yes", "~"));
        kept.put("c", Map.of("d", true, "e", 2.25));
        kept.put("f", Map.of());
        claim.putUnresolvedFlag("custom-map", kept);
        claim.putUnresolvedFlag("custom-text", "hello: world");
        claim.putUnresolvedFlag("custom-number", 3.5);
        claim.putUnresolvedFlag("custom-list", List.of());
        manager.addRegion(claim);

        manager.addRegion(cuboid("123", 200, 200, 210, 210));
        manager.addRegion(cuboid("yes", 300, 300, 310, 310));
        manager.addRegion(new ProtectedPolygonRegion("poly",
            List.of(BlockVector3.at(0, 0, 0), BlockVector3.at(10, 0, 0), BlockVector3.at(-5, 0, 10)), 10, 60));
        manager.addRegion(new ProtectedCylinderRegion("cyl", 50, 50, 5, 7, 0, 100));
        manager.addRegion(new ProtectedSphereRegion("ball", 80, 64, 80, 4, 5, 6));
        manager.addRegion(new ProtectedPolyhedronRegion("gem", List.of(BlockVector3.at(0, 0, 0),
            BlockVector3.at(10, 0, 0), BlockVector3.at(0, 10, 0), BlockVector3.at(0, 0, 10))));
        final Map<String, ProtectedRegion> parts = new LinkedHashMap<>();
        parts.put("pit", cuboid("pit", 40, 40, 50, 50));
        parts.put("ring", new ProtectedSphereRegion("ring", 45, 30, 45, 8, 3, 8));
        manager.addRegion(new ProtectedCompositeRegion("mine", parts));
        manager.addRegion(new ProtectedCarvedRegion("arena", cuboid("s", 100, 100, 140, 140),
            Map.of("stands", cuboid("stands", 110, 110, 120, 120))));
        final GlobalProtectedRegion global = new GlobalProtectedRegion();
        global.setFlag(Flags.PVP, State.DENY);
        manager.addRegion(global);
        return manager;
    }

    private static Map<String, Object> read(final String text) throws Exception {
        final YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().pathSeparator((char) 0);
        yaml.loadFromString(text);
        return plain(yaml);
    }

    private static Map<String, Object> plain(final ConfigurationSection section) {
        final Map<String, Object> out = new LinkedHashMap<>();
        for (final String key : section.getKeys(false)) {
            final Object value = section.get(key);
            out.put(key, value instanceof ConfigurationSection child ? plain(child) : value);
        }
        return out;
    }

    @Test
    void theStreamedDocumentReadsBackAsTheTreeOne() throws Exception {
        final RegionManager manager = everything();
        final RegionSerializer serializer = new RegionSerializer();

        final String streamed = serializer.streamed(manager);

        assertNotNull(streamed, "nothing here needs a YAML library");
        assertEquals(read(serializer.toYamlTree(manager)), read(streamed));
    }

    @Test
    void aStreamedDocumentLoadsAndSavesToTheSameText() throws Exception {
        final RegionSerializer serializer = new RegionSerializer();
        final String first = serializer.toYaml(everything());
        final RegionManager loaded = new RegionManager();
        serializer.fromYaml(first, loaded);

        assertEquals(first, serializer.toYaml(loaded));
    }

    @Test
    void charactersYamlRefusesRawStillLoad() throws Exception {
        final String text = "a\nb \u0081 \u009f   ￾ ￿ 😀 lone \ud800 end";
        final RegionManager manager = new RegionManager();
        final ProtectedRegion claim = cuboid("claim", 0, 0, 15, 15);
        claim.setFlag(Flags.GREETING, text);
        manager.addRegion(claim);
        final RegionSerializer serializer = new RegionSerializer();

        final String streamed = serializer.streamed(manager);
        assertNotNull(streamed);
        final RegionManager loaded = new RegionManager();
        serializer.fromYaml(streamed, loaded);

        final ProtectedRegion read = loaded.getRegion("claim");
        assertNotNull(read);
        assertEquals(text, read.getFlag(Flags.GREETING));
    }

    @Test
    void aValueOnlyAYamlLibraryCanWriteFallsBackToTheTree() throws Exception {
        final RegionManager manager = new RegionManager();
        final ProtectedRegion claim = cuboid("claim", 0, 0, 15, 15);
        claim.putUnresolvedFlag("odd", Set.of("a"));
        manager.addRegion(claim);
        final RegionSerializer serializer = new RegionSerializer();

        assertNull(serializer.streamed(manager));
        assertEquals(read(serializer.toYamlTree(manager)), read(serializer.toYaml(manager)));
    }

    private static final String CLAIM = "    type: cuboid\n    min: [0, 0, 0]\n    max: [9, 9, 9]\n";

    private static Set<String> load(final String text) throws Exception {
        final RegionManager manager = new RegionManager();
        new RegionSerializer().fromYaml(text, manager);
        final Set<String> ids = new TreeSet<>();
        manager.getRegions().forEach(region -> ids.add(region.getId()));
        return ids;
    }

    /**
     * Bukkit leaves a name with nothing under it out, and the next save would then drop the region.
     */
    @Test
    void aRegionNameWithNothingUnderItIsRefused() {
        for (final String empty : List.of("  spawn:\n", "  spawn:   \n", "  spawn: # todo\n", "  \"spawn\":\r\n",
            "  spawn:\n\n", "  spawn:\n  # its flags\n    # were here\n")) {
            for (final String text : List.of("regions:\n" + empty + "  shop:\n" + CLAIM,
                "regions:\n  shop:\n" + CLAIM + empty + "  mine:\n" + CLAIM,
                "regions:\n  shop:\n" + CLAIM + empty + "version: 1\n")) {
                final Exception refused = assertThrows(Exception.class, () -> load(text), text);
                assertTrue(refused.getMessage().contains("spawn"), refused.getMessage());
            }
        }
    }

    /**
     * What an admin may leave behind while editing: empty lists under a region, comments, wide or narrow
     * indents, inline maps, and other sections that have empty names of their own.
     */
    @Test
    void handEditedFilesThatHoldEveryRegionStillLoad() throws Exception {
        assertEquals(Set.of("shop", "spawn"), load("regions:\n  spawn: # the town\n    # wide\n" + CLAIM
            + "    owners:\n    members:\n    flags:\n  # between\n\n  shop: {type: cuboid, min: [1, 1, 1], max: [2, 2, 2]}\n"));
        assertEquals(Set.of("shop", "spawn"), load(("regions:\n        spawn:\n" + CLAIM.replace("    ", "          ")
            + "          flags:\n        shop:\n" + CLAIM.replace("    ", "         ")).replace("\n", "\r\n")));
        assertEquals(Set.of("spawn"), load("notes:\n  spawn:\n  shop:\nregions:\n  spawn:\n" + CLAIM
            + "    flags:\n      greeting: |\n        shop:\n        mine:\n      farewell: \"a\n         b:\"\nother:\n  shop:\n  x: 1\n"));
        assertEquals(Set.of("spawn"), load("regions: {spawn: {type: cuboid, min: [1, 1, 1], max: [2, 2, 2]}}\n"));
        assertEquals(Set.of(), load("regions: {}\n"));
    }

    /**
     * Endings that look as if something were missing and are complete. A false alarm locks the world.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "# TODO ask Bob about:\n",
        "#  old-shop:\n#    type: cuboid\n#    flags:\n",
        "  # old-shop:\n",
        "    flags:\n",
        "    members:\n",
        "    members:\n      players:\n",
        "    owners:\n      players: []\n      groups:\n",
        "    parent:\n",
        "    flags:",
        "    flags:\r\n\r\n",
        "    flags:\n      greeting: |\n        Welcome!\n        Rules:\n",
        "    flags:\n      greeting: >\n        Welcome!\n        Vote for us:",
        "    flags:\n      greeting: \"Welcome\n  rules:\n  none\"\n",
        "    flags:\n      greeting: 'Welcome\n  rules:\n\n  prices:\n  none'\n",
        "    flags:\n      greeting: \"Welcome\n  rules:\"\n",
        "other:\n  spawn:\n"
    })
    void anEndingThatOnlyLooksCutOffIsComplete(final String ending) throws Exception {
        assertEquals(Set.of("spawn"), load("regions:\n  spawn:\n" + CLAIM + ending));
        if (!ending.startsWith("other")) {
            final String separate = ending.endsWith("\n") ? ending : ending + "\n";
            assertEquals(Set.of("shop", "spawn"), load("regions:\n  spawn:\n" + CLAIM + separate + "  shop:\n" + CLAIM));
        }
    }

    @Test
    void anEmptyRegionIsFoundBehindTextThatOnlyLooksLikeOne() {
        for (final String after : List.of("", "  shop:\n" + CLAIM)) {
            final Exception refused = assertThrows(Exception.class, () -> load("regions:\n  spawn:\n" + CLAIM
                + "    flags:\n      greeting: \"Welcome\n  rules:\n  none\"\n  market:\n" + after));
            assertTrue(refused.getMessage().contains("'market'"), refused.getMessage());
        }
    }

    @Test
    void anEmptyWorldWritesAnEmptyMap() throws Exception {
        final RegionSerializer serializer = new RegionSerializer();

        assertEquals(read(serializer.toYamlTree(new RegionManager())), read(serializer.toYaml(new RegionManager())));
    }
}

package com.tricrotism.uworldguard.storage;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.yaml.snakeyaml.error.YAMLException;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The quick look may only let a document through that the full check has nothing against. When it cannot
 * tell it costs time, nothing else.
 */
class DistinctNamesTest {

    private static final String HAND_EDITED = """
        # our spawn
        regions:
          spawn:
            type: cuboid
            min: [1, -2, 3]
            max:
              - 10
              - 20
              - 30
            priority: 5   # above the market

            owners:
              players:
              - 51460127-e567-461a-8379-1e3ad4c403f1
              groups: []
            flags:
              greeting: "&aHi: \\"you\\" # there"
              farewell: 'it''s over'
              pvp: deny
          "12":
            type: cuboid
            min: [1, 2, 3]
            max: [1, 2, 3]
            flags: {}
        """;

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private static boolean loads(final String text) {
        try {
            new YamlConfiguration().loadFromString(text);
            return true;
        } catch (final InvalidConfigurationException | RuntimeException _) {
            return false;
        }
    }

    private static boolean isFine(final String text) {
        try {
            RegionNames.checkFully(text);
            return true;
        } catch (final InvalidConfigurationException | YAMLException _) {
            return false;
        }
    }

    @Test
    void aFileEditedByHandNeedsNoFullCheck() {
        assertTrue(isFine(HAND_EDITED));
        assertTrue(DistinctNames.proven(HAND_EDITED));
        assertTrue(DistinctNames.proven(HAND_EDITED.replace("\n", "\r\n")));
        assertTrue(DistinctNames.proven(HAND_EDITED.replace("over", "\ud83d\ude00 ünï")));
        assertFalse(DistinctNames.proven(HAND_EDITED.replace("over", "\ud83d")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "regions:\n  a:\n    type: x\n  a:\n    type: y\n",
        "regions:\n  a:\n    type: x\n  A:\n    type: y\n",
        "regions:\n  a:\n    type: x\n  \"a\":\n    type: y\n",
        "regions:\n  12:\n    type: x\n  \"12\":\n    type: y\n",
        "regions:\n  a:\n    type: x\nregions:\n  b:\n    type: y\n",
        "regions:\n  a:\n    type: x\n    type: y\n",
        "regions:\n  a:\n    flags:\n      pvp: deny\n      PVP: allow\n",
        "regions:\n  a:\n    flags:\n      pvp: deny\n    flags:\n      tnt: deny\n",
        "regions:\n  a:\n    parts:\n      one:\n        type: x\n        type: y\n",
        "regions:\n  a:\n    min: [1,\n      2]\n    min: 3\n",
        "regions:\n  a:\n",
        "regions:\n  a:\n  b:\n    type: x\n",
        "regions:\n  a:\n    type: x\n  b:\n# nothing",
        "regions:\n  a: {type: x, type: y}\n",
        "regions:\n  a:\n    list:\n    - b: 1\n      b: 2\n",
        "regions:\n  a:\n    text: |\n      hello\n    text: b\n"
    })
    void whatTheFullCheckRefusesIsNeverLetThrough(final String text) {
        assertTrue(loads(text), "has to be a mistake only the check finds");
        assertFalse(isFine(text));
        assertFalse(DistinctNames.proven(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "a: b\n  c\n", "a: \"b\n  c: d\"\n", "a: 'b\n  c'\n", "a: |\n  b: c\n", "a: >\n  b\n", "a: &x b\n", "a: *x\n", "a: !!str b\n",
        "? a\n: b\n", "a: {b: c}\n", "a: [b: c]\n", "a: [b, [c]]\n", "- a\n", "a:\n- b: c\n", "a:\n- - b\n", "a:\n-\n", "\ta: b\n",
        "a:\tb\n", "a\u0085b: c\n", "a: b\u2028c: d\n", "a: b\rc: d\n", "\ufeffa: b\n", "---\na: b\n", "a: b\n...\n", "%YAML 1.1\n---\na: b\n",
        "12: a\n", "yes: a\n", "~: a\n", "<<: a\n", "\"a\\x62\": c\n", "a:\n  - b\n - c\n", "a: b\n- c\n", "a: b\n  - c\n", "a:\n  - b\n    - c\n",
        "a:\n    b: c\n  d: e\n", "a: \"b\" c\n", "a: 'b'c'\n", "a : b\n", "a:b\n", "a: b: c\n"
    })
    void whatItDoesNotKnowGoesToTheFullCheck(final String text) {
        assertFalse(DistinctNames.proven(text));
    }

    /**
     * Files as uWorldGuard and as Bukkit write them, with random edits, some with several.
     */
    @Test
    void itNeverDisagreesWithTheFullCheck() {
        final RegionSerializer serializer = new RegionSerializer();
        int proven = 0;
        int refused = 0;
        for (int seed = 0; seed < 4000; seed++) {
            final Random random = new Random(seed);
            String text;
            try {
                text = switch (seed % 4) {
                    case 0 -> HAND_EDITED;
                    case 1 -> serializer.toYaml(RegionDocuments.random(random, 3));
                    default -> serializer.toYamlTree(RegionDocuments.random(random, 3));
                };
            } catch (final YAMLException _) {
                continue;
            }
            for (int edits = random.nextInt(4); edits > 0 && !text.isEmpty(); edits--) {
                text = random.nextInt(3) == 0 ? RegionDocuments.corrupt(text, random) : RegionDocuments.rearrange(text, random);
            }
            if (!loads(text)) {
                continue;
            }
            final boolean fine = isFine(text);
            if (DistinctNames.proven(text)) {
                assertTrue(fine, "seed " + seed + " was let through\n" + text);
                proven++;
            }
            refused += fine ? 0 : 1;
        }
        assertTrue(proven > 300, "only " + proven + " documents were let through");
        assertTrue(refused > 100, "only " + refused + " documents had something against them");
    }
}

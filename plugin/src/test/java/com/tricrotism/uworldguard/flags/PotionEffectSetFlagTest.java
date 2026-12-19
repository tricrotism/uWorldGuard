package com.tricrotism.uworldguard.flags;

import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * give-effects used to be saved with Bukkit's legacy names, which the loader could not read back, so
 * effects like jump boost and strength vanished on the next restart.
 */
class PotionEffectSetFlagTest {

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void aSavedValueReadsBack() {
        final Set<PotionEffect> typed = Flags.GIVE_EFFECTS.parse("JUMP_BOOST:1,STRENGTH,NIGHT_VISION");
        assertNotNull(typed);

        final Object saved = Flags.GIVE_EFFECTS.marshal(typed);
        assertEquals(List.of("JUMP_BOOST:1", "STRENGTH:0", "NIGHT_VISION:0"), saved);
        final Set<PotionEffect> loaded = Flags.GIVE_EFFECTS.unmarshal(saved);
        assertNotNull(loaded);
        assertEquals(3, loaded.size());
    }

    @Test
    void legacyNamesFromOlderSavesStillLoad() {
        final Set<PotionEffect> loaded = Flags.GIVE_EFFECTS.unmarshal(List.of("JUMP:1", "INCREASE_DAMAGE:0"));
        assertNotNull(loaded);
        assertTrue(loaded.stream().anyMatch(e -> e.getType().equals(PotionEffectType.JUMP_BOOST) && e.getAmplifier() == 1));
        assertTrue(loaded.stream().anyMatch(e -> e.getType().equals(PotionEffectType.STRENGTH)));
    }

    @Test
    void namespacedKeysParse() {
        final Set<PotionEffect> parsed = Flags.GIVE_EFFECTS.parse("minecraft:speed:2,minecraft:haste");
        assertNotNull(parsed);
        assertTrue(parsed.stream().anyMatch(e -> e.getType().equals(PotionEffectType.SPEED) && e.getAmplifier() == 2));
        assertTrue(parsed.stream().anyMatch(e -> e.getType().equals(PotionEffectType.HASTE)));
    }

    @Test
    void aMisspeltEffectRefusesTheWholeValue() {
        assertNull(Flags.GIVE_EFFECTS.parse("SPEED,NOT_AN_EFFECT"));
    }
}

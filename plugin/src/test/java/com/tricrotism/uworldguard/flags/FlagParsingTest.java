package com.tricrotism.uworldguard.flags;

import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionEffect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Typed flag values are all or nothing, so a typo is refused rather than stored short. Stored values
 * stay lenient, so one unknown entry does not cost a region the whole list.
 */
class FlagParsingTest {

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void aMisspeltMaterialRefusesTheWholeValue() {
        assertNull(Flags.DENY_INTERACT.parse("LEVER,STONE_BUTON"));
        assertEquals(List.of("STONE_BUTON"), Flags.DENY_INTERACT.unreadableTokens("LEVER,STONE_BUTON"));
        assertEquals(Set.of(Material.LEVER, Material.STONE_BUTTON), Flags.DENY_INTERACT.parse("lever, stone_button"));
    }

    @Test
    void storedMaterialsKeepWhatReads() {
        assertEquals(Set.of(Material.LEVER), Flags.DENY_INTERACT.unmarshal(List.of("LEVER", "STONE_BUTON")));
    }

    @Test
    void aMisspeltEntityRefusesTheWholeValue() {
        assertNull(Flags.DENY_SPAWN.parse("creeper,zombe"));
        assertEquals(Set.of(EntityType.CREEPER), Flags.DENY_SPAWN.unmarshal(List.of("minecraft:creeper", "zombe")));
    }

    @Test
    void storedEffectsKeepWhatReads() {
        final Set<PotionEffect> loaded = Flags.GIVE_EFFECTS.unmarshal(List.of("SPEED:1", "NOT_AN_EFFECT"));
        assertNotNull(loaded);
        assertEquals(1, loaded.size());
        assertNotNull(Flags.GIVE_EFFECTS.unmarshal("SPEED:1,NOT_AN_EFFECT"), "a single stored string is lenient too");
    }

    @Test
    void doublesMustBeFinite() {
        assertNull(Flags.WALK_SPEED.parse("NaN"));
        assertNull(Flags.WALK_SPEED.parse("Infinity"));
        assertNull(Flags.WALK_SPEED.unmarshal(Double.NaN));
        assertEquals(0.3, Flags.WALK_SPEED.parse(" 0.3 "));
    }

    @Test
    void itemCooldownsReadSecondsIntoTicks() {
        final Map<Material, Integer> parsed = Flags.ITEM_COOLDOWNS.parse("iron_spear:2.5,netherite_spear:3");
        assertEquals(Map.of(Material.IRON_SPEAR, 50, Material.NETHERITE_SPEAR, 60), parsed);
        assertThrows(UnsupportedOperationException.class, () -> parsed.put(Material.STICK, 1));

        final Object saved = Flags.ITEM_COOLDOWNS.marshal(parsed);
        assertEquals(parsed, Flags.ITEM_COOLDOWNS.unmarshal(saved));
        assertEquals("IRON_SPEAR:2.5,NETHERITE_SPEAR:3", Flags.ITEM_COOLDOWNS.toInput(parsed));
    }

    @Test
    void anyBadCooldownTokenRefusesTheWholeValue() {
        assertNull(Flags.ITEM_COOLDOWNS.parse("iron_spear:0"));
        assertNull(Flags.ITEM_COOLDOWNS.parse("iron_spear:3601"));
        assertNull(Flags.ITEM_COOLDOWNS.parse("iron_spear:NaN"));
        assertNull(Flags.ITEM_COOLDOWNS.parse("iron_spear"));
        assertNull(Flags.ITEM_COOLDOWNS.parse("iron_spear:2,not_an_item:2"));
        assertNull(Flags.ITEM_COOLDOWNS.parse("water:2"), "water has no item form");
        assertEquals(List.of("not_an_item:2"), Flags.ITEM_COOLDOWNS.unreadableTokens("iron_spear:2,not_an_item:2"));
        assertEquals(Map.of(Material.IRON_SPEAR, 40), Flags.ITEM_COOLDOWNS.unmarshal(List.of("IRON_SPEAR:2", "GONE:2")));
    }
}

package com.tricrotism.uworldguard.integration;

import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.domains.Association;
import com.sk89q.worldguard.protection.association.RegionAssociable;
import com.sk89q.worldguard.protection.flags.BooleanFlag;
import com.sk89q.worldguard.protection.flags.DoubleFlag;
import com.sk89q.worldguard.protection.flags.EnumFlag;
import com.sk89q.worldguard.protection.flags.Flag;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.IntegerFlag;
import com.sk89q.worldguard.protection.flags.LocationFlag;
import com.sk89q.worldguard.protection.flags.MapFlag;
import com.sk89q.worldguard.protection.flags.RegionGroup;
import com.sk89q.worldguard.protection.flags.SetFlag;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.flags.StringFlag;
import com.sk89q.worldguard.protection.flags.TimestampFlag;
import com.sk89q.worldguard.protection.flags.UUIDFlag;
import com.sk89q.worldguard.protection.flags.VectorFlag;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import com.tricrotism.uworldguard.wgcompat.RegionAdapters;
import com.tricrotism.uworldguard.wgcompat.WrappedRegionSet;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What a flag answers before anybody has set it, compared with WorldGuard 7.0.14 by building one with
 * every constructor and asking both. A plugin such as ProtectionStones asks each flag for its region
 * group and fails on one without.
 */
class CompatFlagDefaultsTest {

    @Test
    void aFlagMadeWithoutAGroupAppliesToEverybody() {
        final StringFlag text = new StringFlag("text");
        for (final Flag<?> flag : List.of(text, new StringFlag("text", "a default"), new StateFlag("state", true),
            new BooleanFlag("boolean"), new IntegerFlag("integer"), new DoubleFlag("double"), new LocationFlag("location"),
            new VectorFlag("vector"), new UUIDFlag("uuid"), new TimestampFlag("timestamp"),
            new EnumFlag<>("enum", RegionGroup.class), new SetFlag<>("set", text), new MapFlag<>("map", text, text))) {
            assertNotNull(flag.getRegionGroupFlag(), flag.toString());
            assertEquals(RegionGroup.ALL, flag.getRegionGroupFlag().getDefault(), flag.toString());
            assertEquals(flag.getName() + "-group", flag.getRegionGroupFlag().getName());
        }
        assertEquals("a default", new StringFlag("text", "a default").getDefault());
        assertNull(text.getDefault());
        assertEquals(RegionGroup.OWNERS, new StringFlag("text", RegionGroup.OWNERS).getRegionGroupFlag().getDefault());
        assertNull(new StringFlag("text", (RegionGroup) null).getRegionGroupFlag(), "no group when asked for none");
    }

    @Test
    void theGroupOfATextFlagRegisteredByNameOnlyCanBeReadAndSetOnARegion() {
        final StringFlag flag = new StringFlag("compat-greeting-action");
        WorldGuard.getInstance().getFlagRegistry().register(flag);
        final RegionManager manager = new RegionManager();
        final ProtectedCuboidRegion claim =
            new ProtectedCuboidRegion("claim", BlockVector3.at(0, 0, 0), BlockVector3.at(15, 255, 15));
        manager.addRegion(claim);
        final ProtectedRegion region = RegionAdapters.region(claim, manager);
        region.setFlag(flag, "hello");
        final RegionAssociable stranger = regions -> Association.NON_MEMBER;

        assertNull(region.getFlag(flag.getRegionGroupFlag()));
        assertEquals("hello", at(manager).queryValue(stranger, flag));

        region.setFlag(flag.getRegionGroupFlag(), RegionGroup.MEMBERS);
        assertEquals(RegionGroup.MEMBERS, region.getFlag(flag.getRegionGroupFlag()));
        assertNull(at(manager).queryValue(stranger, flag));
    }

    private static WrappedRegionSet at(final RegionManager manager) {
        return WrappedRegionSet.of(manager.getApplicableRegions(3, 64, 3), manager);
    }

    @Test
    void theBuiltInFlagsAnswerAsInWorldGuard() {
        assertEquals(RegionGroup.ALL, Flags.TELE_LOC.getRegionGroupFlag().getDefault());
        assertEquals(RegionGroup.MEMBERS, Flags.SPAWN_LOC.getRegionGroupFlag().getDefault());
        assertNull(Flags.NONPLAYER_PROTECTION_DOMAINS.getRegionGroupFlag());

        assertTrue(Flags.BUILD.implicitlySetWithMembership());
        assertTrue(Flags.BUILD.usesMembershipAsDefault());
        assertTrue(Flags.BUILD.requiresSubject());
        assertTrue(Flags.BUILD.preventsAllowOnGlobal());
        assertFalse(Flags.PVP.usesMembershipAsDefault());

        assertTrue(Flags.DENY_MESSAGE.getDefault().contains("%what%"));
        assertTrue(Flags.TELE_MESSAGE.getDefault().contains("%id%"));
        assertNotNull(Flags.ENTRY_DENY_MESSAGE.getDefault());
        assertNotNull(Flags.EXIT_DENY_MESSAGE.getDefault());
    }
}

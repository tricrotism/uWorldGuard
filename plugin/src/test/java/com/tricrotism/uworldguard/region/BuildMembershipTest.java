package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * WorldGuard's membership rules for building, entry and exit, and the manager edits that used to
 * leave the region tree or the flag counts half updated.
 */
class BuildMembershipTest {

    private static ProtectedCuboidRegion cuboid(final String id, final int x1, final int z1, final int x2, final int z2) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(x1, 0, z1), BlockVector3.at(x2, 255, z2));
    }

    @Test
    void overlappingClaimsAtOnePriorityNeedMembershipOfBoth() {
        final RegionManager manager = new RegionManager();
        final UUID alice = UUID.randomUUID();
        final UUID bob = UUID.randomUUID();
        final ProtectedCuboidRegion x = cuboid("x", 0, 0, 31, 31);
        x.getOwners().addPlayer(alice);
        final ProtectedCuboidRegion y = cuboid("y", 16, 16, 47, 47);
        y.getOwners().addPlayer(bob);
        manager.addRegion(x);
        manager.addRegion(y);

        assertTrue(manager.getApplicableRegions(4, 64, 4).canBuild(alice));
        assertFalse(manager.getApplicableRegions(20, 64, 20).canBuild(alice), "alice is not a member of y");
        assertFalse(manager.getApplicableRegions(20, 64, 20).canBuild(bob), "bob is not a member of x");
    }

    @Test
    void aParentAtTheSamePriorityDefersToItsChild() {
        final RegionManager manager = new RegionManager();
        final UUID alice = UUID.randomUUID();
        final ProtectedCuboidRegion parent = cuboid("p", 0, 0, 63, 63);
        parent.getOwners().addPlayer(UUID.randomUUID());
        final ProtectedCuboidRegion child = cuboid("c", 8, 8, 23, 23);
        child.getMembers().addPlayer(alice);
        manager.addRegion(parent);
        manager.addRegion(child);
        child.setParent(parent);

        assertTrue(manager.getApplicableRegions(16, 64, 16).canBuild(alice));
        assertFalse(manager.getApplicableRegions(40, 64, 40).canBuild(alice), "outside the child only the parent applies");
    }

    @Test
    void aGlobalRegionWithMembersProtectsTheWilderness() {
        final RegionManager manager = new RegionManager();
        final UUID builder = UUID.randomUUID();
        final GlobalProtectedRegion global = new GlobalProtectedRegion();
        manager.addRegion(global);
        assertTrue(manager.getApplicableRegions(500, 64, 500).canBuild(UUID.randomUUID()));

        global.getMembers().addPlayer(builder);

        assertTrue(manager.getApplicableRegions(500, 64, 500).canBuild(builder));
        assertFalse(manager.getApplicableRegions(500, 64, 500).canBuild(UUID.randomUUID()));
        assertFalse(manager.getApplicableRegions(500, 64, 500).canBuild(null));

        global.setFlag(Flags.BUILD, State.ALLOW);
        assertTrue(manager.getApplicableRegions(500, 64, 500).canBuild(UUID.randomUUID()), "an explicit build flag still wins");
    }

    @Test
    void entryDenyExemptsMembersUnlessQualified() {
        final RegionManager manager = new RegionManager();
        final UUID alice = UUID.randomUUID();
        final UUID bob = UUID.randomUUID();
        final ProtectedCuboidRegion town = cuboid("town", 0, 0, 63, 63);
        town.getMembers().addPlayer(bob);
        final ProtectedCuboidRegion vault = cuboid("vault", 8, 8, 23, 23);
        vault.setPriority(10);
        vault.setFlag(Flags.ENTRY, State.DENY);
        vault.getMembers().addPlayer(alice);
        manager.addRegion(town);
        manager.addRegion(vault);

        final ApplicableRegionSet set = manager.getApplicableRegions(16, 64, 16);
        assertFalse(set.testStateExemptingMembers(Flags.ENTRY, bob));
        assertTrue(set.testStateExemptingMembers(Flags.ENTRY, alice));
        assertFalse(set.testStateExemptingMembers(Flags.ENTRY, null));

        vault.setFlagGroup(Flags.ENTRY, RegionGroup.MEMBERS);
        final ApplicableRegionSet qualified = manager.getApplicableRegions(16, 64, 16);
        assertFalse(qualified.testStateExemptingMembers(Flags.ENTRY, alice), "an explicit group covers members");
        assertTrue(qualified.testStateExemptingMembers(Flags.ENTRY, bob));
    }

    @Test
    void aReplacementThatWouldCloseACycleChangesNothing() {
        final RegionManager manager = new RegionManager();
        final ProtectedCuboidRegion a = cuboid("a", 0, 0, 15, 15);
        final ProtectedCuboidRegion b = cuboid("b", 0, 0, 15, 15);
        manager.addRegion(a);
        manager.addRegion(b);
        b.setParent(a);
        final ProtectedCuboidRegion newA = cuboid("a", 0, 0, 31, 31);
        newA.setParent(b);

        assertThrows(IllegalArgumentException.class, () -> manager.addRegion(newA));
        assertSame(a, manager.getRegion("a"));
        assertSame(a, b.getParent());
        assertSame(manager, a.uwgOwner());
    }

    @Test
    void removingAChildReleasesItsParent() {
        final RegionManager manager = new RegionManager();
        final ProtectedCuboidRegion parent = cuboid("p", 0, 0, 63, 63);
        final ProtectedCuboidRegion child = cuboid("c", 8, 8, 23, 23);
        manager.addRegion(parent);
        manager.addRegion(child);
        child.setParent(parent);
        assertTrue(parent.uwgHasChildren());

        manager.removeRegion("c");

        assertFalse(parent.uwgHasChildren());
    }

    @Test
    void cylindersAndSpheresRefuseBoxesPastTheIntRange() {
        assertThrows(IllegalArgumentException.class,
            () -> new ProtectedCylinderRegion("c", Integer.MAX_VALUE - 2, 0, 5, 5, 0, 10));
        assertThrows(IllegalArgumentException.class,
            () -> new ProtectedSphereRegion("s", 0, Integer.MIN_VALUE + 1, 0, 5, 5, 5));
        assertDoesNotThrow(() -> new ProtectedSphereRegion("s", Integer.MAX_VALUE - 5, 0, 0, 5, 5, 5));
    }
}

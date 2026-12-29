package com.tricrotism.uworldguard.integration;

import com.sk89q.worldguard.domains.Association;
import com.sk89q.worldguard.protection.FlagValueCalculator;
import com.sk89q.worldguard.protection.RegionResultSet;
import com.sk89q.worldguard.protection.association.Associables;
import com.sk89q.worldguard.protection.association.RegionAssociable;
import com.sk89q.worldguard.protection.association.RegionOverlapAssociation;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.sk89q.worldguard.protection.regions.RegionQuery;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.GlobalProtectedRegion;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import com.tricrotism.uworldguard.wgcompat.RegionAdapters;
import com.tricrotism.uworldguard.wgcompat.UuidSubject;
import com.tricrotism.uworldguard.wgcompat.WrappedRegionSet;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What another plugin hears when it asks for the {@code build} flag where regions lie over each
 * other. Every expected answer here is what WorldGuard 7.0.14 gives for the same regions.
 */
class CompatBuildAnswerTest {

    private static final com.tricrotism.uworldguard.flags.StateFlag BUILD =
        com.tricrotism.uworldguard.flags.Flags.BUILD;
    private static final com.tricrotism.uworldguard.flags.StateFlag PASSTHROUGH =
        com.tricrotism.uworldguard.flags.Flags.PASSTHROUGH;
    private static final UUID OWNER = new UUID(0, 1);
    private static final UUID STRANGER = new UUID(0, 2);

    private final RegionManager manager = new RegionManager();

    private record Player(UUID uwgUuid) implements RegionAssociable, UuidSubject {

        @Override
        public Association getAssociation(final List<ProtectedRegion> regions) {
            return associationOf(uwgUuid, regions);
        }
    }

    private static Association associationOf(final UUID uuid, final List<ProtectedRegion> regions) {
        boolean member = false;
        for (final ProtectedRegion region : regions) {
            if (region.isOwner(uuid)) {
                return Association.OWNER;
            }
            member |= region.isMember(uuid);
        }
        return member ? Association.MEMBER : Association.NON_MEMBER;
    }

    private ProtectedCuboidRegion add(final String id, final int priority, final State build) {
        final ProtectedCuboidRegion region =
            new ProtectedCuboidRegion(id, BlockVector3.at(0, 0, 0), BlockVector3.at(15, 255, 15));
        region.setPriority(priority);
        if (build != null) {
            region.setFlag(BUILD, build);
        }
        manager.addRegion(region);
        return region;
    }

    private GlobalProtectedRegion addGlobal() {
        final GlobalProtectedRegion global = new GlobalProtectedRegion();
        manager.addRegion(global);
        return global;
    }

    private WrappedRegionSet here() {
        return WrappedRegionSet.of(manager.getApplicableRegions(3, 64, 3), manager);
    }

    private RegionResultSet hereAsList() {
        final WrappedRegionSet set = here();
        return new RegionResultSet(new ArrayList<>(set.getRegions()), set.uwgGlobalRegion());
    }

    /**
     * Asks as a player and as an associable that is not one, in a set from a query and in a set a
     * plugin built from a list, through every method that can be asked for the flag.
     */
    private void assertBuild(final StateFlag.State expected, final UUID uuid) {
        final RegionAssociable foreign = regions -> associationOf(uuid, regions);
        for (final RegionAssociable subject : List.of(new Player(uuid), foreign)) {
            assertAnswer(expected, here(), subject);
            assertAnswer(expected, hereAsList(), subject);
        }
    }

    private static void assertAnswer(
        final StateFlag.State expected, final com.sk89q.worldguard.protection.ApplicableRegionSet set,
        final RegionAssociable subject
    ) {
        assertEquals(expected, set.queryState(subject, Flags.BUILD));
        assertEquals(expected == StateFlag.State.ALLOW, set.testState(subject, Flags.BUILD));
        assertEquals(expected, set.queryValue(subject, Flags.BUILD));
        assertEquals(expected == null ? List.of() : List.of(expected),
            List.copyOf(set.queryAllValues(subject, Flags.BUILD)));
    }

    @Test
    void aClaimIsNotOpenedByTheAllowOfARegionUnderIt() {
        add("district", 1, State.ALLOW);
        add("claim", 10, null).getOwners().addPlayer(OWNER);

        assertBuild(null, STRANGER);
        assertBuild(StateFlag.State.ALLOW, OWNER);
        assertNull(here().queryState(new Player(STRANGER), Flags.BUILD, Flags.PVP));
        assertNull(here().queryState(null, Flags.BUILD));
        assertNull(here().queryState(Associables.constant(Association.NON_MEMBER), Flags.BUILD));
    }

    @Test
    void aClaimOwnerIsNotRefusedByTheDenyUnderTheClaim() {
        add("district", 1, State.DENY);
        add("claim", 10, null).getOwners().addPlayer(OWNER);

        assertBuild(StateFlag.State.ALLOW, OWNER);
        assertBuild(null, STRANGER);
    }

    @Test
    void aGlobalDenyCountsOutsideEveryClaimOnly() {
        addGlobal().setFlag(BUILD, State.DENY);
        assertBuild(StateFlag.State.DENY, OWNER);

        add("claim", 0, null).getOwners().addPlayer(OWNER);

        assertBuild(StateFlag.State.ALLOW, OWNER);
        assertBuild(null, STRANGER);
    }

    @Test
    void aGlobalAllowOpensNoClaim() {
        addGlobal().setFlag(BUILD, State.ALLOW);
        add("claim", 0, null).getOwners().addPlayer(OWNER);

        assertBuild(null, STRANGER);
    }

    @Test
    void aGlobalPassthroughDenyRefusesStrangersInTheWilderness() {
        final GlobalProtectedRegion global = addGlobal();
        global.setFlag(PASSTHROUGH, State.DENY);
        assertBuild(null, STRANGER);

        global.setFlag(PASSTHROUGH, State.ALLOW);
        assertBuild(StateFlag.State.ALLOW, STRANGER);
    }

    @Test
    void aPassthroughRegionLetsTheOneUnderItAnswer() {
        add("district", 1, State.ALLOW);
        add("marker", 10, null).setFlag(PASSTHROUGH, State.ALLOW);

        assertBuild(StateFlag.State.ALLOW, STRANGER);
    }

    @Test
    void aValueForAnotherGroupIsNoValue() {
        add("district", 1, State.ALLOW);
        final ProtectedCuboidRegion claim = add("claim", 10, State.ALLOW);
        claim.setFlagGroup(BUILD, RegionGroup.MEMBERS);
        claim.getOwners().addPlayer(OWNER);

        assertBuild(null, STRANGER);
        assertBuild(StateFlag.State.ALLOW, OWNER);
    }

    @Test
    void aDenyWinsAtEqualPriority() {
        add("open", 5, State.ALLOW);
        add("shut", 5, State.DENY).getOwners().addPlayer(OWNER);
        assertEquals(StateFlag.State.DENY, here().queryState(new Player(OWNER), Flags.BUILD));
        assertEquals(StateFlag.State.DENY, hereAsList().queryState(new Player(OWNER), Flags.BUILD));
        assertEquals(2, here().queryAllValues(new Player(OWNER), Flags.BUILD).size());
    }

    @Test
    void membershipIsNeededInEveryRegionAtTheTop() {
        add("mine", 5, null).getOwners().addPlayer(OWNER);
        assertBuild(StateFlag.State.ALLOW, OWNER);

        add("theirs", 5, null);
        assertBuild(null, OWNER);
    }

    @Test
    void aMemberOfALowerRegionIsAStrangerInTheClaim() {
        add("district", 1, null).getOwners().addPlayer(OWNER);
        add("claim", 10, null);

        assertBuild(null, OWNER);
        final RegionAssociable foreign = regions -> associationOf(OWNER, regions);
        assertFalse(RegionQuery.uwgTestBuild(here(), foreign, Flags.BLOCK_BREAK));
        assertFalse(RegionQuery.uwgTestBuild(hereAsList(), new Player(OWNER), Flags.BLOCK_BREAK));
        assertEquals(FlagValueCalculator.Result.FAIL,
            new FlagValueCalculator(new ArrayList<>(here().getRegions()), null).getMembership(new Player(OWNER)));
    }

    @Test
    void aChildAnswersForItsParent() {
        final ProtectedCuboidRegion town = add("town", 5, State.DENY);
        final ProtectedCuboidRegion plot = add("plot", 5, State.ALLOW);
        plot.setParent(town);
        assertBuild(StateFlag.State.ALLOW, STRANGER);

        plot.setFlag(BUILD, null);
        assertBuild(StateFlag.State.DENY, STRANGER);

        town.setFlag(BUILD, null);
        plot.getMembers().addPlayer(OWNER);
        assertBuild(StateFlag.State.ALLOW, OWNER);

        plot.getMembers().removePlayer(OWNER);
        town.getOwners().addPlayer(OWNER);
        assertBuild(StateFlag.State.ALLOW, OWNER);
        assertBuild(null, STRANGER);
    }

    @Test
    void aMachineInTheParentRegionBelongsToTheChild() {
        final ProtectedCuboidRegion town = add("town", 0, null);
        add("plot", 5, null).setParent(town);
        final RegionAssociable inTown = new RegionOverlapAssociation(Set.of(RegionAdapters.region(town, manager)));

        assertEquals(StateFlag.State.ALLOW, here().queryState(inTown, Flags.BUILD));
        assertNull(here().queryState(new RegionOverlapAssociation(Set.of()), Flags.BUILD));
    }

    @Test
    void anEditCountsForTheNextQuestion() {
        final ProtectedCuboidRegion district = add("district", 1, null);
        final ProtectedCuboidRegion claim = add("claim", 10, null);
        assertBuild(null, STRANGER);

        claim.setFlag(PASSTHROUGH, State.ALLOW);
        district.setFlag(BUILD, State.ALLOW);
        assertBuild(StateFlag.State.ALLOW, STRANGER);

        claim.setFlag(PASSTHROUGH, null);
        assertBuild(null, STRANGER);
    }
}

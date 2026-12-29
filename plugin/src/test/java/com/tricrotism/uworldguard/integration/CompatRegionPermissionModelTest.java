package com.tricrotism.uworldguard.integration;

import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.bukkit.BukkitWorldConfiguration;
import com.sk89q.worldguard.chest.ChestProtection;
import com.sk89q.worldguard.internal.permission.RegionPermissionModel;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StringFlag;
import com.sk89q.worldguard.protection.regions.ProtectedCuboidRegion;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.tricrotism.uworldguard.wgcompat.WgCompatBridge;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ChestShop, LWC and BreweryX let a player past their region check when
 * {@code mayIgnoreRegionProtection} says yes, so it has to follow the bypass and nothing else. The
 * other answers are those WorldGuard 7.0.14 gives for the same permissions.
 */
class CompatRegionPermissionModelTest {

    private final Set<String> granted = new HashSet<>();
    private final Set<UUID> bypassing = new HashSet<>();
    private PlayerMock player;

    @BeforeEach
    void setUp() {
        final ServerMock server = MockBukkit.mock();
        player = server.addPlayer();
        WgCompatBridge.bypassCheck(asked -> bypassing.contains(asked.getUniqueId()));
    }

    @AfterEach
    void tearDown() {
        WgCompatBridge.bypassCheck(asked -> false);
        MockBukkit.unmock();
    }

    private RegionPermissionModel model(final UUID id, final boolean isPlayer) {
        return new RegionPermissionModel((Actor) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{Actor.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "Ann";
                case "isPlayer" -> isPlayer;
                case "hasPermission" -> granted.contains((String) args[0]);
                default -> InvocationHandler.invokeDefault(proxy, method, args);
            }));
    }

    private RegionPermissionModel model() {
        return model(player.getUniqueId(), true);
    }

    private static ProtectedRegion region(final String id) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9));
    }

    @Test
    void onlyAnActiveBypassIgnoresProtection() {
        assertFalse(model().mayIgnoreRegionProtection(null));

        granted.addAll(Set.of("uworldguard.bypass", "worldguard.region.bypass", "worldguard.region.bypass.world"));
        assertFalse(model().mayIgnoreRegionProtection(null), "the permission alone, with bypass off");

        bypassing.add(player.getUniqueId());
        assertTrue(model().mayIgnoreRegionProtection(null));
        assertFalse(model(new UUID(0, 9), true).mayIgnoreRegionProtection(null), "somebody who is not online");
    }

    @Test
    void theConsoleIgnoresProtectionWithThePermission() {
        assertFalse(model(new UUID(0, 0), false).mayIgnoreRegionProtection(null));
        granted.add("uworldguard.bypass");
        assertTrue(model(new UUID(0, 0), false).mayIgnoreRegionProtection(null));
    }

    @Test
    void ownersMembersAndStrangersNeedTheirOwnFormOfThePermission() {
        final ProtectedRegion own = region("Home");
        own.getOwners().addPlayer(player.getUniqueId());
        final ProtectedRegion joined = region("shop");
        joined.getMembers().addPlayer(player.getUniqueId());
        final ProtectedRegion other = region("bank");

        granted.add("worldguard.region.redefine.own.home");
        assertTrue(model().mayRedefine(own));

        granted.clear();
        granted.addAll(Set.of("worldguard.region.redefine.home", "worldguard.region.redefine.shop"));
        assertFalse(model().mayRedefine(own));
        assertFalse(model().mayRedefine(joined));

        granted.addAll(Set.of("worldguard.region.redefine.member.home", "worldguard.region.redefine.member.shop"));
        assertTrue(model().mayRedefine(own), "an owner counts as a member");
        assertTrue(model().mayRedefine(joined));
        assertFalse(model().mayRedefine(other));

        granted.add("worldguard.region.redefine.bank");
        assertTrue(model().mayRedefine(other));
    }

    @Test
    void uWorldGuardsOwnPermissionCountsForTheSameCommand() {
        assertFalse(model().mayRedefine(region("bank")));
        granted.add("uworldguard.region.redefine");
        assertTrue(model().mayRedefine(region("bank")));
        assertFalse(model().mayDelete(region("bank")));
        assertFalse(model().mayClaim());
    }

    @Test
    void claimingFollowsWorldGuardsPermissions() {
        granted.add("worldguard.region.claim");
        assertTrue(model().mayClaim());
        assertFalse(model().mayClaimRegionsUnbounded());
        granted.add("worldguard.region.unlimited");
        assertTrue(model().mayClaimRegionsUnbounded());
    }

    @Test
    void aFlagValueIsReducedToLettersAndDigits() {
        granted.add("worldguard.region.flag.flags.greeting.hellotothefinevillag.bank");
        assertTrue(model().maySetFlag(region("bank"), Flags.GREET_MESSAGE, "Hello, to the FINE village!"));
        assertFalse(model().maySetFlag(region("bank"), Flags.GREET_MESSAGE, null));
        granted.add("worldguard.region.flag.flags.greeting.unset.bank");
        assertTrue(model().maySetFlag(region("bank"), Flags.GREET_MESSAGE, null));
    }

    @Test
    void flagsThatRunCommandsNeedTheConsolePermission() {
        final StringFlag flag = new StringFlag("console-command-on-entry");
        granted.addAll(Set.of("uworldguard.region.flag",
            "worldguard.region.flag.flags.console-command-on-entry.bank"));
        assertFalse(model().maySetFlag(region("bank"), flag));
        assertFalse(model().maySetFlag(region("bank"), flag, "op Ann"));
        granted.add("uworldguard.region.flag.console");
        assertTrue(model().maySetFlag(region("bank"), flag));
    }

    @Test
    void aParentIsAskedForToo() {
        granted.add("worldguard.region.setparent.shop");
        assertTrue(model().maySetParent(region("shop"), null));
        assertFalse(model().maySetParent(region("shop"), region("bank")));
        granted.add("worldguard.region.setparent.bank");
        assertTrue(model().maySetParent(region("shop"), region("bank")));
    }

    @Test
    void listingOnesOwnRegionsIsASeparatePermission() {
        granted.add("worldguard.region.list.own");
        assertTrue(model().mayList("ann"));
        assertFalse(model().mayList("Bob"));
        assertFalse(model().mayList());
    }

    @Test
    void signsProtectNoChests() {
        final ChestProtection protection =
            new BukkitWorldConfiguration(null, "world", null).getChestProtection();
        assertFalse(protection.isProtected(null, null));
        assertFalse(protection.isProtectedPlacement(null, null));
        assertFalse(protection.isAdjacentChestProtected(null, null));
        assertFalse(protection.isChest(null));
    }
}

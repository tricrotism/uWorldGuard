package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.flags.Flag;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.flags.StateFlag;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.jspecify.annotations.NullMarked;

import java.util.List;
import java.util.Set;

/**
 * The regions a locked world holds in place of its own: the global region and one region over
 * everything, both denying every built-in flag that defaults to allow except the ones in
 * {@link #STILL_ALLOWED}.
 *
 * <p>Setting the flags is what makes the lock reach every caller. A handler that first asks whether
 * any region uses a flag, or whether the world has any region at all, gets a yes, and a plugin asking
 * through the API or the WorldGuard layer is refused the way any region refuses it. The covering
 * region is there for callers that take a place without regions for wilderness.
 *
 * <p>Denying is the default, so a flag added later is locked too unless it is listed here.
 */
@NullMarked
final class LockedRegions {

    static final String ID = "__locked__";

    /**
     * What stays possible: walking, flying, teleporting and leaving, talking, a player's own body and
     * items, and world upkeep that a deny would harm. {@code smelt} and {@code brew} burn fuel for
     * nothing while denied, {@code chunk-unload} holds chunks in memory, and {@code mob-spawning} would
     * leave a newly generated world without its first animals.
     */
    private static final Set<Flag<?>> STILL_ALLOWED = Set.of(
        Flags.ENTRY, Flags.EXIT, Flags.EXIT_VIA_TELEPORT, Flags.ENDERPEARL, Flags.CHORUS_TELEPORT,
        Flags.CHAMBERED_ENDERPEARL, Flags.GLIDE, Flags.NETHER_PORTALS, Flags.USE_DRIPLEAF,
        Flags.SEND_CHAT, Flags.RECEIVE_CHAT,
        Flags.FALL_DAMAGE, Flags.NATURAL_HEALTH_REGEN, Flags.NATURAL_HUNGER_DRAIN,
        Flags.ITEM_DROP, Flags.ITEM_PICKUP, Flags.ITEM_DURABILITY, Flags.INVENTORY_CRAFT, Flags.GOAT_HORN,
        Flags.MOB_DROPS, Flags.EXP_DROPS, Flags.MOB_SPAWNING,
        Flags.SMELT, Flags.BREW, Flags.CHUNK_UNLOAD);

    private static final int EDGE = 30_000_000;

    private LockedRegions() {}

    static List<ProtectedRegion> create() {
        final ProtectedRegion everywhere = new ProtectedCuboidRegion(ID,
            BlockVector3.at(-EDGE, Short.MIN_VALUE, -EDGE), BlockVector3.at(EDGE, Short.MAX_VALUE, EDGE));
        everywhere.setPriority(Integer.MAX_VALUE);
        final List<ProtectedRegion> regions = List.of(new GlobalProtectedRegion(), everywhere);
        for (final ProtectedRegion region : regions) {
            for (final Flag<?> flag : Flags.uwgBuiltIns()) {
                if (flag instanceof StateFlag state && state.getDefault() == State.ALLOW && !STILL_ALLOWED.contains(flag)) {
                    region.setFlag(state, State.DENY);
                }
            }
        }
        return regions;
    }
}

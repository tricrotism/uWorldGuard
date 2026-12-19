package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.config.EventGate;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.flags.StateFlag;
import com.tricrotism.uworldguard.region.ApplicableRegionSet;
import com.tricrotism.uworldguard.region.RegionQuery;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Enforces the three stepped-on flags. {@code crop-trample} covers farmland reverting to dirt and
 * losing the crop on top, {@code egg-trample} covers turtle and sniffer eggs, and
 * {@code use-dripleaf} rides the same events.
 *
 * <p>A player usually arrives as a PHYSICAL interaction and a mob as an
 * {@link EntityInteractEvent}, but which one fires depends on the block. Both handlers therefore
 * judge against whoever stepped whenever the event names them.
 *
 * <p>Brittle ice (26.4) cracks and breaks under entities, and is judged as {@code block-break} by
 * the player stepping, riding or owning the entity. Mobs with nobody behind them get the same
 * cross-border check as other mob block changes, and a denied {@code block-break} stops them
 * outright. Read from the 26.4 server: an entity's step cracks it through
 * {@code EntityChangeBlockEvent} ({@link EntityListener#onMobGrief}), and the cracks then spread and
 * break the block through {@code BlockFadeEvent} with no entity ({@link NaturalListener#onFade}).
 * This listener also covers the PHYSICAL and {@link EntityInteractEvent} routes that turtle eggs use.
 */
@NullMarked
public final class CropTrampleListener implements Listener {

    /**
     * Brittle ice, missing before 26.4.
     */
    static final @Nullable Material BRITTLE_ICE = Material.matchMaterial("BRITTLE_ICE");

    private final RegionQuery query;

    public CropTrampleListener(final RegionQuery query) {
        this.query = query;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerTrample(final PlayerInteractEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (event.getAction() != Action.PHYSICAL) {
            return;
        }
        final Block block = event.getClickedBlock();
        if (block == null) {
            return;
        }
        final Player player = event.getPlayer();
        final Material type = block.getType();
        if (type == Material.BIG_DRIPLEAF) {
            if (query.usesFlag(block.getWorld(), Flags.USE_DRIPLEAF)
                && !query.testState(block, Flags.USE_DRIPLEAF, player) && !Bypass.has(player)) {
                event.setCancelled(true);
            }
            return;
        }
        final StateFlag flag = type == BRITTLE_ICE ? Flags.BLOCK_BREAK : trampleFlag(type);
        if (flag == null) {
            return;
        }
        if (!query.getApplicableRegions(block).testBuild(player.getUniqueId(), flag) && !Bypass.has(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityTrample(final EntityInteractEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        final Block block = event.getBlock();
        if (block == null) {
            return;
        }
        final Material type = block.getType();
        if (type == BRITTLE_ICE) {
            if (!mayBreakBrittleIce(query, block, event.getEntity())) {
                event.setCancelled(true);
            }
            return;
        }
        final StateFlag flag = trampleFlag(type);
        if (flag == null || !query.usesFlag(block.getWorld(), flag)) {
            return;
        }
        final Player stepping = event.getEntity() instanceof Player player ? player : null;
        if (!query.testState(block, flag, stepping) && (stepping == null || !Bypass.has(stepping))) {
            event.setCancelled(true);
        }
    }

    /**
     * Whether {@code entity} may crack or break the brittle ice at {@code block}: by build rights
     * for a player behind it, else by the cross-border rule for machines and mobs. A denied
     * {@code block-break} there refuses a mob too, even one inside its own region.
     *
     * @param query  the region query
     * @param block  the brittle ice
     * @param entity whatever is on it
     * @return {@code true} when the change may happen
     */
    static boolean mayBreakBrittleIce(final RegionQuery query, final Block block, final Entity entity) {
        final ApplicableRegionSet at = query.getApplicableRegions(block);
        final Player player = Attackers.riderOrOf(entity);
        if (player != null) {
            return at.testBuild(player.getUniqueId(), Flags.BLOCK_BREAK) || Bypass.has(player);
        }
        if (at.queryExplicitState(Flags.BLOCK_BREAK, null) == State.DENY) {
            return false;
        }
        return at.size() == 0
            || MachineListener.machineMayAct(query.getApplicableRegions(entity), at, Flags.BLOCK_BREAK);
    }

    private static @Nullable StateFlag trampleFlag(final Material type) {
        return switch (type) {
            case FARMLAND -> Flags.CROP_TRAMPLE;
            case TURTLE_EGG, SNIFFER_EGG -> Flags.EGG_TRAMPLE;
            default -> null;
        };
    }
}

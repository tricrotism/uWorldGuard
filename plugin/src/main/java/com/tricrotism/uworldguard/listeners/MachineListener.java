package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.config.EventGate;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.flags.StateFlag;
import com.tricrotism.uworldguard.region.ApplicableRegionSet;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.text.MessageService;
import io.papermc.paper.event.block.VaultChangeStateEvent;
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Chest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jspecify.annotations.NullMarked;

import java.util.Objects;

/**
 * Automated and station-based block machinery: crafters, hoppers, copper golems, dispensers, enchanting tables,
 * brewing stands, furnaces, TNT priming, sponges, and trial-chamber vaults. None of these run through
 * a player's build or interact check once placed, so each is its own way to keep acting inside a
 * region long after whoever set it up has gone.
 */
@NullMarked
public final class MachineListener implements Listener {

    /**
     * Where a copper golem was spawned, as {@code {x, y, z}} in its persistent data. A golem built
     * before this was recorded gets the first place it is judged at.
     */
    private static final NamespacedKey GOLEM_HOME = Objects.requireNonNull(NamespacedKey.fromString("uworldguard:golem_home"));

    private final RegionContainerImpl container;
    private final RegionQuery query;
    private final MessageService messages;

    public MachineListener(
        final RegionContainerImpl container, final RegionQuery query, final MessageService messages
    ) {
        this.container = container;
        this.query = query;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrafterCraft(final CrafterCraftEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (denies(event.getBlock(), Flags.CRAFTER)) {
            event.setCancelled(true);
        }
    }

    /**
     * Whether {@code flag} is set anywhere in the block's world and denies at the block. The world is
     * resolved once for both tests.
     */
    private boolean denies(final Block block, final StateFlag flag) {
        final RegionManager manager = container.get(block.getWorld());
        return manager != null && manager.anyRegionUses(flag)
            && !manager.getApplicableRegions(block.getX(), block.getY(), block.getZ()).testState(flag);
    }

    /**
     * Hopper and dropper transfers, judged at both ends. A hopper or hopper minecart just outside a
     * region, under it or beside it, pulls from a chest inside: the destination is outside, so only the
     * source sees the flag. A chain pushing into a region is caught at the destination. Either end
     * denying stops the move. The destination is tested first and the source only when it passes.
     *
     * <p>With the flag unset the border still holds: a hopper may not pull from or push into a region
     * it does not stand in, as in WorldGuard. The end that moves the item answers for the other one,
     * like a dispenser for its target. A double chest is judged at both halves, so a chest half
     * outside a claim does not open its partner inside.
     *
     * <p>This is the hottest event the plugin listens to, it fires for every item every hopper moves,
     * and {@code getLocation()} allocates. So the work is laddered:
     * <ul>
     *   <li>no region sets the flag and no world holds a claim: two array walks, nothing allocated;</li>
     *   <li>the end being acted on is outside every region: one location and one lookup;</li>
     *   <li>both ends inside the same regions: two locations, two lookups and an identity test, since
     *       positions the same regions contain share one set.</li>
     * </ul>
     *
     * <p>A transfer never crosses worlds, so one end's world answers the per-world flag test and the
     * event gate for both. {@code InventoryMoveItemEvent} is not an inventory event, so the gate is
     * consulted by world and name here.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHopperTransfer(final InventoryMoveItemEvent event) {
        final boolean flaggedAnywhere = container.anyRegionUses(Flags.HOPPER_TRANSFER);
        if (!flaggedAnywhere && !container.anyClaims()) {
            return;
        }
        final Inventory initiator = event.getInitiator();
        final Inventory destination = event.getDestination();
        final boolean pulling = initiator == destination || initiator.equals(destination);
        final Inventory target = pulling ? event.getSource() : destination;
        // A double chest's own location is its midpoint, which floors into one half, so each half is judged.
        final DoubleChestInventory doubleChest = target instanceof DoubleChestInventory chest ? chest : null;
        final Location targetAt = (doubleChest != null ? doubleChest.getLeftSide() : target).getLocation();
        final Location known = targetAt != null ? targetAt : initiator.getLocation();
        if (known == null) {
            return;
        }
        final World world = known.getWorld();
        if (EventGate.disabled(world, HOPPER_EVENT)) {
            return;
        }
        final RegionManager manager = container.get(world);
        if (manager == null) {
            return;
        }
        final boolean flagged = flaggedAnywhere && manager.anyRegionUses(Flags.HOPPER_TRANSFER);
        final ApplicableRegionSet first = manager.getApplicableRegions(known.getBlockX(), known.getBlockY(), known.getBlockZ());
        if (flagged && !first.testState(Flags.HOPPER_TRANSFER)) {
            event.setCancelled(true);
            return;
        }
        ApplicableRegionSet otherHalf = null;
        if (doubleChest != null && targetAt != null) {
            final Location rightAt = doubleChest.getRightSide().getLocation();
            if (rightAt != null) {
                final ApplicableRegionSet right = manager.getApplicableRegions(
                    rightAt.getBlockX(), rightAt.getBlockY(), rightAt.getBlockZ());
                if (right != first) {
                    if (flagged && !right.testState(Flags.HOPPER_TRANSFER)) {
                        event.setCancelled(true);
                        return;
                    }
                    otherHalf = right;
                }
            }
        }
        if (targetAt == null || !flagged && first.size() == 0 && (otherHalf == null || otherHalf.size() == 0)) {
            return;
        }
        final Location actorAt = initiator.getLocation();
        if (actorAt == null) {
            return;
        }
        final ApplicableRegionSet atActor = manager.getApplicableRegions(actorAt.getBlockX(), actorAt.getBlockY(), actorAt.getBlockZ());
        if (atActor != first && (flagged && !atActor.testState(Flags.HOPPER_TRANSFER)
            || !machineMayAct(atActor, first, Flags.HOPPER_TRANSFER))
            || otherHalf != null && !machineMayAct(atActor, otherHalf, Flags.HOPPER_TRANSFER)) {
            event.setCancelled(true);
        }
    }

    /**
     * Records where every copper golem is spawned, for {@link #onGolemTarget}.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGolemSpawn(final CreatureSpawnEvent event) {
        if (event.getEntityType() == EntityType.COPPER_GOLEM) {
            homeOf(event.getEntity());
        }
    }

    private static int[] homeOf(final Entity golem) {
        final PersistentDataContainer data = golem.getPersistentDataContainer();
        final int[] home = data.get(GOLEM_HOME, PersistentDataType.INTEGER_ARRAY);
        if (home != null && home.length == 3) {
            return home;
        }
        final int[] here = {Location.locToBlock(golem.getX()), Location.locToBlock(golem.getY()), Location.locToBlock(golem.getZ())};
        data.set(GOLEM_HOME, PersistentDataType.INTEGER_ARRAY, here);
        return here;
    }

    /**
     * Copper golems carry items between chests on their own, so one built outside a claim could
     * empty the copper chests there. A golem is a machine like a hopper: it may not take from or fill
     * a chest in a region it was not spawned in, unless {@code hopper-transfer} there says otherwise or
     * the two share a {@code nonplayer-protection-domains} name. It is judged from where it was spawned,
     * not where it stands, since unlike a hopper it can walk into the claim first. Both halves of a
     * double chest are judged, since the golem opens the pair.
     *
     * <p>Fires each time a golem weighs a chest, so a world with no claims and no flag returns on
     * two array walks, and a target outside every region costs one lookup.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onGolemTarget(final ItemTransportingEntityValidateTargetEvent event) {
        if (!event.isAllowed()
            || !container.anyRegionUses(Flags.HOPPER_TRANSFER) && !container.anyClaims()) {
            return;
        }
        if (EventGate.disabled(event)) {
            return;
        }
        final Entity golem = event.getEntity();
        final RegionManager manager = container.get(golem.getWorld());
        if (manager == null) {
            return;
        }
        final Block block = event.getBlock();
        final int x = block.getX();
        final int y = block.getY();
        final int z = block.getZ();
        final boolean flagged = manager.anyRegionUses(Flags.HOPPER_TRANSFER);
        final ApplicableRegionSet atTarget = manager.getApplicableRegions(x, y, z);
        ApplicableRegionSet atPartner = null;
        if (block.getBlockData() instanceof Chest chest && chest.getType() != Chest.Type.SINGLE) {
            final BlockFace partner = BuildProtectionListener.partnerOf(chest);
            atPartner = manager.getApplicableRegions(x + partner.getModX(), y, z + partner.getModZ());
        }
        if (!flagged && atTarget.size() == 0 && (atPartner == null || atPartner.size() == 0)) {
            return;
        }
        final int[] home = homeOf(golem);
        final ApplicableRegionSet atGolem = manager.getApplicableRegions(home[0], home[1], home[2]);
        if (!machineMayAct(atGolem, atTarget, Flags.HOPPER_TRANSFER)
            || atPartner != null && !machineMayAct(atGolem, atPartner, Flags.HOPPER_TRANSFER)) {
            event.setAllowed(false);
        }
    }

    /**
     * Whether a machine standing in {@code atSource} may act on a position in {@code atTarget}. An
     * explicit {@code flag} there decides outright. Unset, the machine may not reach into a region it
     * does not stand in, so a claim protected only by membership is safe from machinery beside it.
     */
    static boolean machineMayAct(
        final ApplicableRegionSet atSource,
        final ApplicableRegionSet atTarget,
        final StateFlag flag
    ) {
        if (atSource == atTarget) {
            return true;
        }
        final State explicit = atTarget.queryExplicitState(flag, null);
        return explicit != State.DENY && (explicit == State.ALLOW || !entersForeignRegion(atSource, atTarget));
    }

    private static final String HOPPER_EVENT = InventoryMoveItemEvent.class.getSimpleName();

    /**
     * A dispenser answers for where it stands, and — when what it dispenses becomes a block — for
     * where that block lands. A dispenser one block outside a region and aimed into it fills the
     * region with water or lava without a {@code BlockPlaceEvent} of anyone's, so the target is
     * tested too. Only items that act on that block get that far ({@link #actsOnTarget}): everything
     * else either leaves the world alone or arrives through an event of its own (a fire charge as
     * {@code BlockIgniteEvent}).
     *
     * <p>The target is protected the way a player's placement would be. An explicit
     * {@code block-place} decides outright. Unset, the fluid is refused when it lands in a region the
     * dispenser does not stand in, unless the two share a {@code nonplayer-protection-domains} name,
     * as pistons do. So a region protected only by membership is safe from a dispenser outside it.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDispense(final BlockDispenseEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        final Block block = event.getBlock();
        final RegionManager manager = container.get(block.getWorld());
        if (manager == null) {
            return;
        }
        final boolean reaches = actsOnTarget(event.getItem().getType());
        if (!reaches && !manager.anyRegionUses(Flags.DISPENSE)) {
            return;
        }
        final int x = block.getX();
        final int y = block.getY();
        final int z = block.getZ();
        final ApplicableRegionSet atDispenser = manager.getApplicableRegions(x, y, z);
        if (!atDispenser.testState(Flags.DISPENSE)) {
            event.setCancelled(true);
            return;
        }
        if (!reaches || !(block.getBlockData() instanceof Directional directional)) {
            return;
        }
        final BlockFace facing = directional.getFacing();
        final ApplicableRegionSet atTarget = manager.getApplicableRegions(
            x + facing.getModX(), y + facing.getModY(), z + facing.getModZ());
        if (!machineMayAct(atDispenser, atTarget, Flags.BLOCK_PLACE)) {
            event.setCancelled(true);
        }
    }

    /**
     * Whether {@code atTarget} holds a region {@code atSource} does not, skipping passthrough regions
     * since they protect nothing. A shared domain name opens the target, as for pistons.
     */
    static boolean entersForeignRegion(
        final ApplicableRegionSet atSource, final ApplicableRegionSet atTarget
    ) {
        for (int i = 0, n = atTarget.size(); i < n; i++) {
            final ProtectedRegion region = atTarget.get(i);
            if (region.getFlag(Flags.PASSTHROUGH) == State.ALLOW || contains(atSource, region)) {
                continue;
            }
            return !atTarget.flagSetIntersects(Flags.NONPLAYER_PROTECTION_DOMAINS,
                atSource.flagSetUnion(Flags.NONPLAYER_PROTECTION_DOMAINS));
        }
        return false;
    }

    private static boolean contains(final ApplicableRegionSet set, final ProtectedRegion region) {
        final String id = region.getId();
        for (int i = 0, n = set.size(); i < n; i++) {
            if (set.get(i).getId().equals(id)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Items a dispenser uses on the block in front of it with no event of their own to judge there:
     * a bucket filling or draining it, bone meal, a lighter, TNT primed in place, a shulker box set down,
     * and shears or a glass bottle harvesting a beehive.
     */
    private static boolean actsOnTarget(final Material item) {
        return switch (item) {
            case WATER_BUCKET, LAVA_BUCKET, POWDER_SNOW_BUCKET, BUCKET, BONE_MEAL, FLINT_AND_STEEL, TNT,
                 SHEARS, GLASS_BOTTLE -> true;
            default -> Tag.SHULKER_BOXES.isTagged(item);
        };
    }

    /**
     * Priming TNT — by redstone, fire, a flaming arrow, or another explosion. Distinct from
     * {@code tnt}, which governs the blast: this stops the block ever lighting.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTntPrime(final TNTPrimeEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (!denies(event.getBlock(), Flags.TNT_PRIME)) {
            return;
        }
        if (event.getPrimingEntity() instanceof Player player && Bypass.has(player)) {
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpongeAbsorb(final SpongeAbsorbEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (denies(event.getBlock(), Flags.SPONGE_ABSORB)) {
            event.setCancelled(true);
        }
    }

    /**
     * Opening a trial-chamber vault (1.21). The loot is one-per-player and unrecoverable, so a region
     * that wants its chambers left alone has no other way to say so.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVault(final VaultChangeStateEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        final ApplicableRegionSet set = query.getApplicableRegions(event.getBlock());
        final Player player = event.getPlayer();
        if (player == null) {
            if (!set.testState(Flags.VAULT_USE)) {
                event.setCancelled(true);
            }
            return;
        }
        if (set.testBuild(player.getUniqueId(), Flags.VAULT_USE) || Bypass.has(player)
            || set.flagSetContains(Flags.ALLOW_INTERACT, Material.VAULT, player.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        messages.sendRegionDeny(player, Flags.VAULT_USE, set);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEnchant(final EnchantItemEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        final Player player = event.getEnchanter();
        final ApplicableRegionSet set = query.getApplicableRegions(event.getEnchantBlock());
        if (set.testState(Flags.ENCHANT, player.getUniqueId()) || Bypass.has(player)) {
            return;
        }
        event.setCancelled(true);
        messages.sendRegionDeny(player, Flags.ENCHANT, set);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBrew(final BrewEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (denies(event.getBlock(), Flags.BREW)) {
            event.setCancelled(true);
        }
    }

    /**
     * Covers furnaces, smokers, blast furnaces and campfires in one go — they all arrive here as
     * {@link BlockCookEvent}, of which the furnace event is a subclass.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCook(final BlockCookEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (denies(event.getBlock(), Flags.SMELT)) {
            event.setCancelled(true);
        }
    }

}

package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.config.EventGate;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.packet.PacketHooks;
import com.tricrotism.uworldguard.region.ApplicableRegionSet;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.util.BlockVector3;
import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import io.papermc.paper.event.player.PlayerArmSwingEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.*;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.projectiles.ProjectileSource;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Item-use flags: {@code disable-completely} (right-click use, melee weapon, totem resurrect),
 * {@code disable-throw} (egg / snowball / ender pearl / xp bottle / ice ball), {@code wind-charge},
 * {@code goat-horn}, {@code villager-trade}, {@code deny-item-drops} / {@code deny-item-pickup}
 * (arrows and tridents included), {@code item-cooldowns}, and brushing reach. Each handler filters
 * cheaply and returns fast.
 *
 * <p>{@code item-cooldowns} maps an item to a cooldown in ticks, shown with the vanilla overlay. A
 * right-click use starts it on the next tick, and vanilla then refuses further uses until it ends. A
 * spear's jab ignores item cooldowns in vanilla, so for a jab only the lunge is held back: the jab
 * still lands and deals its damage during the cooldown, but the packet layer drops its Lunge push.
 *
 * <p>Every handler that resolves a region set first asks the registry whether any region on the
 * server sets the flag at all — a bitset test per world. On a server that uses none of these flags
 * that is the whole cost of the handler: no region resolved, nothing allocated.
 */
@NullMarked
public final class ItemUseListener implements Listener {

    /**
     * The 26.4 throwable ice ball. Null on servers without it.
     */
    private static final @Nullable EntityType ICE_BALL = EntityListener.entityType("ICE_BALL");

    /**
     * The 26.4 ice ball item. Null on servers without it.
     */
    private static final @Nullable Material ICE_BALL_ITEM = Material.matchMaterial("ICE_BALL");

    /**
     * Vanilla's survival block reach, for a player whose attribute cannot be read.
     */
    private static final double DEFAULT_REACH = 4.5;

    private static final long NANOS_PER_TICK = 50_000_000L;

    /**
     * Every spear, the items whose jab {@link #onSwing} handles.
     */
    private static final Set<Material> SPEARS = spears();

    private final RegionContainerImpl container;
    private final RegionQuery query;
    private final MessageService messages;
    private final Plugin plugin;

    public ItemUseListener(
        final Plugin plugin, final RegionContainerImpl container, final RegionQuery query,
        final MessageService messages
    ) {
        this.plugin = plugin;
        this.container = container;
        this.query = query;
        this.messages = messages;
    }

    /**
     * Not {@code ignoreCancelled}: for this event that means "the block was denied", which is true of
     * every click at air and of a throwable used against a protected block, and the item is still
     * used in both.
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(final PlayerInteractEvent event) {
        if (event.useItemInHand() == Event.Result.DENY || EventGate.disabled(event)) {
            return;
        }
        if (event.getItem() == null || !container.anyRegionUses(Flags.DISABLE_COMPLETELY)) {
            return;
        }
        final Player player = event.getPlayer();
        final Material item = event.getItem().getType();
        final ApplicableRegionSet set = query.getApplicableRegions(player);
        if (set.flagSetContains(Flags.DISABLE_COMPLETELY, item, player.getUniqueId())) {
            if (Bypass.has(player)) {
                return;
            }
            event.setCancelled(true);
            messages.sendRegionDeny(player, Flags.DISABLE_COMPLETELY, set);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMelee(final EntityDamageByEntityEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (!(event.getDamager() instanceof Player player)) {
            return;
        }
        if (!query.usesFlag(event.getEntity().getWorld(), Flags.DISABLE_COMPLETELY)) {
            return;
        }
        final Material weapon = player.getInventory().getItemInMainHand().getType();
        if (weapon.isAir()) {
            return;
        }
        final ApplicableRegionSet set = query.getApplicableRegions(event.getEntity());
        if (set.flagSetContains(Flags.DISABLE_COMPLETELY, weapon, player.getUniqueId())) {
            if (Bypass.has(player)) {
                return;
            }
            event.setCancelled(true);
            messages.sendRegionDeny(player, Flags.DISABLE_COMPLETELY, set);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onResurrect(final EntityResurrectEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (!container.anyRegionUses(Flags.DISABLE_COMPLETELY)) {
            return;
        }
        final EntityEquipment equipment = player.getEquipment();
        final boolean holdingTotem = equipment.getItemInMainHand().getType() == Material.TOTEM_OF_UNDYING
            || equipment.getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING;
        if (!holdingTotem) {
            return;
        }
        if (query.getApplicableRegions(player).flagSetContains(Flags.DISABLE_COMPLETELY, Material.TOTEM_OF_UNDYING, player.getUniqueId())) {
            if (Bypass.has(player)) {
                return;
            }
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onThrow(final ProjectileLaunchEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (!container.anyRegionUses(Flags.DISABLE_THROW)) {
            return;
        }
        final Projectile projectile = event.getEntity();
        if (!(projectile instanceof Egg || projectile instanceof Snowball
            || projectile instanceof EnderPearl || projectile instanceof ThrownExpBottle
            || projectile.getType() == ICE_BALL)) {
            return;
        }
        final ProjectileSource shooter = projectile.getShooter();
        if (!(shooter instanceof Player player)) {
            return;
        }
        final ApplicableRegionSet set = query.getApplicableRegions(player);
        if (Boolean.TRUE.equals(set.queryValue(Flags.DISABLE_THROW, player.getUniqueId()))) {
            if (Bypass.has(player)) {
                return;
            }
            event.setCancelled(true);
            messages.sendRegionDeny(player, Flags.DISABLE_THROW, set);
        }
    }

    /**
     * A cancelled ice ball launch does not give the ice ball back, unlike a snowball, so a throw that
     * {@code disable-throw} refuses is stopped at the click instead and {@link #onThrow} never sees it.
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onIceBallUse(final PlayerInteractEvent event) {
        if (ICE_BALL_ITEM == null || event.getMaterial() != ICE_BALL_ITEM || event.useItemInHand() == Event.Result.DENY
            || !event.getAction().isRightClick() || EventGate.disabled(event)
            || !container.anyRegionUses(Flags.DISABLE_THROW)) {
            return;
        }
        final Player player = event.getPlayer();
        final ApplicableRegionSet set = query.getApplicableRegions(player);
        if (Boolean.TRUE.equals(set.queryValue(Flags.DISABLE_THROW, player.getUniqueId())) && !Bypass.has(player)) {
            event.setUseItemInHand(Event.Result.DENY);
            messages.sendRegionDeny(player, Flags.DISABLE_THROW, set);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWindChargeThrow(final ProjectileLaunchEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (!(event.getEntity() instanceof WindCharge windCharge)
            || !(windCharge.getShooter() instanceof Player player)
            || !query.usesFlag(player.getWorld(), Flags.WIND_CHARGE)) {
            return;
        }
        final ApplicableRegionSet set = query.getApplicableRegions(player);
        if (!set.testState(Flags.WIND_CHARGE, player.getUniqueId())) {
            if (Bypass.has(player)) {
                return;
            }
            event.setCancelled(true);
            messages.sendRegionDeny(player, Flags.WIND_CHARGE, set);
        }
    }

    /**
     * Wind-charge knockback, the thrower included, so a charge thrown from outside cannot launch
     * anyone standing in a deny region. Uses Paper's event because Bukkit's
     * {@code EntityKnockbackByEntityEvent} is deprecated for removal. Only the base event declares a
     * handler list, so registering against this parent still receives every push subclass.
     *
     * <p>A burst is an explosion, and Paper names whoever caused it as the pusher: the thrower for a
     * thrown charge, the charge itself only when nobody threw it. A player is also the pusher of their
     * own TNT, so a player pusher counts only near a burst {@link EntityListener#onExplosionPrime}
     * marked.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWindChargeKnockback(final EntityPushedByEntityAttackEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        final Entity pushedBy = event.getPushedBy();
        if (event.getCause() != EntityKnockbackEvent.Cause.EXPLOSION
            || !(pushedBy instanceof Player || pushedBy instanceof AbstractWindCharge)) {
            return;
        }
        final Entity victim = event.getEntity();
        if (!query.usesFlag(victim.getWorld(), Flags.WIND_CHARGE)
            || pushedBy instanceof Player && !EntityListener.windBurstReaches(victim)) {
            return;
        }
        final boolean allowed = pushedBy instanceof Player player
            ? query.getApplicableRegions(victim).testState(Flags.WIND_CHARGE, player.getUniqueId())
            : query.testState(victim, Flags.WIND_CHARGE);
        if (allowed) {
            return;
        }
        if (pushedBy instanceof Player player && Bypass.has(player)) {
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTrade(final PlayerInteractEntityEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (!(event.getRightClicked() instanceof AbstractVillager villager)) {
            return;
        }
        final Player player = event.getPlayer();
        final ApplicableRegionSet set = query.getApplicableRegions(villager);
        if (!set.testState(Flags.VILLAGER_TRADE, player.getUniqueId())) {
            if (Bypass.has(player)) {
                return;
            }
            event.setCancelled(true);
            messages.sendRegionDeny(player, Flags.VILLAGER_TRADE, set);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrop(final PlayerDropItemEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        final Player player = event.getPlayer();
        final World world = player.getWorld();
        if (!query.usesFlag(world, Flags.ITEM_DROP) && !query.usesFlag(world, Flags.DENY_ITEM_DROPS)) {
            return;
        }
        final ApplicableRegionSet set = query.getApplicableRegions(player);
        if (!set.testState(Flags.ITEM_DROP, player.getUniqueId())) {
            if (Bypass.has(player)) {
                return;
            }
            event.setCancelled(true);
            messages.sendRegionDeny(player, Flags.ITEM_DROP, set);
            return;
        }
        if (set.worldUses(Flags.DENY_ITEM_DROPS)
            && set.flagSetContains(Flags.DENY_ITEM_DROPS, event.getItemDrop().getItemStack().getType(), player.getUniqueId())) {
            if (Bypass.has(player)) {
                return;
            }
            event.setCancelled(true);
            messages.sendRegionDeny(player, Flags.DENY_ITEM_DROPS, set);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(final EntityPickupItemEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        if (event.getEntity() instanceof Player player && pickupRefused(player, event.getItem())) {
            event.setCancelled(true);
        }
    }

    /**
     * Arrows and tridents lying in the world are picked up through their own event, not as items, so
     * they answer to the same {@code item-pickup} and {@code deny-item-pickup} rules here.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickupArrow(final PlayerPickupArrowEvent event) {
        if (!EventGate.disabled(event) && pickupRefused(event.getPlayer(), event.getItem())) {
            event.setCancelled(true);
        }
    }

    private boolean pickupRefused(final Player player, final Item item) {
        final World world = player.getWorld();
        if (!query.usesFlag(world, Flags.ITEM_PICKUP) && !query.usesFlag(world, Flags.DENY_ITEM_PICKUP)) {
            return false;
        }
        // A cancelled pickup fires again every tick, so the item is only read when the list is in use.
        final ApplicableRegionSet set = query.getApplicableRegions(player);
        return (!set.testState(Flags.ITEM_PICKUP, player.getUniqueId())
            || set.worldUses(Flags.DENY_ITEM_PICKUP)
            && set.flagSetContains(Flags.DENY_ITEM_PICKUP, item.getItemStack().getType(), player.getUniqueId()))
            && !Bypass.has(player);
    }

    /**
     * {@code goat-horn}: blowing a horn where the flag denies it for the player, in either hand.
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onGoatHorn(final PlayerInteractEvent event) {
        if (event.getMaterial() != Material.GOAT_HORN || event.useItemInHand() == Event.Result.DENY
            || !event.getAction().isRightClick() || EventGate.disabled(event)) {
            return;
        }
        final Player player = event.getPlayer();
        if (!query.usesFlag(player.getWorld(), Flags.GOAT_HORN)) {
            return;
        }
        final ApplicableRegionSet set = query.getApplicableRegions(player);
        if (set.testState(Flags.GOAT_HORN, player.getUniqueId()) || Bypass.has(player)) {
            return;
        }
        event.setUseItemInHand(Event.Result.DENY);
        messages.sendRegionDeny(player, Flags.GOAT_HORN, set);
    }

    /**
     * A brush keeps raycasting while it is held, so one started on a block outside a claim can be
     * swung onto suspicious sand or gravel inside it, and nothing fires for that. So starting a brush
     * is refused while any suspicious block within the player's reach lies where they could not
     * brush it by clicking. The clicked block itself is judged by {@link BuildProtectionListener}.
     *
     * <p>Runs only on a brush right-click, and reads blocks only when a region lies in reach.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBrush(final PlayerInteractEvent event) {
        if (event.getMaterial() != Material.BRUSH || event.getAction() != Action.RIGHT_CLICK_BLOCK
            || !container.anyClaims() || EventGate.disabled(event)) {
            return;
        }
        final Player player = event.getPlayer();
        final World world = player.getWorld();
        final RegionManager manager = container.get(world);
        if (manager == null) {
            return;
        }
        final AttributeInstance range = player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE);
        final double reach = (range != null ? range.getValue() : DEFAULT_REACH) + 1;
        final Location eye = player.getEyeLocation();
        final int r = (int) Math.ceil(reach);
        final int ex = eye.getBlockX();
        final int ey = eye.getBlockY();
        final int ez = eye.getBlockZ();
        final List<ProtectedRegion> near = manager.getRegionsIntersecting(
            BlockVector3.at(ex - r, ey - r, ez - r), BlockVector3.at(ex + r, ey + r, ez + r));
        if (near.isEmpty()) {
            return;
        }
        final UUID uuid = player.getUniqueId();
        final int minY = Math.max(ey - r, world.getMinHeight());
        final int maxY = Math.min(ey + r, world.getMaxHeight() - 1);
        final double reachSquared = reach * reach;
        for (int x = ex - r; x <= ex + r; x++) {
            for (int z = ez - r; z <= ez + r; z++) {
                for (int y = minY; y <= maxY; y++) {
                    final double dx = x + 0.5 - eye.getX();
                    final double dy = y + 0.5 - eye.getY();
                    final double dz = z + 0.5 - eye.getZ();
                    if (dx * dx + dy * dy + dz * dz > reachSquared || !inAny(near, x, y, z)) {
                        continue;
                    }
                    final Material type = world.getType(x, y, z);
                    if (type != Material.SUSPICIOUS_SAND && type != Material.SUSPICIOUS_GRAVEL) {
                        continue;
                    }
                    final ApplicableRegionSet set = manager.getApplicableRegions(x, y, z);
                    if (!set.testBuild(uuid, Flags.INTERACT, Flags.USE)
                        && !InteractFlags.explicitlyAllowed(set, uuid, type) && !Bypass.has(player)) {
                        event.setCancelled(true);
                        if (event.getHand() == EquipmentSlot.HAND) {
                            messages.sendRegionDeny(player, Flags.INTERACT, set);
                        }
                        return;
                    }
                }
            }
        }
    }

    private static boolean inAny(final List<ProtectedRegion> regions, final int x, final int y, final int z) {
        for (int i = 0, n = regions.size(); i < n; i++) {
            if (regions.get(i).contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code item-cooldowns} for a spear's jab. Neither client nor server checks an item cooldown
     * before a jab, and the Lunge push it carries is applied on the server and sent to the player as a
     * velocity. The client follows the jab with an arm swing, so the swing starts the cooldown and
     * tells the packet layer to drop the push of every jab until it ends. The jab itself still lands
     * and deals its damage.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwing(final PlayerArmSwingEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !container.anyRegionUses(Flags.ITEM_COOLDOWNS)) {
            return;
        }
        final Player player = event.getPlayer();
        final Material item = player.getInventory().getItemInMainHand().getType();
        if (!SPEARS.contains(item) || !query.usesFlag(player.getWorld(), Flags.ITEM_COOLDOWNS)) {
            return;
        }
        final Integer ticks = cooldownOf(player, item);
        if (ticks == null || Bypass.has(player)) {
            return;
        }
        if (!player.hasCooldown(item)) {
            player.setCooldown(item, ticks);
        }
        PacketHooks.blockLunge(player.getUniqueId(), System.nanoTime() + player.getCooldown(item) * NANOS_PER_TICK);
    }

    /**
     * {@code item-cooldowns} for a right-click use: ender pearls, wind charges and the like. Vanilla
     * already refuses a use during an item cooldown, but a cooldown set now would refuse this use
     * too, and some items set their own cooldown after the use. So the cooldown starts on the next
     * tick, on the player's own scheduler, raised to the flag's length if vanilla set a shorter one.
     * A click that ends up using nothing, a pearl held while opening a door for example, still starts
     * it.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onCooldownUse(final PlayerInteractEvent event) {
        if (event.useItemInHand() == Event.Result.DENY || !event.getAction().isRightClick()
            || !container.anyRegionUses(Flags.ITEM_COOLDOWNS)) {
            return;
        }
        final ItemStack stack = event.getItem();
        if (stack == null) {
            return;
        }
        final Player player = event.getPlayer();
        if (!query.usesFlag(player.getWorld(), Flags.ITEM_COOLDOWNS)) {
            return;
        }
        final Material item = stack.getType();
        final Integer ticks = cooldownOf(player, item);
        if (ticks == null || player.hasCooldown(item) || Bypass.has(player)) {
            return;
        }
        final int length = ticks;
        player.getScheduler().run(plugin, task -> {
            if (player.getCooldown(item) < length) {
                player.setCooldown(item, length);
            }
        }, null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(final PlayerQuitEvent event) {
        PacketHooks.forgetLunge(event.getPlayer().getUniqueId());
    }

    private static Set<Material> spears() {
        final Set<Material> spears = EnumSet.noneOf(Material.class);
        for (final Material material : Material.values()) {
            if (material.name().endsWith("_SPEAR")) {
                spears.add(material);
            }
        }
        return spears;
    }

    private @Nullable Integer cooldownOf(final Player player, final Material item) {
        final Map<Material, Integer> cooldowns =
            query.getApplicableRegions(player).queryValue(Flags.ITEM_COOLDOWNS, player.getUniqueId());
        if (cooldowns == null) {
            return null;
        }
        final Integer ticks = cooldowns.get(item);
        return ticks != null && ticks > 0 ? ticks : null;
    }
}

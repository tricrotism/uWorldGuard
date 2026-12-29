package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import io.papermc.paper.event.player.PlayerFlowerPotManipulateEvent;
import io.papermc.paper.event.player.PlayerInsertLecternBookEvent;
import io.papermc.paper.event.player.PlayerNameEntityEvent;
import io.papermc.paper.event.player.PlayerOpenSignEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.weather.LightningStrikeEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Refuses everything harmful in every world, for a server on which uWorldGuard could not finish
 * starting. Built to work when the rest of the plugin does not: it asks no region, flag, setting or
 * message, only whether a player has bypass on, and lets staff turn that on without the plugin's commands.
 *
 * <p>Players can still move, teleport, leave, talk, eat and fight monsters. Coarser than a locked world
 * is otherwise, as it does not have to tell one use of a block from another.
 */
@NullMarked
public final class LockdownListener implements Listener {

    /**
     * Refused by cancelling, unless {@link #isHarmless} says otherwise. Named one by one, so an event a
     * server version does not have costs only itself.
     */
    private static final List<Supplier<Class<? extends Event>>> REFUSED = List.of(
        () -> BlockBreakEvent.class, () -> BlockPlaceEvent.class, () -> SignChangeEvent.class,
        () -> PlayerBucketEmptyEvent.class, () -> PlayerBucketFillEvent.class, () -> PlayerBucketEntityEvent.class,
        () -> HangingPlaceEvent.class, () -> HangingBreakEvent.class, () -> EntityPlaceEvent.class,
        () -> PlayerInteractEntityEvent.class, () -> PlayerArmorStandManipulateEvent.class,
        () -> PlayerShearEntityEvent.class, () -> PlayerLeashEntityEvent.class, () -> PlayerUnleashEntityEvent.class,
        () -> PlayerNameEntityEvent.class, () -> PlayerFlowerPotManipulateEvent.class, () -> PlayerOpenSignEvent.class,
        () -> PlayerInsertLecternBookEvent.class, () -> PlayerTakeLecternBookEvent.class, () -> SheepDyeWoolEvent.class,
        () -> PlayerFishEvent.class,
        () -> EntityDamageByEntityEvent.class, () -> EntityCombustByEntityEvent.class, () -> PotionSplashEvent.class,
        () -> LingeringPotionSplashEvent.class, () -> AreaEffectCloudApplyEvent.class,
        () -> EntityPushedByEntityAttackEvent.class, () -> EntityTameEvent.class, () -> EntityBreedEvent.class,
        () -> VehicleDamageEvent.class, () -> VehicleDestroyEvent.class, () -> VehicleEnterEvent.class,
        () -> EntityChangeBlockEvent.class, () -> EntityInteractEvent.class, () -> LightningStrikeEvent.class,
        () -> TNTPrimeEvent.class, () -> BlockIgniteEvent.class, () -> BlockBurnEvent.class, () -> BlockSpreadEvent.class,
        () -> BlockFromToEvent.class, () -> BlockFormEvent.class, () -> BlockFadeEvent.class, () -> BlockGrowEvent.class,
        () -> BlockFertilizeEvent.class, () -> StructureGrowEvent.class, () -> LeavesDecayEvent.class,
        () -> MoistureChangeEvent.class, () -> SpongeAbsorbEvent.class, () -> PortalCreateEvent.class,
        () -> BlockPistonExtendEvent.class, () -> BlockPistonRetractEvent.class, () -> BlockDispenseEvent.class,
        () -> BlockShearEntityEvent.class, () -> CrafterCraftEvent.class, () -> InventoryMoveItemEvent.class);

    private static final String MAY_RELOAD = "uworldguard.reload";
    private static final Pattern OWN_COMMAND = Pattern.compile(
        "/(?:uworldguard:)?(?:uworldguard|uwg|worldguard|wg|region|regions|rg)\\s+(bypass|reload)\\s*", Pattern.CASE_INSENSITIVE);

    private final Plugin plugin;
    private final Component message;

    public LockdownListener(final Plugin plugin) {
        this.plugin = plugin;
        this.message = Component.text("This world is locked, because uWorldGuard could not start.", NamedTextColor.RED);
    }

    /**
     * Registers every handler, each on its own, so one that cannot be registered leaves the others.
     */
    public void register() {
        for (final Supplier<Class<? extends Event>> type : REFUSED) {
            register(type, this::refuse);
        }
        register(() -> PlayerInteractEvent.class, event -> onInteract((PlayerInteractEvent) event));
        register(() -> EntityExplodeEvent.class, event -> ((EntityExplodeEvent) event).blockList().clear());
        register(() -> BlockExplodeEvent.class, event -> ((BlockExplodeEvent) event).blockList().clear());
        register(() -> ItemTransportingEntityValidateTargetEvent.class,
            event -> ((ItemTransportingEntityValidateTargetEvent) event).setAllowed(false));
        register(() -> PlayerJoinEvent.class, event -> Bypass.armOnJoin(((PlayerJoinEvent) event).getPlayer()));
        register(() -> PlayerJoinEvent.class, event -> LoginMounts.joined(plugin, ((PlayerJoinEvent) event).getPlayer()));
        register(() -> PlayerClientLoadedWorldEvent.class,
            event -> LoginMounts.clientLoaded(((PlayerClientLoadedWorldEvent) event).getPlayer()));
        register(() -> PlayerJoinEvent.class, event -> tellStaff(((PlayerJoinEvent) event).getPlayer()));
        register(() -> PlayerQuitEvent.class, event -> Bypass.clear(((PlayerQuitEvent) event).getPlayer().getUniqueId()));
        register(() -> PlayerCommandPreprocessEvent.class, EventPriority.HIGHEST,
            event -> onCommand((PlayerCommandPreprocessEvent) event));
    }

    private interface Handler {
        void handle(Event event);
    }

    private void register(final Supplier<Class<? extends Event>> type, final Handler handler) {
        register(type, EventPriority.LOW, handler);
    }

    private void register(final Supplier<Class<? extends Event>> type, final EventPriority priority, final Handler handler) {
        try {
            final Class<? extends Event> event = type.get();
            plugin.getServer().getPluginManager().registerEvent(event, this, priority, (_, fired) -> {
                if (event.isInstance(fired)) {
                    handler.handle(fired);
                }
            }, plugin, true);
        } catch (final RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.SEVERE, "One kind of event could not be locked and is unprotected.", e);
        }
    }

    /**
     * Answers {@code /uwg bypass} and {@code /uwg reload} itself, since the start may have failed before
     * the commands were there. Comes after the plugins that keep a player who has not logged in from
     * running commands.
     */
    private void onCommand(final PlayerCommandPreprocessEvent event) {
        final Matcher command = OWN_COMMAND.matcher(event.getMessage());
        if (!command.matches()) {
            return;
        }
        final Player player = event.getPlayer();
        if (command.group(1).equalsIgnoreCase("bypass")) {
            event.setCancelled(true);
            if (!may(player, Bypass.NODE)) {
                player.sendMessage(Component.text("You are not allowed to use bypass.", NamedTextColor.RED));
            } else if (Bypass.toggle(player)) {
                player.sendMessage(Component.text("Bypass on, you can work in the locked worlds. It turns itself off when"
                    + " you log out.", NamedTextColor.GREEN));
            } else {
                player.sendMessage(Component.text("Bypass off, the locked worlds are locked for you too.", NamedTextColor.GRAY));
            }
        } else if (may(player, MAY_RELOAD)) {
            event.setCancelled(true);
            tellStaff(player);
        }
    }

    private void tellStaff(final Player player) {
        if (may(player, MAY_RELOAD)) {
            player.sendMessage(Component.text("uWorldGuard could not start, so every world is locked until the server is"
                + " restarted. The console says why." + (may(player, Bypass.NODE) ? " With /uwg bypass you can work until"
                + " then." : ""), NamedTextColor.RED));
        }
    }

    /**
     * A permission plugin that is not ready yet, or has failed as well, allows nothing.
     */
    private static boolean may(final Player player, final String node) {
        try {
            return player.hasPermission(node);
        } catch (final RuntimeException | LinkageError _) {
            return false;
        }
    }

    private void refuse(final Event event) {
        final Player player = behind(event);
        if (isHarmless(event, player) || player != null && Bypass.has(player)) {
            return;
        }
        if (event instanceof final VehicleEnterEvent mount && player != null && LoginMounts.letDownLater(player, mount.getVehicle())) {
            return;
        }
        ((Cancellable) event).setCancelled(true);
        tell(player);
    }

    /**
     * Tells a player that the world is locked. Safe from any thread. Other plugins act through players
     * nobody is connected as, WorldEdit's item brush for one, and sending those anything throws.
     */
    public void tell(final @Nullable Player player) {
        if (player != null && player.isOnline()) {
            player.sendActionBar(message);
        }
    }

    /**
     * Fighting monsters, hurting only oneself, mounting by mobs, clicking a player, reeling in a fish, a
     * falling block landing, fire burning out and lit ore going dark.
     */
    private static boolean isHarmless(final Event event, final @Nullable Player player) {
        return switch (event) {
            case EntityDamageByEntityEvent hit -> isFairGame(hit.getEntity(), player);
            case EntityCombustByEntityEvent fire -> isFairGame(fire.getEntity(), player);
            case EntityPushedByEntityAttackEvent push -> push.getEntity() instanceof Enemy;
            case PlayerInteractEntityEvent click -> click.getRightClicked() instanceof Player;
            case PlayerFishEvent fish -> fish.getState() != PlayerFishEvent.State.CAUGHT_ENTITY;
            case VehicleEnterEvent mount -> !(mount.getEntered() instanceof Player);
            case EntityChangeBlockEvent change -> change.getEntity() instanceof FallingBlock && !change.getTo().isAir();
            case EntityInteractEvent step -> player == null && !isTrampled(step.getBlock().getType());
            case BlockFadeEvent fade -> switch (fade.getBlock().getType()) {
                case FIRE, SOUL_FIRE, REDSTONE_ORE, DEEPSLATE_REDSTONE_ORE -> true;
                default -> false;
            };
            default -> false;
        };
    }

    private static boolean isFairGame(final Entity victim, final @Nullable Player attacker) {
        return victim instanceof Enemy || victim.equals(attacker);
    }

    private static boolean isTrampled(final Material type) {
        return type == Material.FARMLAND || type == Material.TURTLE_EGG || type == Material.SNIFFER_EGG;
    }

    private static @Nullable Player behind(final Event event) {
        return switch (event) {
            case PlayerEvent e -> e.getPlayer();
            case BlockBreakEvent e -> e.getPlayer();
            case BlockPlaceEvent e -> e.getPlayer();
            case SignChangeEvent e -> e.getPlayer();
            case BlockIgniteEvent e -> e.getPlayer();
            case BlockFertilizeEvent e -> e.getPlayer();
            case StructureGrowEvent e -> e.getPlayer();
            case HangingPlaceEvent e -> e.getPlayer();
            case EntityPlaceEvent e -> e.getPlayer();
            case PlayerLeashEntityEvent e -> e.getPlayer();
            case SheepDyeWoolEvent e -> e.getPlayer();
            case HangingBreakByEntityEvent e -> playerBehind(e.getRemover());
            case VehicleDamageEvent e -> playerBehind(e.getAttacker());
            case VehicleDestroyEvent e -> playerBehind(e.getAttacker());
            case VehicleEnterEvent e -> playerBehind(e.getEntered());
            case TNTPrimeEvent e -> playerBehind(e.getPrimingEntity());
            case EntityDamageByEntityEvent e -> playerBehind(e.getDamager());
            case EntityCombustByEntityEvent e -> playerBehind(e.getCombuster());
            case EntityPushedByEntityAttackEvent e -> playerBehind(e.getPushedBy());
            case EntityChangeBlockEvent e -> playerBehind(e.getEntity());
            case EntityInteractEvent e -> playerBehind(e.getEntity());
            case EntityBlockFormEvent e -> playerBehind(e.getEntity());
            case PotionSplashEvent e -> playerBehind(e.getEntity());
            default -> null;
        };
    }

    private static @Nullable Player playerBehind(final @Nullable Entity entity) {
        return entity == null ? null : Attackers.riderOrOf(entity);
    }

    /**
     * Refuses every use of a block, and of the held item on it unless that is food, a pearl or a firework.
     */
    private void onInteract(final PlayerInteractEvent event) {
        final Player player = event.getPlayer();
        final Block block = event.getClickedBlock();
        if (block == null || event.getAction() == Action.LEFT_CLICK_BLOCK && block.getType() != Material.DRAGON_EGG
            || Bypass.has(player)) {
            return;
        }
        if (event.getAction() == Action.PHYSICAL) {
            if (block.getType() != Material.BIG_DRIPLEAF) {
                event.setCancelled(true);
            }
            return;
        }
        event.setUseInteractedBlock(Event.Result.DENY);
        final Material item = event.getMaterial();
        if (!item.isEdible() && item != Material.ENDER_PEARL && item != Material.FIREWORK_ROCKET) {
            event.setUseItemInHand(Event.Result.DENY);
        }
        tell(player);
    }
}

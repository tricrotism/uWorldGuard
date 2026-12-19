package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.config.EventGate;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.StateFlag;
import com.tricrotism.uworldguard.region.ApplicableRegionSet;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.text.MessageService;
import io.papermc.paper.event.player.PlayerFlowerPotManipulateEvent;
import io.papermc.paper.event.player.PlayerInsertLecternBookEvent;
import io.papermc.paper.event.player.PlayerNameEntityEvent;
import io.papermc.paper.event.player.PlayerOpenSignEvent;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockShearEntityEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.entity.SheepDyeWoolEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;

import java.lang.reflect.Method;

/**
 * Grief vectors that reach a block or entity without going through block-break, block-place or the
 * plain interact flag: shearing, leashing, naming, flower pots, lecterns, signs, entity buckets,
 * armour stands, mannequins, item frames, age locks and sulfur cubes.
 *
 * <p>Every handler here follows one shape — resolve the flag at the target, allow bypass, cancel and
 * explain — so each is a couple of lines over {@link #deny}.
 */
@NullMarked
public final class InteractionListener implements Listener {

    private final RegionQuery query;
    private final MessageService messages;

    public InteractionListener(final RegionQuery query, final MessageService messages) {
        this.query = query;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShearEntity(final PlayerShearEntityEvent event) {
        if (!EventGate.disabled(event)) {
            deny(event, event.getPlayer(), event.getEntity(), Flags.SHEAR);
        }
    }

    /**
     * A dispenser shearing a sheep. No player is involved, so this only consults the flag.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDispenserShear(final BlockShearEntityEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        final Entity entity = event.getEntity();
        if (query.usesFlag(entity.getWorld(), Flags.SHEAR) && !query.testState(entity, Flags.SHEAR)) {
            event.setCancelled(true);
        }
    }

    /**
     * Leashing. Gated by name because {@code PlayerLeashEntityEvent} extends {@code Event} directly
     * rather than {@code PlayerEvent}, so the usual gate cannot work out which world it happened in.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLeash(final PlayerLeashEntityEvent event) {
        final Player player = event.getPlayer();
        if (EventGate.disabled(player.getWorld(), "PlayerLeashEntityEvent")) {
            return;
        }
        deny(event, player, event.getEntity(), Flags.LEASH);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onUnleash(final PlayerUnleashEntityEvent event) {
        if (!EventGate.disabled(event)) {
            deny(event, event.getPlayer(), event.getEntity(), Flags.LEASH);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onNameEntity(final PlayerNameEntityEvent event) {
        if (!EventGate.disabled(event)) {
            deny(event, event.getPlayer(), event.getEntity(), Flags.NAME_ENTITY);
        }
    }

    /**
     * Bucketing a fish, axolotl or tadpole — a way to carry a region's mobs out in your inventory
     * that neither damage-animals nor chest-access touches.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEntity(final PlayerBucketEntityEvent event) {
        if (!EventGate.disabled(event)) {
            deny(event, event.getPlayer(), event.getEntity(), Flags.BUCKET_ENTITY);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onArmorStand(final PlayerArmorStandManipulateEvent event) {
        if (!EventGate.disabled(event)) {
            deny(event, event.getPlayer(), event.getRightClicked(), Flags.ARMOR_STAND_MANIPULATE);
        }
    }

    /**
     * Mannequins (26.x) hold equipment like an armour stand but are a separate entity type, so the
     * armour-stand event never fires for them.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMannequin(final PlayerInteractEntityEvent event) {
        if (EventGate.disabled(event) || !(event.getRightClicked() instanceof Mannequin mannequin)) {
            return;
        }
        deny(event, event.getPlayer(), mannequin, Flags.MANNEQUIN_MANIPULATE);
    }

    /**
     * Putting an item into a frame and turning one that already holds an item. Taking the item back
     * out is a punch, which {@code entity-item-frame-destroy} already covers, so without this the
     * frame was protected against being emptied but not against being filled or spun.
     *
     * <p>This refuses both hands, because the client tries the off hand once the main hand comes
     * back unused. Only the main-hand attempt prints a reason, so one click does not say it twice.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemFrame(final PlayerInteractEntityEvent event) {
        if (EventGate.disabled(event) || !(event.getRightClicked() instanceof ItemFrame frame)) {
            return;
        }
        final Player player = event.getPlayer();
        final ApplicableRegionSet set = query.getApplicableRegions(frame);
        if (set.testBuild(player.getUniqueId(), Flags.ITEM_FRAME_ROTATION) || Bypass.has(player)) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() == EquipmentSlot.HAND) {
            messages.sendRegionDeny(player, Flags.ITEM_FRAME_ROTATION, set);
        }
    }

    /**
     * Storage carried by an entity: chest and hopper minecarts, chest boats, and a donkey or llama
     * wearing a chest. None of them is a block, so {@code chest-access} never reached them — a region
     * that protects every container in it left anything parked inside open to whoever found it.
     *
     * <p>Deliberately narrow. Villagers and plain horses are inventory holders too and have their own
     * flags ({@code villager-trade}, {@code ride}); gating every inventory-holding entity here would
     * make {@code chest-access} decide who may mount a horse.
     *
     * <p>Both hands are judged, since a modified client can send the off-hand interaction on its own
     * to open the storage. Only the main-hand attempt prints a reason.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityContainer(final PlayerInteractEntityEvent event) {
        final Entity target = event.getRightClicked();
        if (!(target instanceof StorageMinecart || target instanceof HopperMinecart
            || target instanceof ChestBoat
            || target instanceof ChestedHorse horse && horse.isCarryingChest()
            || target instanceof AbstractHorse mount && mount.isTamed() && event.getPlayer().isSneaking())) {
            return;
        }
        if (EventGate.disabled(event)) {
            return;
        }
        final Player player = event.getPlayer();
        final ApplicableRegionSet set = query.getApplicableRegions(target);
        if (set.testBuild(player.getUniqueId(), Flags.CHEST_ACCESS) || Bypass.has(player)) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() == EquipmentSlot.HAND) {
            messages.sendRegionDeny(player, Flags.CHEST_ACCESS, set);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDyeSheep(final SheepDyeWoolEvent event) {
        final Player player = event.getPlayer();
        if (player != null && !EventGate.disabled(event)) {
            deny(event, player, event.getEntity(), Flags.INTERACT);
        }
    }

    /**
     * Registers the interact checks for events newer than the API this builds against: a golden
     * dandelion locking or unlocking a baby animal's age (26.1) and swapping the item a sulfur cube
     * holds (26.2). Each is judged like dyeing a sheep. Servers without an event skip it.
     *
     * @param plugin the plugin that owns the registrations
     */
    public void registerNewerInteractions(final Plugin plugin) {
        registerInteract(plugin, "io.papermc.paper.event.player.PlayerToggleEntityAgeLockEvent");
        registerInteract(plugin, "io.papermc.paper.event.entity.SulfurCubeSwallowItemEvent");
    }

    /**
     * Registers an {@code interact} check for a cancellable event read by reflection through its
     * {@code getPlayer} and {@code getEntity} methods. An event with no player is left alone.
     *
     * @param plugin    the plugin that owns the registration
     * @param className the event's fully qualified name
     * @return whether the event was found and registered
     */
    boolean registerInteract(final Plugin plugin, final String className) {
        final Class<? extends Event> type;
        final Method player;
        final Method entity;
        try {
            type = Class.forName(className).asSubclass(Event.class);
            player = type.getMethod("getPlayer");
            entity = type.getMethod("getEntity");
        } catch (final ReflectiveOperationException | ClassCastException e) {
            return false;
        }
        if (!Cancellable.class.isAssignableFrom(type)) {
            return false;
        }
        try {
            plugin.getServer().getPluginManager().registerEvent(type, this, EventPriority.HIGH, (listener, event) -> {
                if (!type.isInstance(event) || EventGate.disabled(event)) {
                    return;
                }
                if (EntityListener.invoke(player, event) instanceof Player actor
                    && EntityListener.invoke(entity, event) instanceof Entity target) {
                    deny((Cancellable) event, actor, target, Flags.INTERACT);
                }
            }, plugin, true);
            return true;
        } catch (final IllegalPluginAccessException e) {
            plugin.getLogger().warning(type.getSimpleName() + " is unprotected: it has no handler list here ("
                + e.getMessage() + ")");
            return false;
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFlowerPot(final PlayerFlowerPotManipulateEvent event) {
        if (!EventGate.disabled(event)) {
            denyAt(event, event.getPlayer(), event.getFlowerpot(), Flags.FLOWER_POT);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLecternInsert(final PlayerInsertLecternBookEvent event) {
        if (!EventGate.disabled(event)) {
            denyAt(event, event.getPlayer(), event.getBlock(), Flags.LECTERN);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLecternTake(final PlayerTakeLecternBookEvent event) {
        if (!EventGate.disabled(event)) {
            denyAt(event, event.getPlayer(), event.getLectern().getBlock(), Flags.LECTERN);
        }
    }

    /**
     * Signs are editable after placement since 1.20, so protecting the place and break of a sign no
     * longer protects what it says.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignChange(final SignChangeEvent event) {
        if (!EventGate.disabled(event)) {
            denyAt(event, event.getPlayer(), event.getBlock(), Flags.SIGN_EDIT);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignOpen(final PlayerOpenSignEvent event) {
        if (!EventGate.disabled(event)) {
            denyAt(event, event.getPlayer(), event.getSign().getBlock(), Flags.SIGN_EDIT);
        }
    }

    private void deny(
        final Cancellable event, final Player player, final Entity target, final StateFlag flag
    ) {
        final ApplicableRegionSet set = query.getApplicableRegions(target);
        if (set.testBuild(player.getUniqueId(), flag) || Bypass.has(player)) {
            return;
        }
        event.setCancelled(true);
        messages.sendRegionDeny(player, flag, set);
    }

    private void denyAt(
        final Cancellable event, final Player player, final Block target, final StateFlag flag
    ) {
        final ApplicableRegionSet set = query.getApplicableRegions(target);
        if (set.testBuild(player.getUniqueId(), flag) || Bypass.has(player)
            || set.flagSetContains(Flags.ALLOW_INTERACT, target.getType(), player.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        messages.sendRegionDeny(player, flag, set);
    }
}

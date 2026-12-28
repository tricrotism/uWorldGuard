package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.config.EventGate;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.text.MessageService;
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * The part of a locked world's protection that no region flag covers. A locked world's regions deny
 * every harmful flag, which the other listeners enforce as they would for any region. Left over is what
 * a region only stops at its border, such as a zombie or a sheep changing a block, and what no flag
 * names, such as water flowing out of a waterlogged block.
 *
 * <p>Registered only while a world is locked (see {@link RegionContainerImpl#listenWhileLocked}), so a
 * server whose regions are loaded never runs any of this.
 */
@NullMarked
public final class LockedWorldListener implements Listener {

    private final RegionContainerImpl container;
    private final MessageService messages;

    public LockedWorldListener(final RegionContainerImpl container, final MessageService messages) {
        this.container = container;
        this.messages = messages;
    }

    /**
     * A block that is already falling may land, as refusing it would destroy the block.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onEntityChangeBlock(final EntityChangeBlockEvent event) {
        final Entity entity = event.getEntity();
        if (entity instanceof FallingBlock && !event.getTo().isAir() || EventGate.disabled(event)) {
            return;
        }
        refuse(event, event.getBlock().getWorld(), Attackers.riderOrOf(entity));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFlow(final BlockFromToEvent event) {
        if (!EventGate.disabled(event)) {
            refuse(event, event.getBlock().getWorld(), null);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onIgnite(final BlockIgniteEvent event) {
        if (!EventGate.disabled(event)) {
            refuse(event, event.getBlock().getWorld(), event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSpread(final BlockSpreadEvent event) {
        if (!EventGate.disabled(event)) {
            refuse(event, event.getBlock().getWorld(), null);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onForm(final BlockFormEvent event) {
        if (!EventGate.disabled(event)) {
            refuse(event, event.getBlock().getWorld(),
                event instanceof EntityBlockFormEvent form ? Attackers.riderOrOf(form.getEntity()) : null);
        }
    }

    /**
     * Fire may burn out and lit ore go dark, neither of which harms anything.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFade(final BlockFadeEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        switch (event.getBlock().getType()) {
            case FIRE, SOUL_FIRE, REDSTONE_ORE, DEEPSLATE_REDSTONE_ORE -> {
            }
            default -> refuse(event, event.getBlock().getWorld(), null);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFertilize(final BlockFertilizeEvent event) {
        if (!EventGate.disabled(event)) {
            refuse(event, event.getBlock().getWorld(), event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onGolemTarget(final ItemTransportingEntityValidateTargetEvent event) {
        if (!EventGate.disabled(event) && isLocked(event.getEntity().getWorld())) {
            event.setAllowed(false);
        }
    }

    /**
     * Pvp is refused through its flag too, but silently, and a combat plugin may override that refusal.
     * Neither fits a world whose regions are missing. Either side standing in one is enough.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPvp(final EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player defender) || EventGate.disabled(event)) {
            return;
        }
        final Player attacker = Attackers.of(event.getDamager());
        if (attacker == null || attacker.equals(defender)) {
            return;
        }
        refuse(event, defender.getWorld(), attacker);
        if (!event.isCancelled()) {
            refuse(event, attacker.getWorld(), attacker);
        }
    }

    private void refuse(final Cancellable event, final World world, final @Nullable Player player) {
        if (!isLocked(world) || player != null && Bypass.has(player)) {
            return;
        }
        event.setCancelled(true);
        if (player != null) {
            messages.send(player, MessageService.WORLD_LOCKED);
        }
    }

    private boolean isLocked(final World world) {
        return container.get(world).isLocked();
    }
}

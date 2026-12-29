package com.tricrotism.uworldguard.listeners;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.event.Cancellable;
import com.sk89q.worldedit.event.extent.EditSessionEvent;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.extent.AbstractDelegateExtent;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.util.eventbus.Subscribe;
import com.sk89q.worldedit.world.biome.BiomeType;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Enforces the worldedit flag: WorldEdit operations by a non-bypassing player are blocked block-by-
 * block inside any region where worldedit=DENY. Biome changes and pasted entities are checked the
 * same way, so {@code //setbiome} and {@code //paste -e} cannot reach in either. Only constructed when WorldEdit is installed (see
 * {@code UWorldGuard}), so its classes never load otherwise.
 *
 * <p>The wrap is installed once per edit session at the change stage, and only when a region in the
 * edited world uses the flag and the actor is a non-bypassing player. A world without the flag, or an
 * admin with bypass, pays nothing: the flag defaults to allow, so skipping the wrap there answers
 * exactly what every block would have. The world's manager is resolved once per session rather than
 * once per block, which on a million-block {@code //set} is a million map lookups saved.
 *
 * <p>In a locked world the whole edit is refused instead, which also reaches FastAsyncWorldEdit.
 */
@NullMarked
public final class WorldEditFlagGuard {

    private final RegionContainerImpl container;
    private final Consumer<Player> tellLocked;

    /**
     * @param tellLocked tells a player that an edit was refused because its world is locked. Called on
     *                   whichever thread the edit runs
     */
    public WorldEditFlagGuard(final RegionContainerImpl container, final Consumer<Player> tellLocked) {
        this.container = container;
        this.tellLocked = tellLocked;
    }

    public void register() {
        WorldEdit.getInstance().getEventBus().register(this);
    }

    /**
     * Leaves WorldEdit's event bus. That bus belongs to WorldEdit, not Bukkit, so the
     * {@code HandlerList} sweep Paper runs when a plugin disables does not reach it: without this a
     * reload leaves the old guard subscribed, still enforcing against the container it captured and
     * holding this plugin's classloader alive.
     */
    public void unregister() {
        WorldEdit.getInstance().getEventBus().unregister(this);
    }

    @Subscribe
    public void onEditSession(final EditSessionEvent event) {
        if (event.getStage() != EditSession.Stage.BEFORE_CHANGE && !(event instanceof Cancellable)) {
            return;
        }
        if (event.getWorld() == null || !container.anyRegionUses(Flags.WORLDEDIT)) {
            return;
        }
        final Actor actor = event.getActor();
        if (actor == null || !actor.isPlayer()) {
            return;
        }
        final UUID uuid = actor.getUniqueId();
        final Player player = uuid == null ? null : Bukkit.getPlayer(uuid);
        if (player != null && Bypass.has(player)) {
            return;
        }
        final World world = BukkitAdapter.adapt(event.getWorld());
        final RegionManager manager = container.get(world);
        if (manager.isLocked()) {
            refuse(event, () -> {
                if (player != null) {
                    tellLocked.accept(player);
                }
            });
            return;
        }
        if (event.getStage() != EditSession.Stage.BEFORE_CHANGE || !manager.anyRegionUses(Flags.WORLDEDIT)) {
            return;
        }
        event.setExtent(new AbstractDelegateExtent(event.getExtent()) {
            @Override
            public <B extends BlockStateHolder<B>> boolean setBlock(final BlockVector3 pos, final B block)
                throws WorldEditException {
                if (!allowed(manager, uuid, pos.x(), pos.y(), pos.z())) {
                    return false;
                }
                return super.setBlock(pos, block);
            }

            @Override
            public boolean setBiome(final BlockVector3 pos, final BiomeType biome) {
                if (!allowed(manager, uuid, pos.x(), pos.y(), pos.z())) {
                    return false;
                }
                return super.setBiome(pos, biome);
            }

            @Override
            public @Nullable Entity createEntity(final Location location, final BaseEntity entity) {
                if (!allowed(manager, uuid, location.getBlockX(), location.getBlockY(), location.getBlockZ())) {
                    return null;
                }
                return super.createEntity(location, entity);
            }
        });
    }

    /**
     * Refuses a whole edit. FastAsyncWorldEdit throws away an extent it does not know, so there the event
     * itself is cancelled, at every stage, as each one is asked for on its own. WorldEdit's event cannot be
     * cancelled, and its edits only lose their changes, removing entities included, so that copying and
     * counting still work.
     *
     * @param tell run once, when the edit is refused
     */
    static void refuse(final EditSessionEvent event, final Runnable tell) {
        if (event instanceof final Cancellable whole) {
            whole.setCancelled(true);
            if (event.getStage() == EditSession.Stage.BEFORE_CHANGE) {
                tell.run();
            }
            return;
        }
        event.setExtent(new AbstractDelegateExtent(event.getExtent()) {
            private boolean told;

            private void refused() {
                if (!told) {
                    told = true;
                    tell.run();
                }
            }

            @Override
            public <B extends BlockStateHolder<B>> boolean setBlock(final BlockVector3 pos, final B block) {
                refused();
                return false;
            }

            @Override
            public boolean setBiome(final BlockVector3 pos, final BiomeType biome) {
                refused();
                return false;
            }

            @Override
            public @Nullable Entity createEntity(final Location location, final BaseEntity entity) {
                refused();
                return null;
            }

            @Override
            public List<? extends Entity> getEntities() {
                return readOnly(super.getEntities());
            }

            @Override
            public List<? extends Entity> getEntities(final Region region) {
                return readOnly(super.getEntities(region));
            }

            /**
             * An edit removes the entities it is given one by one, without asking the extent again.
             */
            private List<? extends Entity> readOnly(final List<? extends Entity> entities) {
                return entities.stream().map(entity -> new ReadOnlyEntity(entity, this::refused)).toList();
            }
        });
    }

    private record ReadOnlyEntity(Entity entity, Runnable refused) implements Entity {

        @Override
        public @Nullable BaseEntity getState() {
            return entity.getState();
        }

        @Override
        public boolean remove() {
            refused.run();
            return false;
        }

        @Override
        public Location getLocation() {
            return entity.getLocation();
        }

        @Override
        public boolean setLocation(final Location location) {
            refused.run();
            return false;
        }

        @Override
        public Extent getExtent() {
            return entity.getExtent();
        }

        @Override
        public <T> @Nullable T getFacet(final Class<? extends T> type) {
            return entity.getFacet(type);
        }
    }

    private static boolean allowed(
        final RegionManager manager, final @Nullable UUID uuid, final int x, final int y, final int z
    ) {
        return manager.getApplicableRegions(x, y, z).testState(Flags.WORLDEDIT, uuid);
    }
}

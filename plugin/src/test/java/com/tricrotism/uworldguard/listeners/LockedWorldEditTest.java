package com.tricrotism.uworldguard.listeners;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.event.Cancellable;
import com.sk89q.worldedit.event.extent.EditSessionEvent;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.world.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * An edit in a locked world is refused whole. FastAsyncWorldEdit drops a foreign extent and only obeys a
 * cancelled event, which WorldEdit itself does not have.
 */
class LockedWorldEditTest {

    /**
     * Shaped like the event of FastAsyncWorldEdit.
     */
    private static final class AsyncEditEvent extends EditSessionEvent implements Cancellable {
        private boolean cancelled;

        AsyncEditEvent(final World world, final EditSession.Stage stage) {
            super(world, null, -1, stage);
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(final boolean cancel) {
            cancelled = cancel;
        }
    }

    private final List<String> reached = new ArrayList<>();
    private final List<String> asked = new ArrayList<>();
    private final Entity entity = (Entity) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Entity.class}, (_, method, _) -> {
        asked.add(method.getName());
        return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
    });
    private int told;
    private World world;

    @BeforeEach
    void setUp() {
        world = (World) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{World.class}, (_, method, _) -> {
            if (method.getName().equals("getEntities")) {
                return List.of(entity);
            }
            reached.add(method.getName());
            return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
        });
    }

    @Test
    void everyStageOfAnAsyncEditIsCancelledAndThePlayerIsToldOnce() {
        for (final EditSession.Stage stage : EditSession.Stage.values()) {
            final AsyncEditEvent event = new AsyncEditEvent(world, stage);
            event.setExtent(world);

            WorldEditFlagGuard.refuse(event, () -> told++);

            assertTrue(event.isCancelled(), stage.name());
            assertSame(world, event.getExtent(), "a foreign extent would only be thrown away with a message");
        }
        assertEquals(1, told);
    }

    @Test
    void anOrdinaryEditChangesNothingButCanStillRead() throws Exception {
        final EditSessionEvent event = new EditSessionEvent(world, null, -1, EditSession.Stage.BEFORE_CHANGE);
        event.setExtent(world);
        WorldEditFlagGuard.refuse(event, () -> told++);
        final Extent extent = event.getExtent();

        extent.getBlock(BlockVector3.ZERO);
        assertEquals(List.of("getBlock"), reached);
        assertEquals(0, told, "copying or counting is not refused");

        assertFalse(extent.setBlock(BlockVector3.ZERO, null));
        assertFalse(extent.setBiome(BlockVector3.ZERO, null));
        assertNull(extent.createEntity(null, null));
        assertEquals(List.of("getBlock"), reached, "something reached the world");
        assertEquals(1, told);
    }

    /**
     * {@code /butcher}, {@code /remove} and {@code //cut -e} ask the edit for its entities and remove each one directly.
     */
    @Test
    void entitiesOfAnOrdinaryEditCanBeReadButNotRemovedOrMoved() {
        final EditSessionEvent event = new EditSessionEvent(world, null, -1, EditSession.Stage.BEFORE_CHANGE);
        event.setExtent(world);
        WorldEditFlagGuard.refuse(event, () -> told++);
        final Extent extent = event.getExtent();

        final List<Entity> found = new ArrayList<>(extent.getEntities());
        found.addAll(extent.getEntities(new CuboidRegion(BlockVector3.ZERO, BlockVector3.ZERO)));
        assertEquals(2, found.size());
        for (final Entity entity : found) {
            assertNull(entity.getState());
            assertNull(entity.getLocation());
            assertNull(entity.getFacet(Object.class));
        }
        assertEquals(List.of("getState", "getLocation", "getFacet", "getState", "getLocation", "getFacet"), asked);
        assertEquals(0, told, "copying or counting is not refused");

        for (final Entity entity : found) {
            assertFalse(entity.remove());
            assertFalse(entity.setLocation(null));
        }
        assertEquals(6, asked.size(), "something was done to the entity: " + asked);
        assertEquals(1, told);
    }
}

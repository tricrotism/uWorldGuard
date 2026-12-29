package com.tricrotism.uworldguard.listeners;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.entity.Pig;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PigMock;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * MockBukkit's entity scheduler with repeating tasks that can be cancelled. Its own throw on a cancel, and
 * a test that reaches one is skipped, not failed.
 */
record CancellableScheduler(EntityScheduler mock) implements EntityScheduler {

    static Pig pig(final ServerMock server, final Location spot) {
        final PigMock pig = new PigMock(server, UUID.randomUUID()) {
            @Override
            public EntityScheduler getScheduler() {
                return new CancellableScheduler(super.getScheduler());
            }
        };
        pig.setLocation(spot);
        server.registerEntity(pig);
        return pig;
    }

    private static final class Repeating implements ScheduledTask {
        private final Plugin plugin;
        private boolean cancelled;

        private Repeating(final Plugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public Plugin getOwningPlugin() {
            return plugin;
        }

        @Override
        public boolean isRepeatingTask() {
            return true;
        }

        @Override
        public CancelledState cancel() {
            cancelled = true;
            return CancelledState.CANCELLED_BY_CALLER;
        }

        @Override
        public ExecutionState getExecutionState() {
            return cancelled ? ExecutionState.CANCELLED : ExecutionState.IDLE;
        }
    }

    @Override
    public boolean execute(final Plugin plugin, final Runnable run, final @Nullable Runnable retired, final long delay) {
        return mock.execute(plugin, run, retired, delay);
    }

    @Override
    public @Nullable ScheduledTask run(
        final Plugin plugin, final Consumer<ScheduledTask> task, final @Nullable Runnable retired
    ) {
        return mock.run(plugin, task, retired);
    }

    @Override
    public @Nullable ScheduledTask runDelayed(
        final Plugin plugin, final Consumer<ScheduledTask> task, final @Nullable Runnable retired, final long delay
    ) {
        return mock.runDelayed(plugin, task, retired, delay);
    }

    @Override
    public ScheduledTask runAtFixedRate(
        final Plugin plugin, final Consumer<ScheduledTask> task, final @Nullable Runnable retired,
        final long initialDelay, final long period
    ) {
        final Repeating repeating = new Repeating(plugin);
        mock.runAtFixedRate(plugin, _ -> {
            if (!repeating.cancelled) {
                task.accept(repeating);
            }
        }, retired, initialDelay, period);
        return repeating;
    }
}

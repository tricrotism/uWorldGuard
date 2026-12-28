package com.tricrotism.uworldguard;

import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.scheduler.BukkitSchedulerMock;

import java.lang.reflect.Field;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Makes MockBukkit run async tasks in place, for tests that count tries against the server's clock. On
 * threads of their own they fall behind that clock on a busy machine, and the counts with them.
 */
public final class InlineAsync {

    private InlineAsync() {}

    public static void install(final ServerMock server) {
        try {
            final Field pool = BukkitSchedulerMock.class.getDeclaredField("pool");
            pool.setAccessible(true);
            pool.set(server.getScheduler(), new ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS, new SynchronousQueue<>()) {
                @Override
                public void execute(final Runnable task) {
                    task.run();
                }
            });
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException("MockBukkit's scheduler has changed", e);
        }
    }
}

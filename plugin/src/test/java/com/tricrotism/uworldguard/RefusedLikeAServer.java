package com.tricrotism.uworldguard;

import org.bukkit.plugin.IllegalPluginAccessException;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.scheduler.BukkitSchedulerMock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Lets MockBukkit refuse a task at the stop the way a server does. Applies to every test by itself, see
 * {@code junit-platform.properties}.
 *
 * <p>A task can still run while the server stops, such as the next try of a locked world, and plan
 * another one. A server refuses that with {@link IllegalPluginAccessException}, as the plugin is disabled
 * by then, and the plugin has to cope with it. MockBukkit closes its pool instead, which no server ever
 * does, and the pool's own error then failed whichever test was ending on a busy PC. A plugin that does
 * not cope still fails the test.
 */
public final class RefusedLikeAServer implements InvocationInterceptor {

    @Override
    public void interceptAfterEachMethod(
        final Invocation<Void> invocation, final ReflectiveInvocationContext<Method> method, final ExtensionContext context
    ) throws Throwable {
        if (MockBukkit.isMocked()) {
            install();
        }
        invocation.proceed();
    }

    /**
     * For a test that ends its mock server itself.
     */
    public static void install() {
        try {
            final Field pool = BukkitSchedulerMock.class.getDeclaredField("pool");
            pool.setAccessible(true);
            ((ThreadPoolExecutor) pool.get(MockBukkit.getMock().getScheduler())).setRejectedExecutionHandler((_, _) -> {
                throw new IllegalPluginAccessException("Plugin attempted to register task while disabled");
            });
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException("MockBukkit's scheduler has changed", e);
        }
    }
}

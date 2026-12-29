package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.InlineAsync;
import com.tricrotism.uworldguard.storage.RegionStore;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A locked world is tried again on a clock, and the server can stop at any point of it. From then on it
 * takes no more tasks from the plugin, which is nothing to report.
 */
class RetryAtStopTest {

    private static final class Store implements RegionStore {
        private final AtomicInteger loads = new AtomicInteger();
        private volatile boolean broken = true;
        private volatile Runnable duringALoad = () -> {};

        @Override
        public void load(final String worldName, final RegionManager manager) throws Exception {
            loads.incrementAndGet();
            final boolean fails = broken;
            duringALoad.run();
            if (fails) {
                throw new IOException("damaged");
            }
        }

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    }

    private final Store store = new Store();
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    /**
     * What escaped a task, which the server writes to the console with a stack trace.
     */
    private final List<Throwable> escaped = Collections.synchronizedList(new ArrayList<>());
    private ServerMock server;
    private PluginMock plugin;
    private World world;
    private RegionContainerImpl container;
    private @Nullable CountDownLatch hanging;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        InlineAsync.install(server);
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        plugin.getLogger().addHandler(new Handler() {
            @Override
            public void publish(final LogRecord entry) {
                log.add(entry.getLevel() + " " + entry.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        world = server.addSimpleWorld("world");
        container = new RegionContainerImpl(refusingTasksOnceDisabled(), store);
    }

    @AfterEach
    void tearDown() {
        if (hanging != null) {
            hanging.countDown();
        }
        markEnabled(true);
        MockBukkit.unmock();
    }

    /**
     * The mock server takes tasks from a disabled plugin, which no real one does.
     */
    private Plugin refusingTasksOnceDisabled() {
        final AsyncScheduler tasks = like(AsyncScheduler.class, server.getAsyncScheduler(), (method, arguments) -> {
            if (!method.getName().startsWith("run")) {
                return null;
            }
            if (!plugin.isEnabled()) {
                throw new IllegalPluginAccessException("Plugin attempted to register task while disabled");
            }
            @SuppressWarnings("unchecked") final Consumer<ScheduledTask> task = (Consumer<ScheduledTask>) arguments[1];
            arguments[0] = plugin;
            arguments[1] = (Consumer<ScheduledTask>) scheduled -> {
                try {
                    task.accept(scheduled);
                } catch (final Throwable e) {
                    escaped.add(e);
                }
            };
            return null;
        });
        final Server refusing = like(Server.class, server,
            (method, _) -> method.getName().equals("getAsyncScheduler") ? tasks : null);
        return like(Plugin.class, plugin, (method, _) -> method.getName().equals("getServer") ? refusing : null);
    }

    private interface Instead {
        /**
         * @return the answer, or {@code null} to ask the original
         */
        @Nullable Object answer(Method method, Object[] arguments);
    }

    private static <T> T like(final Class<T> type, final T original, final Instead instead) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (_, method, arguments) -> {
            final Object answer = instead.answer(method, arguments);
            if (answer != null) {
                return answer;
            }
            try {
                return method.invoke(original, arguments);
            } catch (final InvocationTargetException e) {
                throw e.getCause();
            }
        }));
    }

    /**
     * As the server does it: the plugin counts as disabled before its tasks are cancelled.
     */
    private void beginStop() {
        markEnabled(false);
        assertFalse(plugin.isEnabled());
    }

    /**
     * The mock server only cancels the tasks of a plugin that is still enabled, and waits for all others.
     */
    private void markEnabled(final boolean value) {
        try {
            final Field enabled = JavaPlugin.class.getDeclaredField("isEnabled");
            enabled.setAccessible(true);
            enabled.set(plugin, value);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void seconds(final int count) {
        server.getScheduler().performTicks(20L * count);
    }

    @Test
    void aRetryThatFallsIntoTheStopIsDropped() {
        container.loadAll();
        seconds(1);
        log.clear();
        beginStop();
        seconds(15);

        assertEquals(List.of(), escaped);
        assertEquals(List.of(), log);
        assertEquals(1, store.loads.get());
        assertTrue(container.get(world).isLocked());
    }

    @Test
    void aLoadThatFailsDuringTheStopPlansNothingAndGivesNoAdvice() {
        container.loadAll();
        log.clear();
        store.duringALoad = this::beginStop;
        seconds(15);

        assertEquals(2, store.loads.get());
        assertEquals(List.of(), escaped);
        assertEquals(List.of(), log);
        assertTrue(container.get(world).isLocked());
    }

    @Test
    void aLoadThatStillHangsAtTheStopIsNotWatchedAnyLonger() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch started = new CountDownLatch(1);
        hanging = release;
        store.duringALoad = () -> {
            started.countDown();
            try {
                release.await();
            } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
        final Thread load = Thread.ofPlatform().daemon().start(container::loadAll);
        started.await();
        seconds(1);
        beginStop();
        seconds(15);

        assertEquals(List.of(), escaped);
        assertTrue(container.get(world).isLocked());
        release.countDown();
        load.join(10_000);
        assertFalse(load.isAlive());
    }

    @Test
    void aRunningServerKeepsTryingUntilTheWorldLoads() {
        container.loadAll();
        seconds(15);
        assertEquals(2, store.loads.get());
        assertTrue(container.get(world).isLocked());

        store.broken = false;
        seconds(40);
        assertEquals(3, store.loads.get());
        assertFalse(container.get(world).isLocked());
        assertEquals(List.of(), escaped);
    }

    @Test
    void aReloadDuringARetryTriesOnceMoreAndUnlocks() {
        container.loadAll();
        final List<String> answers = new ArrayList<>();
        store.duringALoad = () -> {
            store.duringALoad = () -> {};
            store.broken = false;
            assertEquals(List.of("world"), container.retryLocked((name, reason) -> answers.add(name + " " + reason)));
            assertEquals(List.of(), answers, "the retry that has read the damaged file is still running");
        };
        seconds(15);

        assertEquals(List.of("world null"), answers);
        assertEquals(3, store.loads.get());
        assertFalse(container.get(world).isLocked());
        assertEquals(List.of(), escaped);
    }

    /**
     * A plugin that is enabled is refused a task only when something is wrong, which has to stay visible.
     */
    @Test
    void anyOtherRefusalIsStillReported() {
        container.loadAll();
        log.clear();
        store.duringALoad = () -> {
            throw new IllegalPluginAccessException("something else");
        };
        seconds(15);

        assertEquals(1, log.size(), log.toString());
        assertTrue(log.getFirst().contains("still LOCKED") && log.getFirst().contains("something else"), log.getFirst());
        assertEquals(List.of(), escaped);
    }
}

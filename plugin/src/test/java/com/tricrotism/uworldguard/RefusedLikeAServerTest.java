package com.tricrotism.uworldguard;

import org.bukkit.plugin.IllegalPluginAccessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.exception.AsyncTaskException;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.scheduler.BukkitSchedulerMock;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The stop falls between a task that runs and the one it plans, which only happens by chance otherwise.
 * {@code RetryAtStopTest} has what a locked world does then.
 */
class RefusedLikeAServerTest {

    private final CountDownLatch running = new CountDownLatch(1);
    private final CountDownLatch closed = new CountDownLatch(1);
    private ServerMock server;
    private PluginMock plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        RefusedLikeAServer.install();
    }

    @AfterEach
    void tearDown() {
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    private void stopWhileThisRuns(final Runnable task) throws Exception {
        plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> {
            running.countDown();
            try {
                closed.await();
            } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
            }
            task.run();
        });
        assertTrue(running.await(10, TimeUnit.SECONDS));
        final Field pool = BukkitSchedulerMock.class.getDeclaredField("pool");
        pool.setAccessible(true);
        ((ExecutorService) pool.get(server.getScheduler())).shutdown();
        closed.countDown();
    }

    private void planAnother() {
        plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> {});
    }

    @Test
    void aTaskPlannedDuringTheStopIsRefusedAsOnAServer() throws Exception {
        final AtomicReference<Throwable> refusal = new AtomicReference<>();
        stopWhileThisRuns(() -> refusal.set(assertThrows(IllegalPluginAccessException.class, this::planAnother)));

        assertDoesNotThrow(MockBukkit::unmock);
        assertNotNull(refusal.get());
    }

    @Test
    void aTaskThatDoesNotCopeWithItStillFailsTheTest() throws Exception {
        stopWhileThisRuns(this::planAnother);
        assertThrows(AsyncTaskException.class, MockBukkit::unmock);
    }

    @Test
    void whateverElseATaskThrowsStillFailsTheTest() throws Exception {
        stopWhileThisRuns(() -> {
            throw new IllegalStateException("a real mistake");
        });
        assertThrows(AsyncTaskException.class, MockBukkit::unmock);
    }
}

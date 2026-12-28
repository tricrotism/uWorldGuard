package com.tricrotism.uworldguard.blacklist;

import com.tricrotism.uworldguard.blacklist.Blacklist.Rule;
import com.tricrotism.uworldguard.text.MessageService;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The three second repeat window: who counts as repeating, and what forgetting old causes costs.
 */
class BlacklistRepeatTest {

    private static final long START = 1_700_000_000_000L;
    private static final long WINDOW = 3000L;

    /**
     * Counts walks over the whole map, which the service only does to forget expired causes.
     */
    private static final class CountingMap extends ConcurrentHashMap<Object, Long> {
        private final AtomicInteger walks = new AtomicInteger();

        @Override
        public Collection<Long> values() {
            walks.incrementAndGet();
            return super.values();
        }
    }

    private PluginMock plugin;
    private BlacklistService service;
    private CountingMap causes;

    @BeforeEach
    void setUp() throws Exception {
        MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        service = new BlacklistService(plugin, new MessageService(plugin));
        causes = new CountingMap();
        final Field field = BlacklistService.class.getDeclaredField("lastReported");
        field.setAccessible(true);
        field.set(service, causes);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private boolean repeating(final Object cause, final long now) {
        return service.repeating(cause, Rule.DISPENSE, now);
    }

    private void reload() {
        service.load(new YamlConfiguration(), plugin.getLogger());
    }

    @Test
    void aFarmOfNewCausesDoesNotWalkTheMapForEveryReport() {
        for (int i = 0; i < 5000; i++) {
            assertFalse(repeating(i, START + i / 100));
        }

        assertTrue(causes.walks.get() <= 1, causes.walks + " walks for 5000 reports in 50 ms");
        assertEquals(5000, causes.size());
    }

    @Test
    void theWindowEndsAtExactlyThreeSecondsWhetherOrNotTheCauseWasSwept() {
        for (int i = 0; i < 2000; i++) {
            repeating(i, START);
        }

        assertTrue(repeating(7, START + WINDOW - 1));
        assertFalse(repeating(7, START + WINDOW));
        assertFalse(repeating(8, START + WINDOW), "expired, and kept or swept makes no difference");
        assertTrue(repeating(8, START + WINDOW + 1));
    }

    @Test
    void theSameCauseUnderAnotherRuleIsNotARepeat() {
        assertFalse(service.repeating("a", Rule.DISPENSE, START));
        assertFalse(service.repeating("a", Rule.PLACE, START));
        assertTrue(service.repeating("a", Rule.PLACE, START));
    }

    @Test
    void causesThatNeverRepeatAreForgottenWithinASecondOfExpiring() {
        int largest = 0;
        for (int i = 0; i < 60_000; i++) {
            repeating(i, START + i);
            largest = Math.max(largest, causes.size());
        }

        assertTrue(largest <= 4001, "one new cause a millisecond held " + largest);
        assertTrue(causes.walks.get() <= 60, causes.walks + " walks in a minute");
    }

    @Test
    void sweepingGoesOnAfterTheClockStepsBack() {
        for (int i = 0; i < 2000; i++) {
            repeating(i, START);
        }
        final long back = START - 3_600_000L;

        int largest = 0;
        for (int i = 0; i < 20_000; i++) {
            repeating("late " + i, back + i);
            largest = Math.max(largest, causes.size());
        }

        assertTrue(largest <= 2000 + 4001, "held " + largest);
        assertTrue(repeating(5, back + 20_000), "a report from the future still counts as recent");
    }

    /**
     * Compares with the map swept on every report, over random farms, quiet gaps, forward clock jumps
     * and reloads.
     */
    @Test
    void answersMatchAMapSweptOnEveryReport() {
        int repeats = 0;
        for (int seed = 0; seed < 40; seed++) {
            final Random random = new Random(seed);
            final Map<Object, Long> expected = new HashMap<>();
            final int farm = 1 + random.nextInt(6000);
            long now = START + seed * 1_000_000L;
            reload();
            for (int i = 0; i < 20_000; i++) {
                if (random.nextInt(4) == 0) {
                    now += random.nextInt(4);
                }
                if (random.nextInt(2000) == 0) {
                    now += random.nextInt(10_000);
                }
                if (random.nextInt(5000) == 0) {
                    reload();
                    expected.clear();
                }
                final Object cause = random.nextInt(farm);
                final boolean answer = sweptEveryReport(expected, cause, now);
                assertEquals(answer, repeating(cause, now), "seed " + seed + " report " + i);
                repeats += answer ? 1 : 0;
            }
        }
        assertTrue(repeats > 100_000 && repeats < 700_000, "both answers are common: " + repeats);
    }

    private static boolean sweptEveryReport(final Map<Object, Long> map, final Object cause, final long now) {
        final Long last = map.get(cause);
        if (last != null && now - last < WINDOW) {
            return true;
        }
        if (map.size() >= 1024) {
            map.values().removeIf(time -> now - time >= WINDOW);
        }
        map.put(cause, now);
        return false;
    }

    @Test
    void threadsReportingTheSameCausesLoseNoReportAndRepeatOnceRecorded() throws Exception {
        final int threads = 4;
        final CyclicBarrier barrier = new CyclicBarrier(threads);
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 20; round++) {
                final long now = START + round * WINDOW;
                final AtomicInteger[] reports = new AtomicInteger[3000];
                for (int i = 0; i < reports.length; i++) {
                    reports[i] = new AtomicInteger();
                }
                final List<Future<?>> running = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    running.add(pool.submit(() -> {
                        barrier.await();
                        for (int i = 0; i < reports.length; i++) {
                            if (!repeating(i, now)) {
                                reports[i].incrementAndGet();
                            }
                        }
                        return null;
                    }));
                }
                for (final Future<?> future : running) {
                    future.get();
                }
                for (int i = 0; i < reports.length; i++) {
                    final int count = reports[i].get();
                    assertTrue(count >= 1 && count <= threads, "cause " + i + " reported " + count + " times");
                    assertTrue(repeating(i, now), "a fresh report must survive another thread's sweep");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}

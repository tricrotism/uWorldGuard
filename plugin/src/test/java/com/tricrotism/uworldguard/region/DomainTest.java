package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.domain.DefaultDomain;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A domain's sorted player array answers as a set would, through adds and removes in any order,
 * including UUIDs whose halves are negative.
 */
class DomainTest {

    @Test
    void playersAnswerAsASetWouldThroughEdits() {
        final DefaultDomain domain = new DefaultDomain();
        final Set<UUID> expected = new HashSet<>();
        final Random random = new Random(9);
        final UUID[] pool = new UUID[64];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = new UUID(random.nextLong(), random.nextLong());
        }
        for (int step = 0; step < 5000; step++) {
            final UUID uuid = pool[random.nextInt(pool.length)];
            if (random.nextBoolean()) {
                domain.addPlayer(uuid);
                expected.add(uuid);
            } else {
                domain.removePlayer(uuid);
                expected.remove(uuid);
            }
            for (final UUID probe : pool) {
                assertEquals(expected.contains(probe), domain.containsPlayer(probe));
            }
        }
        assertEquals(expected, domain.getPlayers());
        assertEquals(expected.size(), domain.size());
    }

    @Test
    void addingPlayersTogetherAnswersAsAddingThemOneByOne() {
        final Random random = new Random(4);
        final UUID[] pool = new UUID[96];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = new UUID(random.nextLong(-2, 2), random.nextLong());
        }
        for (int round = 0; round < 20_000; round++) {
            final DefaultDomain together = new DefaultDomain();
            final DefaultDomain oneByOne = new DefaultDomain();
            for (int i = random.nextInt(40); i > 0; i--) {
                final UUID uuid = pool[random.nextInt(pool.length)];
                together.addPlayer(uuid);
                oneByOne.addPlayer(uuid);
            }
            final Set<UUID> before = together.getPlayers();
            final List<UUID> beforeInOrder = List.copyOf(before);
            final List<UUID> added = new ArrayList<>();
            for (int i = random.nextInt(4) == 0 ? 0 : random.nextInt(60); i > 0; i--) {
                added.add(pool[random.nextInt(pool.length)]);
            }
            final DefaultDomain source = new DefaultDomain();
            source.addPlayers(added);
            final List<UUID> sourceInOrder = List.copyOf(source.getPlayers());

            final boolean changed = together.addPlayers(random.nextBoolean() ? added : source.getPlayers());
            added.forEach(oneByOne::addPlayer);

            assertEquals(List.copyOf(oneByOne.getPlayers()), List.copyOf(together.getPlayers()));
            assertEquals(together.size() != beforeInOrder.size(), changed);
            assertEquals(beforeInOrder, List.copyOf(before));

            final UUID removed = pool[random.nextInt(pool.length)];
            together.removePlayer(removed);
            together.addPlayer(pool[random.nextInt(pool.length)]);
            assertEquals(sourceInOrder, List.copyOf(source.getPlayers()), "a shared list never changes");
        }
    }

    @Test
    void aBulkAddIsSeenWholeAndLosesNoSingleEdit() throws InterruptedException {
        final Random random = new Random(6);
        final List<UUID> bulk = new ArrayList<>();
        final List<UUID> singles = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            bulk.add(new UUID(random.nextLong(), random.nextLong()));
            singles.add(new UUID(random.nextLong(), random.nextLong()));
        }
        final Set<UUID> bulkSet = Set.copyOf(bulk);
        for (int round = 0; round < 300; round++) {
            final DefaultDomain domain = new DefaultDomain();
            singles.subList(0, 100).forEach(domain::addPlayer);
            final AtomicBoolean partial = new AtomicBoolean();
            final CountDownLatch start = new CountDownLatch(1);
            final Thread editor = Thread.ofPlatform().start(() -> {
                awaitQuietly(start);
                for (int i = 0; i < 100; i++) {
                    domain.addPlayer(singles.get(100 + i));
                    domain.removePlayer(singles.get(i));
                }
            });
            final Thread reader = Thread.ofPlatform().start(() -> {
                awaitQuietly(start);
                int seen;
                do {
                    seen = 0;
                    for (final UUID uuid : domain.getPlayers()) {
                        if (bulkSet.contains(uuid)) {
                            seen++;
                        }
                    }
                    if (seen != 0 && seen != bulkSet.size()) {
                        partial.set(true);
                    }
                } while (seen == 0);
            });
            start.countDown();
            domain.addPlayers(bulk);
            editor.join();
            reader.join();

            assertFalse(partial.get(), "a reader saw part of a bulk add");
            final Set<UUID> expected = new HashSet<>(bulk);
            expected.addAll(singles.subList(100, 200));
            assertEquals(expected, new HashSet<>(domain.getPlayers()));
        }
    }

    private static void awaitQuietly(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void groupsAreKeptInLowerCase() {
        final DefaultDomain domain = new DefaultDomain();
        domain.addGroup("Staff");
        domain.addGroup("staff");

        assertTrue(domain.containsGroup("STAFF"));
        assertEquals(Set.of("staff"), domain.getGroups());
        assertTrue(domain.hasGroups());

        domain.removeGroup("sTaFf");

        assertFalse(domain.hasGroups());
        assertTrue(domain.isEmpty());
    }
}

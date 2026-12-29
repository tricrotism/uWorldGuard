package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.GlobalProtectedRegion;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.storage.FakeDatabase.Fault;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * When a world's document is sent to the database, and which connection carries it.
 */
class SqlRegionStoreTest {

    private FakeDatabase db;
    private SqlRegionStore store;

    @BeforeEach
    void setUp() throws SQLException {
        MockBukkit.mock();
        db = new FakeDatabase();
        store = open();
    }

    @AfterEach
    void tearDown() throws SQLException {
        store.close();
        db.close();
        MockBukkit.unmock();
    }

    private SqlRegionStore open() throws SQLException {
        return new SqlRegionStore(db.url, "", "", 10, 120);
    }

    private static RegionManager regions(final int count) {
        final RegionManager manager = new RegionManager();
        manager.addRegion(new GlobalProtectedRegion());
        for (int i = 0; i < count; i++) {
            manager.addRegion(new ProtectedCuboidRegion("region" + i * 7919,
                BlockVector3.at(i * 16, 0, 0), BlockVector3.at(i * 16 + 15, 255, 15)));
        }
        return manager;
    }

    private RegionManager loaded(final SqlRegionStore from) throws Exception {
        final RegionManager manager = new RegionManager();
        from.load("world", manager);
        return manager;
    }

    private static Map<String, String> content(final RegionManager manager) {
        final Map<String, String> content = new TreeMap<>();
        for (final ProtectedRegion region : manager.getRegions()) {
            content.put(region.getId(), region.getPriority() + " " + new TreeSet<>(region.getMembers().getPlayers())
                + " " + region.getFlag(Flags.PVP) + " " + region.getMinimumPoint());
        }
        return content;
    }

    @Test
    void anUnchangedWorldIsSentOnce() throws Exception {
        final RegionManager manager = regions(500);
        store.save("world", manager);
        store.saveIfChanged("world", manager);
        assertEquals(1, db.count("INSERT"));

        final SqlRegionStore next = open();
        final RegionManager again = loaded(next);
        next.saveIfChanged("world", again);
        assertEquals(1, db.count("INSERT"), "a load alone must be enough to know the row");
        next.close();
    }

    /**
     * A row that could not be read completely, or a read that failed, must not count as known: the
     * next save after a repair would then be skipped.
     */
    @Test
    void aFailedLoadLeavesNothingToSkipASaveBy() throws Exception {
        final RegionManager manager = regions(3);
        store.save("world", manager);
        final String whole = db.rows.get("world");

        db.rows.put("world", whole.substring(0, whole.indexOf("  region7919:") + 13));
        assertThrows(Exception.class, () -> loaded(store));
        store.save("world", manager);
        assertEquals(whole, db.rows.get("world"));

        db.rows.put("world", "");
        assertThrows(Exception.class, () -> loaded(store), "an empty row is not a world without regions");
        db.fail("SELECT", Fault.LOST);
        assertThrows(Exception.class, () -> loaded(open()));
        store.save("world", manager);
        assertEquals(whole, db.rows.get("world"));
    }

    @Test
    void aMemberAddedWithoutTheDirtyBitIsStored() throws Exception {
        store.save("world", regions(3));
        final RegionManager manager = loaded(store);
        manager.clearDirty();
        final UUID member = UUID.randomUUID();
        manager.getRegion("region7919").getMembers().addPlayer(member);

        assertFalse(manager.clearDirty(), "this edit is known not to set the dirty bit");
        store.saveIfChanged("world", manager);
        assertTrue(loaded(open()).getRegion("region7919").getMembers().getPlayers().contains(member));
    }

    /**
     * Another server on the same database can have replaced the row since, and an admin who makes the
     * edit again has to get it stored.
     */
    @Test
    void anEditMadeAgainIsWrittenOverARowThatChangedSince() throws Exception {
        final RegionManager manager = regions(3);
        manager.getRegion("region0").setPriority(5);
        store.save("world", manager);
        db.rows.put("world", "regions: {}\n");

        manager.getRegion("region0").setPriority(5);
        store.save("world", manager);
        assertEquals(content(manager), content(loaded(open())));
    }

    @Test
    void aFailedOrUnconfirmedWriteIsRepeated() throws Exception {
        final RegionManager manager = regions(3);
        store.save("world", manager);
        for (final Fault fault : new Fault[]{Fault.LOST, Fault.UNCONFIRMED}) {
            manager.getRegion("region0").setPriority(manager.getRegion("region0").getPriority() + 1);
            db.fail("INSERT", fault);
            db.fail("UPDATE", fault);
            assertThrows(SQLException.class, () -> store.save("world", manager));
            final long before = db.count("INSERT");
            store.saveIfChanged("world", manager);
            assertEquals(before + 1, db.count("INSERT"), fault.name());
            assertEquals(content(manager), content(loaded(open())));
        }
    }

    @Test
    void goingBackToTheOldStateAfterAnUnconfirmedWriteIsStored() throws Exception {
        final RegionManager manager = regions(3);
        store.save("world", manager);
        manager.getRegion("region0").setPriority(9);
        db.fail("INSERT", Fault.UNCONFIRMED);
        db.fail("UPDATE", Fault.LOST);
        assertThrows(SQLException.class, () -> store.save("world", manager));
        manager.getRegion("region0").setPriority(0);
        store.saveIfChanged("world", manager);
        assertEquals(0, loaded(open()).getRegion("region0").getPriority());
    }

    @Test
    void aFailedLoadForgetsTheRow() throws Exception {
        final RegionManager manager = regions(3);
        store.save("world", manager);
        store.startupDone();
        db.fail("SELECT", Fault.LOST);
        assertThrows(SQLException.class, () -> store.load("world", new RegionManager()));
        store.saveIfChanged("world", manager);
        assertEquals(2, db.count("INSERT"));
    }

    @Test
    void anUnloadedWorldIsForgotten() throws Exception {
        final RegionManager manager = regions(3);
        store.save("world", manager);
        store.unload("world");
        store.saveIfChanged("world", manager);
        assertEquals(2, db.count("INSERT"));
    }

    @Test
    void aRowChangedOutsideStaysUntilTheWorldIsEdited() throws Exception {
        final RegionManager manager = regions(3);
        store.save("world", manager);
        db.rows.put("world", "regions: {}\n");
        store.saveIfChanged("world", manager);
        assertEquals("regions: {}\n", db.rows.get("world"));
        db.rows.remove("world");
        store.saveIfChanged("world", manager);
        assertNull(db.rows.get("world"));

        manager.getRegion("region0").setPriority(4);
        store.save("world", manager);
        assertEquals(content(manager), content(loaded(open())));
    }

    @Test
    void theRowAlwaysMatchesAfterASaveThatReturned() throws Exception {
        final Random random = new Random(7);
        RegionManager manager = regions(40);
        for (int step = 0; step < 6000; step++) {
            final ProtectedRegion region = manager.getRegions().stream()
                .skip(random.nextInt(manager.size())).findFirst().orElseThrow();
            switch (random.nextInt(8)) {
                case 0 -> region.setPriority(random.nextInt(3));
                case 1 -> region.getMembers().addPlayer(new UUID(0, random.nextInt(4)));
                case 2 -> region.getMembers().removePlayer(new UUID(0, random.nextInt(4)));
                case 3 -> region.setFlag(Flags.PVP, random.nextBoolean() ? State.DENY : null);
                case 4 -> {
                    final int at = random.nextInt(60);
                    manager.addRegion(new ProtectedCuboidRegion("extra" + at,
                        BlockVector3.at(at, 0, 0), BlockVector3.at(at + 1, 5, 5)));
                }
                case 5 -> manager.removeRegion("extra" + random.nextInt(60));
                case 6 -> {
                    db.fail("INSERT", random.nextBoolean() ? Fault.LOST : Fault.UNCONFIRMED);
                    db.fail("UPDATE", random.nextBoolean() ? Fault.LOST : Fault.UNCONFIRMED);
                }
                default -> {}
            }
            try {
                store.saveIfChanged("world", manager);
            } catch (final SQLException _) {
                continue;
            }
            final RegionManager stored = new RegionManager();
            new RegionSerializer().fromYaml(db.rows.get("world"), stored);
            assertEquals(content(manager), content(stored), "step " + step);
            if (random.nextInt(50) == 0) {
                manager = loaded(store);
            }
        }
    }

    @Test
    void startupLoadsShareOneConnection() throws Exception {
        for (int i = 0; i < 10; i++) {
            store.load("world" + i, new RegionManager());
        }
        assertEquals(1, db.connects.size());
        assertEquals(1, db.open.size());

        store.startupDone();
        assertTrue(db.open.isEmpty());
        store.load("world", new RegionManager());
        assertEquals(2, db.connects.size());
        assertTrue(db.open.isEmpty());
    }

    @Test
    void aDeadStartupConnectionIsReplaced() throws Exception {
        store.save("world", regions(3));
        db.fail("SELECT", Fault.LOST);
        assertEquals(4, loaded(store).size());
        assertEquals(1, db.open.size());
    }

    @Test
    void closingBeforeTheFirstTickClosesTheStartupConnection() {
        store.close();
        assertTrue(db.open.isEmpty());
    }

    @Test
    void onlyAnOldTableIsWidened() throws Exception {
        assertEquals(0, db.count("ALTER"));
        db.wideColumn = false;
        open().close();
        assertEquals(1, db.count("CREATE"));
        assertEquals(1, db.count("ALTER"));
    }

    private Properties connectWith(final String url, final int connectSeconds, final int readSeconds) throws SQLException {
        new SqlRegionStore(url, "", "", connectSeconds, readSeconds).close();
        return db.connects.getLast();
    }

    @Test
    void timeoutsReachTheDriverInMilliseconds() throws Exception {
        final Properties both = connectWith(db.url, 10, 120);
        assertEquals("10000", both.getProperty("connectTimeout"));
        assertEquals("120000", both.getProperty("socketTimeout"));

        assertNull(connectWith(db.url + "?socketTimeout=5000", 10, 120).getProperty("socketTimeout"));
        assertNull(connectWith(db.url, 10, 0).getProperty("socketTimeout"));
        assertEquals("2147483647", connectWith(db.url, 10, 99_999_999).getProperty("socketTimeout"));

        try (FakeDatabase sqlite = new FakeDatabase("jdbc:sqlite:")) {
            new SqlRegionStore(sqlite.url, "", "", 10, 120).close();
            assertTrue(sqlite.connects.getLast().isEmpty());
        }
    }

    @Test
    void theFallbackIsForAnUnknownStatementOnly() throws Exception {
        db.fail("INSERT", Fault.LOST);
        assertThrows(SQLException.class, () -> store.save("world", regions(1)));
        assertEquals(0, db.count("UPDATE"));

        db.fail("INSERT", Fault.UNSUPPORTED);
        store.save("world", regions(1));
        assertEquals(1, db.count("UPDATE"));
        assertEquals(2, loaded(open()).size());
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aSaveTheDatabaseStopsReadingEndsAndTheNextOneGoesThrough() throws Exception {
        store = new SqlRegionStore(db.url, "", "", 1, 1);
        final RegionManager manager = regions(3);
        store.save("world", manager);
        manager.getRegion("region0").setPriority(5);
        db.fail("INSERT", Fault.STUCK);
        final long start = System.nanoTime();
        final SQLException e = assertThrows(SQLException.class, () -> store.save("world", manager));
        assertTrue(System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(3), "a slow save must not be ended early");
        assertTrue(e.getMessage().contains("World 'world' was not saved"), e.getMessage());

        store.saveIfChanged("world", manager);
        assertEquals(content(manager), content(loaded(open())));
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aStopEndsAStuckSaveSoonerAndNoOther() throws Exception {
        final RegionManager manager = regions(3);
        db.fail("INSERT", Fault.STUCK);
        final CompletableFuture<Exception> ended = new CompletableFuture<>();
        Thread.ofPlatform().daemon().start(() -> ended.complete(assertThrows(SQLException.class, () -> store.save("world", manager))));
        while (db.mostWritingAtOnce.get() == 0) {
            Thread.sleep(5);
        }
        store.stopping(1);
        ended.get(20, TimeUnit.SECONDS);
        store.save("world", manager);
        assertEquals(content(manager), content(loaded(open())));
        assertEquals(1, db.mostWritingAtOnce.get());
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aCallerInterruptedAtTheStopEndsTheSaveBeforeItReturns() throws Exception {
        db.fail("INSERT", Fault.STUCK);
        final CompletableFuture<Boolean> interrupted = new CompletableFuture<>();
        final Thread caller = Thread.ofVirtual().start(() -> {
            assertThrows(SQLException.class, () -> store.save("world", regions(1)));
            interrupted.complete(Thread.currentThread().isInterrupted());
        });
        while (db.mostWritingAtOnce.get() == 0) {
            Thread.sleep(5);
        }
        caller.interrupt();
        assertTrue(interrupted.get(20, TimeUnit.SECONDS));
    }

    /**
     * A silent network can deliver the statement of a save that was given up after a later save went
     * through. The older regions would then replace the newer ones for good.
     */
    @Test
    void aSaveThatWasGivenUpNeverArrivesAfterALaterOne() throws Exception {
        final RegionManager manager = regions(3);
        db.fail("INSERT", Fault.LATE);
        assertThrows(SQLException.class, () -> store.save("world", manager));
        manager.getRegion("region0").setPriority(8);
        store.save("world", manager);
        db.arriveLate();
        assertEquals(8, loaded(open()).getRegion("region0").getPriority());
        assertEquals(1, db.count("KILL"));
    }

    @Test
    void savesGoOnWhereTheDatabaseHasNoNamedLocks() throws Exception {
        db.noLocks = true;
        final RegionManager manager = regions(3);
        store.save("world", manager);
        db.fail("INSERT", Fault.LOST);
        assertThrows(SQLException.class, () -> store.save("world", manager));
        store.save("world", manager);
        assertEquals(content(manager), content(loaded(open())));
        assertEquals(0, db.count("KILL"));
    }

    private static List<String> warnings(final Executable body) throws Exception {
        final List<String> lines = new ArrayList<>();
        final Logger logger = Logger.getLogger("uWorldGuard");
        final Handler handler = new Handler() {
            @Override
            public void publish(final LogRecord entry) {
                lines.add(entry.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try {
            body.run();
        } finally {
            logger.removeHandler(handler);
        }
        return lines;
    }

    private interface Executable {
        void run() throws Exception;
    }

    /**
     * Three regions whose document is a little over {@code megabytes} long.
     */
    private static RegionManager sized(final int megabytes) {
        final RegionManager manager = regions(3);
        manager.getRegion("region7919").setFlag(Flags.GREETING, "a".repeat(megabytes << 20));
        return manager;
    }

    @Test
    void aWorldOverTheLimitIsUploadedAsTheSameRow() throws Exception {
        final RegionManager manager = sized(17);
        db.packetLimit = 64 << 20;
        store = open();
        store.save("small", manager);
        db.packetLimit = 16 << 20;
        store = open();
        store.save("world", manager);

        assertEquals(1, db.count("LOAD"));
        assertEquals(1, db.count("INSERT"));
        assertEquals(db.rows.get("small"), db.rows.get("world"));
        final Path folder = Path.of(db.connects.getLast().getProperty("allowLoadLocalInfileInPath"));
        assertFalse(Files.exists(folder), "the uploaded file must not be left behind");
        assertEquals(1, db.connects.stream().filter(info -> info.containsKey("allowLoadLocalInfileInPath")).count());
    }

    /**
     * The row could be written there, and then nobody could read it.
     */
    @Test
    void belowTheSmallestUsableLimitNoUploadIsTriedOrPromised() throws Exception {
        for (final int limit : new int[]{1 << 20, 4 << 20, (16 << 20) - 1024}) {
            db.packetLimit = limit;
            store = open();
            final RegionManager manager = sized((limit >> 20) + 1);
            final List<String> lines = warnings(() -> {
                final SQLException e = assertThrows(SQLException.class, () -> store.save("world", manager));
                assertTrue(e.getMessage().contains("World 'world' was not saved"), e.getMessage());
                assertTrue(e.getMessage().contains("SET GLOBAL max_allowed_packet="), e.getMessage());
            });
            assertEquals(1, lines.size(), lines.toString());
            assertTrue(lines.getFirst().contains("It cannot be saved") && !lines.getFirst().contains("upload"), lines.toString());
            assertEquals(0, db.count("LOAD"));
            assertNull(db.rows.get("world"));
        }
    }

    @Test
    void anUploadThatReadsBackDifferentIsNotCommitted() throws Exception {
        final RegionManager manager = sized(17);
        store.save("world", manager);
        final String before = db.rows.get("world");
        manager.getRegion("region0").setPriority(5);
        for (final Fault fault : new Fault[]{Fault.CUT_SHORT, Fault.LOST, Fault.UNCONFIRMED}) {
            db.fail("LOAD", fault);
            final SQLException e = assertThrows(SQLException.class, () -> store.save("world", manager));
            assertTrue(e.getMessage().contains("max_allowed_packet"), e.getMessage());
            assertEquals(before, db.rows.get("world"), fault.name());
        }
        store.save("world", manager);
        assertEquals(content(manager), content(loaded(open())));
    }

    @Test
    void withoutUploadsTheErrorSaysWhatToRaise() throws Exception {
        db.packetLimit = 20_000;
        db.uploads = false;
        store = open();
        final RegionManager manager = regions(500);
        final SQLException e = assertThrows(SQLException.class, () -> store.save("world", manager));
        assertTrue(e.getMessage().contains("World 'world' was not saved"), e.getMessage());
        assertTrue(e.getMessage().contains("SET GLOBAL max_allowed_packet="), e.getMessage());
        assertNull(db.rows.get("world"));

        db.packetLimit = 16 << 20;
        store.save("world", manager);
        assertEquals(content(manager), content(loaded(open())), "a raised limit must be noticed without a restart");
    }

    @Test
    void aLimitThatFellBackIsNoticed() throws Exception {
        final RegionManager manager = sized(17);
        db.packetLimit = 64 << 20;
        store = open();
        store.save("world", manager);
        assertEquals(0, db.count("LOAD"));
        db.packetLimit = 16 << 20;
        manager.getRegion("region0").setPriority(6);
        store.save("world", manager);
        assertEquals(1, db.count("LOAD"));
        assertEquals(content(manager), content(loaded(open())));
    }

    @Test
    void aWorldPastHalfTheLimitIsWarnedAboutOnce() throws Exception {
        final RegionManager manager = regions(500);
        store.save("world", manager);
        db.uploads = false;
        db.packetLimit = db.rows.get("world").length() * 3L / 2;
        store = open();
        final List<String> lines = warnings(() -> {
            final RegionManager again = loaded(store);
            again.getRegion("region0").setPriority(3);
            store.save("world", again);
        });
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.getFirst().contains("World 'world'") && lines.getFirst().contains("max_allowed_packet="));

        db.uploads = true;
        db.packetLimit = 16 << 20;
        store = open();
        assertEquals(List.of(), warnings(() -> store.save("world", sized(9))));
    }

    @Test
    void aMissingPermissionIsNamedAndTheRowStays() throws Exception {
        final RegionManager manager = regions(3);
        store.save("world", manager);
        final String before = db.rows.get("world");
        manager.getRegion("region0").setPriority(5);
        db.denied.add("UPDATE");
        final SQLException e = assertThrows(SQLException.class, () -> store.save("world", manager));
        assertTrue(e.getMessage().contains("World 'world' was not saved") && e.getMessage().contains("lacks UPDATE"), e.getMessage());
        assertFalse(e.getMessage().contains("10.0.0.7"), "no address in it");
        assertEquals(before, db.rows.get("world"));

        db.denied.clear();
        store.saveIfChanged("world", manager);
        assertEquals(content(manager), content(loaded(open())));
    }

    @Test
    void anUploadWithoutDeleteSaysWhatIsMissing() throws Exception {
        final RegionManager manager = sized(17);
        store.save("world", manager);
        final String before = db.rows.get("world");
        manager.getRegion("region0").setPriority(5);
        db.denied.add("DELETE");
        final SQLException e = assertThrows(SQLException.class, () -> store.save("world", manager));
        assertTrue(e.getMessage().contains("lacks DELETE"), e.getMessage());
        assertTrue(e.getMessage().contains("max_allowed_packet="), "raising the limit helps too: " + e.getMessage());
        assertEquals(before, db.rows.get("world"));

        db.denied.clear();
        store.saveIfChanged("world", manager);
        assertEquals(content(manager), content(loaded(open())));
    }
}

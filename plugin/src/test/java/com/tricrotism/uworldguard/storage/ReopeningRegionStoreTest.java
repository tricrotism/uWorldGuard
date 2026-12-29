package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.InlineAsync;
import com.tricrotism.uworldguard.region.GlobalProtectedRegion;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A database that cannot be opened when the server starts: every world is locked, one try answers for
 * all of them, the console is told once and never the password, and the worlds unlock when it is back.
 */
class ReopeningRegionStoreTest {

    private static final int WORLDS = 12;
    private static final String SECRET = "hunter2";

    private ServerMock server;
    private Plugin plugin;
    private FakeDatabase db;
    private ReopeningRegionStore store;
    private RegionContainerImpl container;
    private final AtomicLong clock = new AtomicLong();
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        InlineAsync.install(server);
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        plugin.getLogger().addHandler(new Handler() {
            @Override
            public void publish(final LogRecord entry) {
                final StringWriter text = new StringWriter();
                text.append(entry.getLevel().getName()).append(' ').append(entry.getMessage());
                if (entry.getThrown() != null) {
                    entry.getThrown().printStackTrace(new PrintWriter(text));
                }
                log.add(text.toString());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        for (int i = 0; i < WORLDS; i++) {
            server.addSimpleWorld("world" + i);
        }
        db = new FakeDatabase();
        final SqlRegionStore writer = new SqlRegionStore(db.url, "", "", 10, 120);
        final RegionManager stored = new RegionManager();
        stored.addRegion(new GlobalProtectedRegion());
        stored.addRegion(new ProtectedCuboidRegion("claim", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 255, 9)));
        for (int i = 0; i < WORLDS; i++) {
            writer.save("world" + i, stored);
        }
        writer.startupDone();
        db.connects.clear();
    }

    @AfterEach
    void tearDown() throws SQLException {
        if (store != null) {
            store.close();
        }
        db.close();
        MockBukkit.unmock();
    }

    private void boot(final String url) {
        store = new ReopeningRegionStore(() -> new SqlRegionStore(url, "root", SECRET, 10, 120), plugin.getLogger(),
            clock::get);
        container = new RegionContainerImpl(plugin, store);
        container.loadAll();
    }

    private void goDown() {
        db.down = new SQLNonTransientConnectionException("Could not connect to " + db.url + "?password=" + SECRET, "08S01");
    }

    /**
     * Passes server time. The mock's own way of waiting for async tasks runs delayed ones as well, which
     * never ends while a world is tried again and again.
     */
    private void seconds(final int count) {
        for (int i = 0; i < count; i++) {
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            server.getScheduler().performTicks(20);
        }
    }

    private void eventually(final BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 100 && !done.getAsBoolean(); i++) {
            server.getScheduler().performTicks(1);
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean());
    }

    private long locked() {
        return server.getWorlds().stream().filter(world -> container.get(world).isLocked()).count();
    }

    private boolean mayBuild(final World world, final int x) {
        return container.createQuery().testBuild(new Location(world, x, 64, 5), null);
    }

    @Test
    void everyWorldIsLockedAfterOneTryAndNothingIsWritten() throws Exception {
        final Map<String, String> before = new HashMap<>(db.rows);
        goDown();
        boot(db.url);

        assertEquals(1, db.connects.size(), "one try at startup, however many worlds");
        assertEquals(WORLDS, locked());
        assertFalse(mayBuild(server.getWorlds().getFirst(), 500));
        container.saveAll();
        seconds(3);
        container.saveAllBlocking(1, 5);
        assertEquals(before, db.rows);
    }

    @Test
    void theWorldsUnlockByThemselvesWhenTheDatabaseIsBack() throws Exception {
        goDown();
        boot(db.url);
        seconds(5);
        db.down = null;
        for (int i = 0; i < 40 && locked() > 0; i++) {
            seconds(10);
        }
        eventually(db.open::isEmpty);

        assertEquals(0, locked());
        for (final World world : server.getWorlds()) {
            assertFalse(mayBuild(world, 5), "the claim is back in " + world.getName());
            assertTrue(mayBuild(world, 500), world.getName());
        }
    }

    @Test
    void aReloadTriesAtOnceAndOnceForAllWorlds() throws Exception {
        goDown();
        boot(db.url);
        seconds(2);
        db.connects.clear();
        final Map<String, String> answers = new ConcurrentHashMap<>();
        container.retryLocked((world, reason) -> answers.put(world, String.valueOf(reason)));
        eventually(() -> answers.size() == WORLDS);
        assertTrue(answers.get("world0").contains("does not answer"), answers.get("world0"));
        assertEquals(1, db.connects.size());

        db.down = null;
        answers.clear();
        container.retryLocked((world, reason) -> answers.put(world, String.valueOf(reason)));
        eventually(() -> answers.size() == WORLDS);
        assertEquals(Set.of("null"), new HashSet<>(answers.values()));
        assertEquals(0, locked());
    }

    @Test
    void theConsoleIsToldPlainlyWithoutSecretsAndWithoutAFlood() throws Exception {
        goDown();
        boot(db.url);
        final List<String> first = List.copyOf(log);
        assertEquals(1, first.stream().filter(line -> line.startsWith("SEVERE")).count(), first.toString());
        assertTrue(first.stream().anyMatch(line -> line.contains("LOCKED") && line.contains("does not answer")
            && line.contains("/uwg reload")), first.toString());

        seconds(1200);
        final String all = String.join("\n", log);
        assertFalse(all.contains(SECRET), "the password");
        assertFalse(all.contains(db.url), "the address");
        assertTrue(log.size() >= 5 && log.size() <= 12, log.size() + " lines in 20 minutes with " + WORLDS + " worlds:\n" + all);
        assertTrue(db.connects.size() <= 12, db.connects.size() + " tries");
    }

    @Test
    void aMisspelledAddressIsExplainedAndDoesNotFlood() throws Exception {
        boot("jdbc:mysqll://root:" + SECRET + "@db.example/uwg");
        assertEquals(WORLDS, locked());
        assertTrue(log.stream().anyMatch(line -> line.contains("no database driver")), log.toString());

        seconds(1200);
        final String all = String.join("\n", log);
        assertFalse(all.contains(SECRET) || all.contains("db.example"), all);
        assertTrue(log.size() <= 12, log.size() + " lines:\n" + all);
    }

    /**
     * A default it did not pass on would silently replace what the real store does.
     */
    @Test
    void everythingAStoreCanOverrideIsPassedOn() {
        for (final Method method : RegionStore.class.getMethods()) {
            assertDoesNotThrow(() -> ReopeningRegionStore.class.getDeclaredMethod(method.getName(), method.getParameterTypes()));
        }
    }

    @Test
    void whatIsWrongIsNamedByWhatTheDatabaseAnswers() {
        assertTrue(ReopeningRegionStore.explain(new SQLException("Access denied for 'root'", "28000", 1045)).contains("user name or password"));
        assertTrue(ReopeningRegionStore.explain(new SQLException("Unknown database 'x'", "42000", 1049)).contains("does not exist"));
        assertTrue(ReopeningRegionStore.explain(new SQLException("refused", "08S01")).contains("does not answer"));
        assertTrue(ReopeningRegionStore.explain(new SQLException("No suitable driver found for jdbc:x", "08001")).contains("no database driver"));
        assertTrue(ReopeningRegionStore.explain(new SQLException("Too many connections", "08004", 1040)).contains("too many connections"));
        assertTrue(ReopeningRegionStore.explain(new SQLException("User x already has more than 'max_user_connections'", "42000", 1203)).contains("too many connections"));
        for (final int code : new int[]{1044, 1142, 1143, 1227}) {
            final String reason = ReopeningRegionStore.explain(new SQLException("CREATE command denied to user 'x'", "42000", code));
            assertTrue(reason.contains("permission") && reason.contains("CREATE") && !reason.contains("'x'"), reason);
        }
        assertTrue(ReopeningRegionStore.explain(new SQLException("Public Key Retrieval is not allowed", "08001")).contains("allowPublicKeyRetrieval"));
        assertTrue(ReopeningRegionStore.explain(new SQLException("No suitable driver found for jdbc:mariadb://h/x", "08001")).contains("jdbc:mysql:"));
        assertTrue(ReopeningRegionStore.explain(new NoClassDefFoundError("com/mysql/Driver")).contains("NoClassDefFoundError"));
        final String unknown = ReopeningRegionStore.explain(new SQLException("secret text", "HY000", 77));
        assertTrue(unknown.contains("77") && !unknown.contains("secret"), unknown);
    }

    /**
     * An unreachable host costs the connect timeout. The server start may pay it once, not per world.
     */
    @Test
    void aSlowRefusalHoldsTheStartOnce() {
        goDown();
        db.connectMillis = 400;
        final long start = System.nanoTime();
        boot(db.url);
        final long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertEquals(WORLDS, locked());
        assertTrue(millis < 1600, millis + " ms for " + WORLDS + " worlds");
    }

    @Test
    void aStoreThatOpensDuringTheShutdownIsClosedAgain() throws Exception {
        final RegionStoreStub late = new RegionStoreStub();
        final java.util.concurrent.CountDownLatch opening = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        store = new ReopeningRegionStore(() -> {
            opening.countDown();
            go.await();
            return late;
        }, plugin.getLogger());
        final Thread loading = Thread.startVirtualThread(() ->
            assertThrows(IOException.class, () -> store.load("world0", new RegionManager())));
        opening.await();
        store.close();
        go.countDown();
        loading.join();

        assertTrue(late.closed);
    }

    private static final class RegionStoreStub implements RegionStore {
        volatile boolean closed;

        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}

        @Override
        public void close() {
            closed = true;
        }
    }
}

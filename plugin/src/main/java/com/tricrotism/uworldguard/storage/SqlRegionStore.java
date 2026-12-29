package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import org.bukkit.Bukkit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.time.Duration;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JDBC-backed store: one row per world holding the same YAML document {@link YamlRegionStore}
 * writes to disk, so the two backends are interchangeable. Disabled by default; intended for
 * SQLite (the server brings the driver) but works with any JDBC URL whose driver is present.
 *
 * <p>Standard {@code java.sql} only — no compile-time driver dependency. All calls run on the
 * async scheduler, so blocking I/O here never touches a region thread.
 *
 * <p>Callers must not run two calls for the same world at once. {@code RegionContainerImpl} holds a
 * lock per world, so the hash kept for a world always belongs to the last document sent.
 */
@NullMarked
public final class SqlRegionStore implements RegionStore {

    private final String url;
    private final String user;
    private final String password;
    private final long connectTimeoutMillis;
    private final long readTimeoutMillis;
    private final RegionSerializer serializer = new RegionSerializer();
    private final String upsertSql;
    /**
     * SHA-256 of the document each world's row is known to hold, so an unchanged world is not sent
     * again. The manager's dirty bit cannot answer this: an edit made directly on a region's members
     * never sets it. An entry is dropped before a load or a write starts and set only once it has
     * succeeded, so a write that failed or was never confirmed is always repeated.
     */
    private final Map<String, byte[]> storedHashes = new ConcurrentHashMap<>();
    /**
     * An idle connection older than this is replaced rather than reused, since a firewall or the
     * server may have dropped it without either end hearing.
     */
    private static final long MAX_IDLE_NANOS = TimeUnit.SECONDS.toNanos(10);

    private record Idle(Connection connection, long since) {}

    /**
     * The connection startup loads share, while none of them is using it. Opening one takes several
     * round trips, which every startup world used to pay on the main thread.
     */
    private final AtomicReference<@Nullable Idle> idle = new AtomicReference<>();
    private volatile boolean starting = true;

    private static final Logger LOG = Logger.getLogger("uWorldGuard");

    /**
     * The largest statement a MySQL or MariaDB server takes, 16 MB on a default MariaDB, which one
     * world passes at roughly 50,000 regions. No limit on any other database.
     */
    private volatile long packetLimit = Long.MAX_VALUE;
    /**
     * 1 MB, the smallest limit any MySQL or MariaDB release has shipped with. A document below it is
     * sent without asking for the limit again.
     */
    private static final long RECHECK_SIZE = 1 << 20;
    /**
     * 16 MB, the size of the parts a long reply comes in. MySQL's driver refuses a part larger than the
     * server's limit, so under a lower one it could never read an uploaded row again, neither to check it
     * nor at the next start.
     */
    private static final long SMALLEST_UPLOAD_LIMIT = 1 << 24;
    /**
     * Whether {@code LOAD DATA LOCAL} can be used, the one way past {@link #packetLimit}.
     */
    private volatile boolean uploadsAllowed;
    /**
     * Worlds whose size has been warned about since startup.
     */
    private final Set<String> warnedWorlds = ConcurrentHashMap.newKeySet();

    /**
     * The mark of each world's last save, by world, until the database has confirmed it, see
     * {@link #replaceEarlierSave}.
     */
    private final Map<String, String> unanswered = new ConcurrentHashMap<>();
    private final Set<RunningSave> runningSaves = ConcurrentHashMap.newKeySet();
    /**
     * Half a megabit. A save that gets through slower than this can only finish with a longer read timeout.
     */
    private static final int SLOWEST_BYTES_PER_SECOND = 1 << 16;
    private static final Duration LOOK_AT_SAVE = Duration.ofSeconds(1);
    private static final Pattern SOCKET_TIMEOUT = Pattern.compile("socketTimeout=(\\d{1,10})");

    public SqlRegionStore(
        final String url,
        final String user,
        final String password,
        final int connectTimeoutSeconds,
        final int readTimeoutSeconds
    ) throws SQLException {
        this.connectTimeoutMillis = connectTimeoutSeconds * 1000L;
        this.readTimeoutMillis = readTimeoutSeconds * 1000L;
        this.url = url;
        this.user = user;
        this.password = password;
        final Connection connection = connect(null);
        try (Statement statement = connection.createStatement()) {
            final boolean mysql = isMySql(connection);
            this.upsertSql = mysql
                ? "INSERT INTO uwg_regions (world, data) VALUES (?, ?)"
                + " ON DUPLICATE KEY UPDATE data = VALUES(data)"
                : "INSERT INTO uwg_regions (world, data) VALUES (?, ?)"
                + " ON CONFLICT(world) DO UPDATE SET data = excluded.data";
            if (!mysql || !inspect(statement)) {
                statement.execute("CREATE TABLE IF NOT EXISTS uwg_regions ("
                    + "world VARCHAR(255) PRIMARY KEY, data "
                    + (mysql ? "LONGTEXT CHARACTER SET utf8mb4" : "TEXT") + " NOT NULL)");
                if (mysql) {
                    statement.execute("ALTER TABLE uwg_regions MODIFY data LONGTEXT CHARACTER SET utf8mb4 NOT NULL");
                }
            }
        } catch (final SQLException | RuntimeException e) {
            closeQuietly(connection);
            throw e;
        }
        release(connection);
    }

    /**
     * MySQL and MariaDB are the two backends whose SQL differs here. Their {@code TEXT} holds 65,535
     * bytes, and one world's document passes that with a few hundred regions: strict mode then
     * refuses every save, and non-strict mode truncates the document, so the next load cannot parse
     * it and that world is locked. Tables created before this are widened in place,
     * which keeps every row. They also take {@code ON DUPLICATE KEY} rather than {@code ON CONFLICT}.
     */
    private static boolean isMySql(final Connection connection) throws SQLException {
        final String product = connection.getMetaData().getDatabaseProductName();
        return "MySQL".equalsIgnoreCase(product) || "MariaDB".equalsIgnoreCase(product);
    }

    /**
     * Reads the size limit a MySQL or MariaDB server has now, and looks at the table in the same
     * round trip.
     *
     * @return whether the table exists with the column the CREATE and ALTER would leave behind
     */
    private boolean inspect(final Statement statement) throws SQLException {
        try (ResultSet rs = statement.executeQuery("SELECT @@max_allowed_packet, @@local_infile,"
            + " (SELECT COUNT(*) FROM information_schema.columns"
            + " WHERE table_schema = DATABASE() AND table_name = 'uwg_regions' AND column_name = 'data'"
            + " AND data_type = 'longtext' AND character_set_name = 'utf8mb4' AND is_nullable = 'NO')")) {
            rs.next();
            packetLimit = rs.getLong(1);
            uploadsAllowed = rs.getInt(2) == 1 && packetLimit >= SMALLEST_UPLOAD_LIMIT;
            return rs.getInt(3) == 1;
        }
    }

    /**
     * Whether the database refused the statement as one it does not know, going by the SQL standard's
     * classes for syntax errors (42) and unsupported features (0A).
     */
    private static boolean isUnsupported(final SQLException e) {
        final String state = e.getSQLState();
        return e instanceof SQLSyntaxErrorException || e instanceof SQLFeatureNotSupportedException
            || state != null && (state.startsWith("42") || state.startsWith("0A"));
    }

    private static final Pattern DENIED = Pattern.compile("\\b([A-Z]+(?:, [A-Z]+)*) command denied");
    /**
     * The errors MySQL and MariaDB answer with when a login may not use a table or a column of it.
     */
    private static final Set<Integer> NO_ACCESS = Set.of(1142, 1143);

    /**
     * Only the permission is taken from the message, which also names the login and its address.
     *
     * @return what the login lacks, or {@code null} when {@code failure} has another cause
     */
    private static @Nullable String missingPermission(final Exception failure) {
        if (!(failure instanceof final SQLException sql) || !NO_ACCESS.contains(sql.getErrorCode())) {
            return null;
        }
        final Matcher denied = DENIED.matcher(String.valueOf(sql.getMessage()));
        return denied.find() ? denied.group(1) : "a permission";
    }

    /**
     * Update-then-insert for a backend without {@code ON CONFLICT}, wrapped in a transaction so the
     * two statements cannot interleave with another save's.
     */
    private static void saveInTransaction(
        final Connection connection, final String worldName, final String data
    ) throws SQLException {
        final boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (PreparedStatement update = connection.prepareStatement(
                "UPDATE uwg_regions SET data = ? WHERE world = ?")) {
                update.setString(1, data);
                update.setString(2, worldName);
                if (update.executeUpdate() == 0) {
                    try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO uwg_regions (world, data) VALUES (?, ?)")) {
                        insert.setString(1, worldName);
                        insert.setString(2, data);
                        insert.executeUpdate();
                    }
                }
            }
            connection.commit();
        } catch (final SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    /**
     * Whether {@code driverClass} is the copy this plugin's own classpath supplies. Comparing the
     * driver's classloader against ours is not enough: Paper hands a plugin's downloaded libraries to
     * a loader beside the plugin's rather than above it, so the driver's loader is never literally
     * this class's. Resolving the name through our classpath and comparing the {@link Class} objects
     * answers it exactly — another plugin's copy of the same driver is a different class, and stays
     * registered. The second check leaves a server-supplied driver alone for the same reason.
     */
    private static boolean loadedByThisPlugin(final Class<?> driverClass) {
        final String name = driverClass.getName();
        try {
            if (Class.forName(name, false, SqlRegionStore.class.getClassLoader()) != driverClass) {
                return false;
            }
        } catch (final ClassNotFoundException e) {
            return false;
        }
        try {
            Bukkit.class.getClassLoader().loadClass(name);
            return false;
        } catch (final ClassNotFoundException e) {
            return true;
        }
    }

    /**
     * The hash is taken from {@code manager} as it was read rather than from the row's own text, since
     * the regions can come back in another order than they were written in. When another plugin's flag
     * refuses to be written, the regions have still loaded and only the skip is lost.
     *
     * @param manager must be empty, or the hash would cover regions the row does not hold
     */
    @Override
    public void load(final String worldName, final RegionManager manager) throws Exception {
        storedHashes.remove(worldName);
        final String data = read(worldName);
        if (data == null) {
            return;
        }
        serializer.fromYaml(data, manager);
        try {
            final byte[] bytes = serializer.toYaml(manager).getBytes(StandardCharsets.UTF_8);
            storedHashes.put(worldName, hash(bytes));
            warnIfLarge(worldName, packetSize(bytes));
        } catch (final RuntimeException e) {
            storedHashes.remove(worldName);
        }
    }

    /**
     * Reads over the shared startup connection when there is a fresh one, and over a new one when
     * there is not or when the shared one turns out to be dead.
     */
    private @Nullable String read(final String worldName) throws SQLException {
        final Idle shared = idle.getAndSet(null);
        if (shared != null) {
            if (System.nanoTime() - shared.since() < MAX_IDLE_NANOS) {
                try {
                    final String data = select(shared.connection(), worldName);
                    release(shared.connection());
                    return data;
                } catch (final SQLException e) {
                    closeQuietly(shared.connection());
                }
            } else {
                closeQuietly(shared.connection());
            }
        }
        final Connection connection = connect(null);
        final String data;
        try {
            data = select(connection, worldName);
        } catch (final SQLException e) {
            closeQuietly(connection);
            throw e;
        }
        release(connection);
        return data;
    }

    private static @Nullable String select(final Connection connection, final String worldName) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT data FROM uwg_regions WHERE world = ?")) {
            statement.setString(1, worldName);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * Keeps {@code connection} for the next startup load, or closes it once startup is over.
     */
    private void release(final Connection connection) {
        if (!starting || !idle.compareAndSet(null, new Idle(connection, System.nanoTime()))) {
            closeQuietly(connection);
        } else if (!starting) {
            closeIdle();
        }
    }

    private void closeIdle() {
        final Idle last = idle.getAndSet(null);
        if (last != null) {
            closeQuietly(last.connection());
        }
    }

    /**
     * Nothing is left to read or commit on a connection given up here, so a failure to close it
     * changes nothing.
     */
    private static void closeQuietly(final Connection connection) {
        try {
            connection.close();
        } catch (final SQLException _) {
        }
    }

    @Override
    public String location(final String worldName) {
        return "the database set under storage.sql (table uwg_regions, world '" + worldName + "')";
    }

    @Override
    public void startupDone() {
        starting = false;
        closeIdle();
    }

    @Override
    public void unload(final String worldName) {
        storedHashes.remove(worldName);
    }

    private static byte[] hash(final byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The most a statement carrying {@code data} can take up, with every character a driver may
     * escape counted twice and room for the statement itself.
     */
    private static long packetSize(final byte[] data) {
        long size = data.length + 2048L;
        for (final byte b : data) {
            if (b == '\n' || b == '\r' || b == '\\' || b == '\'' || b == '"' || b == 0 || b == 0x1A) {
                size++;
            }
        }
        return size;
    }

    /**
     * Says once per world what its size means on this server. Where uploads are off, that is from
     * half the limit on, while there is still time to raise it before saves fail. Where they are on,
     * saves go through, but backup tools write the row as one statement and hit the same limit.
     */
    private void warnIfLarge(final String worldName, final long size) {
        final long limit = packetLimit;
        if (size <= (uploadsAllowed ? limit : limit / 2) || !warnedWorlds.add(worldName)) {
            return;
        }
        LOG.warning("World '" + worldName + "' has " + megabytes(size) + " of region data and the database takes "
            + megabytes(limit) + " in one statement. " + (uploadsAllowed
            ? "It is saved as a file upload instead, but a backup of the database can only be restored with a"
            + " higher limit. "
            : size > limit ? "It cannot be saved. " : "It can no longer be saved once it grows past that. ")
            + advice(size));
    }

    private static String advice(final long size) {
        final long target = Math.min(1L << 30, Long.highestOneBit(size) << 2);
        return "Set max_allowed_packet=" + (target >> 20) + "M under [mysqld] in the database server's config and"
            + " restart it, or run SET GLOBAL max_allowed_packet=" + target + " until its next restart.";
    }

    private static String megabytes(final long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }

    /**
     * Stores a document too large for one statement, as the same row the upsert would write.
     *
     * <p>{@code LOAD DATA LOCAL} is the one statement whose data the server's packet limit does not
     * cover. Prepared statements that send a value in pieces, {@code CONCAT} and compression all stay
     * under it, and with strict mode off {@code CONCAT} cuts the value short without an error. A local
     * upload only warns about bad data too, so the row is read back and compared before the commit,
     * and the old one stays if it differs.
     *
     * <p>The separators are control characters the document cannot hold, as {@link RegionSerializer}
     * escapes them, so nothing in it needs escaping here.
     */
    private void upload(final String worldName, final String data, final byte[] bytes) throws SQLException, IOException {
        final Path directory = Files.createTempDirectory("uworldguard");
        final Path file = directory.resolve("regions");
        try {
            try (OutputStream out = Files.newOutputStream(file)) {
                out.write(worldName.getBytes(StandardCharsets.UTF_8));
                out.write(1);
                out.write(bytes);
                out.write(2);
            }
            try (Connection connection = connect(directory); Statement statement = connection.createStatement()) {
                replaceEarlierSave(connection, worldName);
                connection.setAutoCommit(false);
                try {
                    statement.execute("LOAD DATA LOCAL INFILE '"
                        + file.toString().replace('\\', '/').replace("'", "''")
                        + "' REPLACE INTO TABLE uwg_regions CHARACTER SET utf8mb4"
                        + " FIELDS TERMINATED BY 0x01 ESCAPED BY '' LINES TERMINATED BY 0x02 (world, data)");
                    if (!data.equals(select(connection, worldName))) {
                        throw new SQLException("The uploaded row did not read back as it was sent");
                    }
                    connection.commit();
                } catch (final SQLException e) {
                    try {
                        connection.rollback();
                    } catch (final SQLException failed) {
                        e.addSuppressed(failed);
                    }
                    throw e;
                }
            }
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
    }

    /**
     * Sends nothing when the document equals the last one read or written, so a row changed or deleted
     * from outside stays that way until this world is edited in game.
     */
    @Override
    public void saveIfChanged(final String worldName, final RegionManager manager) throws Exception {
        final String data = serializer.toYaml(manager);
        final byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        final byte[] hash = hash(bytes);
        if (!Arrays.equals(hash, storedHashes.get(worldName))) {
            write(worldName, data, bytes, hash);
        }
    }

    @Override
    public void save(final String worldName, final RegionManager manager) throws Exception {
        final String data = serializer.toYaml(manager);
        final byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
        write(worldName, data, bytes, hash(bytes));
    }

    /**
     * Writes the world's document, inserting the row if it is not there yet.
     *
     * <p>One statement rather than UPDATE-then-INSERT: split in two, two saves for the same world
     * that both found no row would both go on to insert one, and the second would fail on the
     * primary key. SQLite and Postgres take {@code ON CONFLICT}, MySQL and MariaDB take
     * {@code ON DUPLICATE KEY}, so the fallback below covers a backend that takes neither rather
     * than the race. A lost connection does not take it, as that would wait out the read timeout a
     * second time and report the second failure instead of the first.
     *
     * <p>A document larger than the server takes in one statement is uploaded as a file where the
     * server allows that. The limit is read again before each document it could matter to, since it can
     * be raised while the database runs and falls back when it restarts.
     *
     * @throws SQLException when the row was not written. It names a permission the login lacks, and for a
     *     world over the limit the size, the limit and the setting to raise
     */
    private void write(
        final String worldName, final String data, final byte[] bytes, final byte[] hash
    ) throws SQLException, IOException {
        storedHashes.remove(worldName);
        final long limit = saveLimitNanos(bytes.length);
        if (limit > 0) {
            sendWithin(limit, worldName, data, bytes);
        } else {
            send(worldName, data, bytes);
        }
        storedHashes.put(worldName, hash);
    }

    /**
     * How long a save may take before its connection is ended: the connect timeout, twice the read
     * timeout, since MySQL's driver waits it out a second time on an encrypted connection, and the time
     * the document takes at {@link #SLOWEST_BYTES_PER_SECOND}.
     *
     * @return 0 for no limit, on a backend without timeouts or when the read timeout is off
     */
    private long saveLimitNanos(final int bytes) {
        if (packetLimit == Long.MAX_VALUE) {
            return 0;
        }
        final Matcher own = SOCKET_TIMEOUT.matcher(url);
        final long silence = own.find() ? Long.parseLong(own.group(1)) : readTimeoutMillis;
        return silence == 0 ? 0 : TimeUnit.MILLISECONDS.toNanos(connectTimeoutMillis + 2 * silence)
            + TimeUnit.SECONDS.toNanos(bytes / SLOWEST_BYTES_PER_SECOND);
    }

    /**
     * Saves on a virtual thread and ends it when the time is up. The read timeout does not cover a
     * database that stops taking in what is sent, and closing the connection from another thread hangs
     * in MySQL's driver. Interrupting a virtual thread closes the socket it is blocked on.
     *
     * <p>Returns only once that thread has ended, so the caller's lock on the world still keeps two
     * saves of it apart. An interrupt of the caller ends the save too.
     */
    private void sendWithin(
        final long limit, final String worldName, final String data, final byte[] bytes
    ) throws SQLException, IOException {
        final FutureTask<@Nullable Void> task = new FutureTask<>(() -> {
            send(worldName, data, bytes);
            return null;
        });
        final RunningSave save = new RunningSave(System.nanoTime() + limit);
        runningSaves.add(save);
        final Thread thread = Thread.ofVirtual().name("uWorldGuard database save " + worldName).start(task);
        boolean late = false;
        boolean interrupted = false;
        while (thread.isAlive()) {
            try {
                if (!thread.join(LOOK_AT_SAVE) && System.nanoTime() - save.end >= 0) {
                    late = true;
                    thread.interrupt();
                }
            } catch (final InterruptedException _) {
                interrupted = true;
                thread.interrupt();
            }
        }
        runningSaves.remove(save);
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (task.state() == Future.State.FAILED) {
            throw failure(worldName, task.exceptionNow(), late);
        }
    }

    private static SQLException failure(final String worldName, final Throwable cause, final boolean late) {
        if (late) {
            return new SQLException("World '" + worldName + "' was not saved: the database stopped taking in its"
                + " regions, so the connection was ended", cause);
        }
        return cause instanceof final SQLException sql ? sql : new SQLException(cause);
    }

    private static final class RunningSave {
        volatile long end;

        RunningSave(final long end) {
            this.end = end;
        }
    }

    @Override
    public void stopping(final long seconds) {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        for (final RunningSave save : runningSaves) {
            if (end - save.end < 0) {
                save.end = end;
            }
        }
    }

    /**
     * Makes sure an earlier save of this world that never got an answer cannot still be carried out
     * after the coming one, then marks {@code connection} the same way for the next save.
     *
     * <p>What was sent can reach the database long after this side has given up, when a silent network
     * comes back, and an upload waiting there also keeps the row locked. Each save therefore holds a
     * named lock on its connection. While the database still counts the lock as held, that connection is
     * alive there and is killed, which a login may always do to its own. A name is never used twice, so
     * no other connection can be hit.
     *
     * <p>Clusters can refuse named locks, and saves then work without this.
     *
     * @throws SQLException when the earlier save is still there after a few seconds
     */
    private void replaceEarlierSave(final Connection connection, final String worldName) throws SQLException {
        final String earlier = unanswered.get(worldName);
        try (Statement statement = connection.createStatement()) {
            if (earlier != null) {
                endEarlierSave(statement, worldName, earlier);
                unanswered.remove(worldName);
            }
            final String mark = "uworldguard-" + UUID.randomUUID();
            try {
                statement.execute("DO GET_LOCK('" + mark + "', 0)");
            } catch (final SQLException _) {
                return;
            }
            unanswered.put(worldName, mark);
        }
    }

    private static void endEarlierSave(
        final Statement statement, final String worldName, final String mark
    ) throws SQLException {
        final SQLException failure = new SQLException("World '" + worldName + "' was not saved: an earlier save of it is"
            + " still being carried out in the database");
        for (int tries = 0; tries < 50; tries++) {
            final String holder;
            try (ResultSet rs = statement.executeQuery("SELECT IS_USED_LOCK('" + mark + "')")) {
                rs.next();
                holder = rs.getString(1);
            }
            if (holder == null) {
                return;
            }
            try {
                statement.execute("KILL " + holder);
            } catch (final SQLException e) {
                failure.addSuppressed(e);
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
        }
        throw failure;
    }

    private void send(final String worldName, final String data, final byte[] bytes) throws SQLException, IOException {
        final long size = packetSize(bytes);
        boolean large = false;
        try (Connection connection = connect(null)) {
            if (packetLimit != Long.MAX_VALUE && size > Math.min(packetLimit / 2, RECHECK_SIZE)) {
                try (Statement statement = connection.createStatement()) {
                    inspect(statement);
                }
                warnIfLarge(worldName, size);
            }
            large = size > packetLimit;
            if (large && uploadsAllowed) {
                upload(worldName, data, bytes);
            } else {
                if (packetLimit != Long.MAX_VALUE) {
                    replaceEarlierSave(connection, worldName);
                }
                upsert(connection, worldName, data);
            }
        } catch (final SQLException | IOException e) {
            final String missing = missingPermission(e);
            if (missing != null) {
                throw new SQLException("World '" + worldName + "' was not saved, and what was stored before is untouched:"
                    + " the user in storage.sql lacks " + missing + " on the table uwg_regions. Grant it SELECT, INSERT,"
                    + " UPDATE, DELETE, CREATE and ALTER there. The next save then goes through without a restart." + (large
                    ? " The world is too large for one statement, and the file upload used instead needs INSERT and"
                    + " DELETE. A higher limit does without the upload: " + advice(size) : ""), e);
            }
            if (!large) {
                throw e;
            }
            throw new SQLException("World '" + worldName + "' was not saved: its region data is " + megabytes(size)
                + " and the database takes " + megabytes(packetLimit) + " in one statement. " + advice(size), e);
        }
        unanswered.remove(worldName);
    }

    private void upsert(final Connection connection, final String worldName, final String data) throws SQLException {
        try (PreparedStatement upsert = connection.prepareStatement(upsertSql)) {
            upsert.setString(1, worldName);
            upsert.setString(2, data);
            upsert.executeUpdate();
        } catch (final SQLException e) {
            if (!isUnsupported(e)) {
                throw e;
            }
            saveInTransaction(connection, worldName, data);
        }
    }

    /**
     * The timeouts go in as connection properties, which MySQL and MariaDB both read in
     * milliseconds. {@code DriverManager.setLoginTimeout} would cover the first too, but it is
     * JVM-wide and would change every other plugin's connections. A URL that sets its own timeout is
     * left alone, and SQLite opens a file, so it gets none.
     *
     * @param uploads the one folder this connection may upload files from, or {@code null} for none.
     *     A server can ask a client that allows uploads for any file, so MySQL's driver is held to the
     *     folder. MariaDB's checks the request against the statement itself
     */
    private Connection connect(final @Nullable Path uploads) throws SQLException {
        final Properties info = new Properties();
        if (!user.isEmpty()) {
            info.setProperty("user", user);
            info.setProperty("password", password);
        }
        if (url.startsWith("jdbc:mysql:") || url.startsWith("jdbc:mariadb:")) {
            timeout(info, "connectTimeout", connectTimeoutMillis);
            timeout(info, "socketTimeout", readTimeoutMillis);
        }
        if (uploads != null) {
            if (url.startsWith("jdbc:mysql:")) {
                info.setProperty("allowLoadLocalInfileInPath", uploads.toString());
            } else {
                info.setProperty("allowLocalInfile", "true");
            }
        }
        return DriverManager.getConnection(url, info);
    }

    private void timeout(final Properties info, final String name, final long millis) {
        if (millis > 0 && !url.contains(name)) {
            info.setProperty(name, Long.toString(Math.min(millis, Integer.MAX_VALUE)));
        }
    }

    /**
     * Closes the startup connection if the server never got past startup, then drops the drivers this
     * plugin supplied out of {@link DriverManager}'s JVM-global registry. A JDBC driver registers
     * itself the first time it is asked for a connection, and that registration outlives the plugin,
     * holding the driver class, and through it the classloader and every static in it, alive for as
     * long as the server runs.
     */
    @Override
    public void close() {
        startupDone();
        final Enumeration<Driver> drivers = DriverManager.getDrivers();
        while (drivers.hasMoreElements()) {
            final Driver driver = drivers.nextElement();
            if (!loadedByThisPlugin(driver.getClass())) {
                continue;
            }
            try {
                DriverManager.deregisterDriver(driver);
            } catch (final SQLException e) {
                Bukkit.getLogger().log(Level.WARNING,
                    "Failed to deregister JDBC driver " + driver.getClass().getName(), e);
            }
        }
    }
}

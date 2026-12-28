package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import org.bukkit.Bukkit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;

/**
 * JDBC-backed store: one row per world holding the same YAML document {@link YamlRegionStore}
 * writes to disk, so the two backends are interchangeable. Disabled by default; intended for
 * SQLite (the driver is loaded at boot) but works with any JDBC URL whose driver is present.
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
        final Connection connection = connect();
        try (Statement statement = connection.createStatement()) {
            final boolean mysql = isMySql(connection);
            this.upsertSql = mysql
                ? "INSERT INTO uwg_regions (world, data) VALUES (?, ?)"
                + " ON DUPLICATE KEY UPDATE data = VALUES(data)"
                : "INSERT INTO uwg_regions (world, data) VALUES (?, ?)"
                + " ON CONFLICT(world) DO UPDATE SET data = excluded.data";
            if (!mysql || !hasWideColumn(statement)) {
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
     * it and saving is disabled for that world. Tables created before this are widened in place,
     * which keeps every row. They also take {@code ON DUPLICATE KEY} rather than {@code ON CONFLICT}.
     */
    private static boolean isMySql(final Connection connection) throws SQLException {
        final String product = connection.getMetaData().getDatabaseProductName();
        return "MySQL".equalsIgnoreCase(product) || "MariaDB".equalsIgnoreCase(product);
    }

    /**
     * Whether the table exists with the column the CREATE and ALTER would leave behind, answered in
     * the one round trip that replaces their two.
     */
    private static boolean hasWideColumn(final Statement statement) throws SQLException {
        try (ResultSet rs = statement.executeQuery("SELECT 1 FROM information_schema.columns"
            + " WHERE table_schema = DATABASE() AND table_name = 'uwg_regions' AND column_name = 'data'"
            + " AND data_type = 'longtext' AND character_set_name = 'utf8mb4' AND is_nullable = 'NO'")) {
            return rs.next();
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
            storedHashes.put(worldName, hash(serializer.toYaml(manager)));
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
        final Connection connection = connect();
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
    public void startupDone() {
        starting = false;
        closeIdle();
    }

    @Override
    public void unload(final String worldName) {
        storedHashes.remove(worldName);
    }

    private static byte[] hash(final String data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Sends nothing when the document equals the last one read or written, so a row changed or deleted
     * from outside stays that way until this world is edited in game.
     */
    @Override
    public void saveIfChanged(final String worldName, final RegionManager manager) throws Exception {
        final String data = serializer.toYaml(manager);
        final byte[] hash = hash(data);
        if (!Arrays.equals(hash, storedHashes.get(worldName))) {
            write(worldName, data, hash);
        }
    }

    @Override
    public void save(final String worldName, final RegionManager manager) throws Exception {
        final String data = serializer.toYaml(manager);
        write(worldName, data, hash(data));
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
     */
    private void write(final String worldName, final String data, final byte[] hash) throws SQLException {
        storedHashes.remove(worldName);
        try (Connection connection = connect()) {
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
        storedHashes.put(worldName, hash);
    }

    /**
     * The timeouts go in as connection properties, which MySQL and MariaDB both read in
     * milliseconds. {@code DriverManager.setLoginTimeout} would cover the first too, but it is
     * JVM-wide and would change every other plugin's connections. A URL that sets its own timeout is
     * left alone, and SQLite opens a file, so it gets none.
     */
    private Connection connect() throws SQLException {
        final Properties info = new Properties();
        if (!user.isEmpty()) {
            info.setProperty("user", user);
            info.setProperty("password", password);
        }
        if (url.startsWith("jdbc:mysql:") || url.startsWith("jdbc:mariadb:")) {
            timeout(info, "connectTimeout", connectTimeoutMillis);
            timeout(info, "socketTimeout", readTimeoutMillis);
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

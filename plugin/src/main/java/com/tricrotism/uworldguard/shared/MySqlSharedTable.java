package com.tricrotism.uworldguard.shared;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * {@link SharedTable} on MySQL or MariaDB, over one connection that is opened again after a failure.
 *
 * <p>The revision comes from one row per group. Raising it locks that row until the write is committed,
 * so revisions become visible in order. A column that counts by itself hands its numbers out before the
 * commit, and a server asking in between would skip the slower write for good.
 */
@NullMarked
final class MySqlSharedTable implements SharedTable {

    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
    private static final int READ_TIMEOUT_MILLIS = 10_000;
    private static final int VALID_SECONDS = 2;

    private final String url;
    private final String user;
    private final String password;
    private final String group;
    private @Nullable Connection open;
    private boolean prepared;

    MySqlSharedTable(final String url, final String user, final String password, final String group) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.group = group;
    }

    private interface Call<T> {
        T on(Connection connection) throws SQLException;
    }

    private <T> T run(final Call<T> call) throws SQLException {
        try {
            return call.on(connection());
        } catch (final SQLException e) {
            close();
            throw e;
        }
    }

    private Connection connection() throws SQLException {
        final Connection current = open;
        if (current != null && current.isValid(VALID_SECONDS)) {
            return current;
        }
        close();
        final Properties info = new Properties();
        if (!user.isEmpty()) {
            info.setProperty("user", user);
            info.setProperty("password", password);
        }
        timeout(info, "connectTimeout", CONNECT_TIMEOUT_MILLIS);
        timeout(info, "socketTimeout", READ_TIMEOUT_MILLIS);
        final Connection fresh = DriverManager.getConnection(url, info);
        open = fresh;
        if (!prepared) {
            prepare(fresh);
            prepared = true;
        }
        return fresh;
    }

    private void timeout(final Properties info, final String name, final int millis) {
        if (!url.contains(name)) {
            info.setProperty(name, Integer.toString(millis));
        }
    }

    private void prepare(final Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS uwg_shared_groups (name VARCHAR(64) CHARACTER SET utf8mb4"
                + " COLLATE utf8mb4_bin NOT NULL PRIMARY KEY, revision BIGINT NOT NULL) ENGINE=InnoDB");
            statement.execute("CREATE TABLE IF NOT EXISTS uwg_shared_regions (group_name VARCHAR(64) NOT NULL,"
                + " world VARCHAR(191) NOT NULL, id VARCHAR(191) NOT NULL, origin BIGINT NOT NULL, revision BIGINT NOT NULL,"
                + " state VARCHAR(16) NOT NULL, parent VARCHAR(191) NULL, data LONGTEXT NOT NULL,"
                + " PRIMARY KEY (group_name, world, id), KEY by_revision (group_name, revision))"
                + " ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
        }
        try (PreparedStatement counter = connection.prepareStatement(
            "INSERT IGNORE INTO uwg_shared_groups (name, revision) VALUES (?, 0)")) {
            counter.setString(1, group);
            counter.executeUpdate();
        }
    }

    @Override
    public List<Row> since(final long revision) throws SQLException {
        return run(connection -> {
            final List<Row> rows = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement("SELECT world, id, origin, revision, state, parent, data"
                + " FROM uwg_shared_regions WHERE group_name = ? AND revision > ? ORDER BY revision")) {
                select.setString(1, group);
                select.setLong(2, revision);
                try (ResultSet found = select.executeQuery()) {
                    while (found.next()) {
                        rows.add(new Row(found.getString(1), found.getString(2), found.getLong(3), found.getLong(4),
                            State.valueOf(found.getString(5)), found.getString(6), found.getString(7)));
                    }
                }
            }
            return rows;
        });
    }

    @Override
    public long write(
        final String world, final String id, final long origin, final State state, final @Nullable String parent, final String data
    ) throws SQLException {
        return run(connection -> inTransaction(connection, revision -> {
            try (PreparedStatement update = connection.prepareStatement("UPDATE uwg_shared_regions SET revision = ?, state = ?,"
                + " parent = ?, data = ? WHERE group_name = ? AND world = ? AND id = ? AND origin = ? AND state = 'SHARED'")) {
                update.setLong(1, revision);
                update.setString(2, state.name());
                update.setString(3, parent);
                update.setString(4, data);
                update.setString(5, group);
                update.setString(6, world);
                update.setString(7, id);
                update.setLong(8, origin);
                return update.executeUpdate() > 0;
            }
        }));
    }

    @Override
    public long create(final String world, final String id, final @Nullable String parent, final String data) throws SQLException {
        return run(connection -> inTransaction(connection, revision -> !isShared(connection, world, id)
            && begin(connection, world, id, revision, parent, data)));
    }

    private interface Step {
        /**
         * @return whether to keep what was done
         */
        boolean at(long revision) throws SQLException;
    }

    private long inTransaction(final Connection connection, final Step step) throws SQLException {
        connection.setAutoCommit(false);
        try {
            final long revision = nextRevision(connection);
            final boolean keep = step.at(revision);
            if (keep) {
                connection.commit();
            } else {
                connection.rollback();
            }
            connection.setAutoCommit(true);
            return keep ? revision : -1;
        } catch (final SQLException e) {
            try {
                connection.rollback();
            } catch (final SQLException again) {
                e.addSuppressed(again);
            }
            throw e;
        }
    }

    private long nextRevision(final Connection connection) throws SQLException {
        try (PreparedStatement raise = connection.prepareStatement(
            "UPDATE uwg_shared_groups SET revision = revision + 1 WHERE name = ?")) {
            raise.setString(1, group);
            if (raise.executeUpdate() == 0) {
                prepared = false;
                throw new SQLException("the group is missing in the table uwg_shared_groups");
            }
        }
        try (PreparedStatement read = connection.prepareStatement("SELECT revision FROM uwg_shared_groups WHERE name = ?")) {
            read.setString(1, group);
            try (ResultSet found = read.executeQuery()) {
                found.next();
                return found.getLong(1);
            }
        }
    }

    private boolean isShared(final Connection connection, final String world, final String id) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
            "SELECT state FROM uwg_shared_regions WHERE group_name = ? AND world = ? AND id = ?")) {
            select.setString(1, group);
            select.setString(2, world);
            select.setString(3, id);
            try (ResultSet found = select.executeQuery()) {
                return found.next() && State.valueOf(found.getString(1)) == State.SHARED;
            }
        }
    }

    private boolean begin(
        final Connection connection, final String world, final String id, final long revision,
        final @Nullable String parent, final String data
    ) throws SQLException {
        try (PreparedStatement replace = connection.prepareStatement("REPLACE INTO uwg_shared_regions"
            + " (group_name, world, id, origin, revision, state, parent, data) VALUES (?, ?, ?, ?, ?, 'SHARED', ?, ?)")) {
            replace.setString(1, group);
            replace.setString(2, world);
            replace.setString(3, id);
            replace.setLong(4, revision);
            replace.setLong(5, revision);
            replace.setString(6, parent);
            replace.setString(7, data);
            replace.executeUpdate();
            return true;
        }
    }

    @Override
    public void close() {
        final Connection current = open;
        open = null;
        if (current != null) {
            try {
                current.close();
            } catch (final SQLException _) {
                return;
            }
        }
    }
}

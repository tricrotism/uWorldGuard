package com.tricrotism.uworldguard.storage;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * A JDBC driver holding {@code uwg_regions} in memory, able to fail the next statement of a kind.
 */
final class FakeDatabase implements Driver, AutoCloseable {

    enum Fault {
        /** The statement never reached the server. */
        LOST,
        /** The server applied the statement and the reply was lost. */
        UNCONFIRMED,
        /** The server does not know the statement. */
        UNSUPPORTED
    }

    final String url;
    final Map<String, String> rows = new ConcurrentHashMap<>();
    final List<String> statements = new CopyOnWriteArrayList<>();
    final List<Properties> connects = new CopyOnWriteArrayList<>();
    final Set<Connection> open = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    volatile boolean wideColumn = true;
    private final Map<String, Fault> faults = new ConcurrentHashMap<>();

    FakeDatabase() throws SQLException {
        this("jdbc:mysql:");
    }

    FakeDatabase(final String scheme) throws SQLException {
        url = scheme + "//fake-" + UUID.randomUUID();
        DriverManager.registerDriver(this);
    }

    /**
     * Fails the next statement starting with {@code verb}.
     */
    void fail(final String verb, final Fault fault) {
        faults.put(verb, fault);
    }

    long count(final String verb) {
        return statements.stream().filter(sql -> sql.startsWith(verb)).count();
    }

    @Override
    public void close() throws SQLException {
        DriverManager.deregisterDriver(this);
    }

    @Override
    public @Nullable Connection connect(final String target, final Properties info) {
        if (!acceptsURL(target)) {
            return null;
        }
        connects.add((Properties) info.clone());
        final Connection[] self = new Connection[1];
        self[0] = proxy(Connection.class, (_, method, args) -> switch (method.getName()) {
            case "getMetaData" -> proxy(DatabaseMetaData.class, (_, _, _) -> "MariaDB");
            case "createStatement" -> statement(null);
            case "prepareStatement" -> statement((String) args[0]);
            case "getAutoCommit" -> true;
            case "close" -> {
                open.remove(self[0]);
                yield null;
            }
            default -> null;
        });
        open.add(self[0]);
        return self[0];
    }

    private Statement statement(final @Nullable String prepared) {
        final String[] values = new String[3];
        return proxy(PreparedStatement.class, (_, method, args) -> switch (method.getName()) {
            case "setString" -> {
                values[(int) args[0]] = (String) args[1];
                yield null;
            }
            case "execute", "executeQuery", "executeUpdate" -> run(args == null ? prepared : (String) args[0], values);
            default -> null;
        });
    }

    private @Nullable Object run(final String sql, final String[] values) throws SQLException {
        final String verb = sql.substring(0, sql.indexOf(' '));
        statements.add(sql);
        final Fault fault = faults.remove(verb);
        if (fault == Fault.LOST) {
            throw new SQLNonTransientConnectionException("connection lost", "08S01");
        }
        if (fault == Fault.UNSUPPORTED) {
            throw new SQLSyntaxErrorException("unknown syntax", "42000");
        }
        final Object result = switch (verb) {
            case "SELECT" -> {
                final String value = sql.contains("information_schema")
                    ? wideColumn ? "1" : null
                    : rows.get(values[1]);
                yield proxy(ResultSet.class, (_, method, _) -> switch (method.getName()) {
                    case "next" -> value != null;
                    case "getString" -> value;
                    default -> null;
                });
            }
            case "INSERT" -> {
                rows.put(values[1], values[2]);
                yield 1;
            }
            case "UPDATE" -> rows.replace(values[2], values[1]) == null ? 0 : 1;
            case "ALTER" -> {
                wideColumn = true;
                yield false;
            }
            default -> false;
        };
        if (fault == Fault.UNCONFIRMED) {
            throw new SQLNonTransientConnectionException("no reply", "08S01");
        }
        return result;
    }

    private static <T> T proxy(final Class<T> type, final InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(FakeDatabase.class.getClassLoader(), new Class<?>[]{type},
            (self, method, args) -> switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == args[0];
                case "toString" -> type.getSimpleName();
                default -> handler.invoke(self, method, args);
            }));
    }

    @Override
    public boolean acceptsURL(final String target) {
        return target.startsWith(url);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(final String target, final Properties info) {
        return new DriverPropertyInfo[0];
    }

    @Override
    public int getMajorVersion() {
        return 1;
    }

    @Override
    public int getMinorVersion() {
        return 0;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() {
        return Logger.getLogger("fake");
    }
}

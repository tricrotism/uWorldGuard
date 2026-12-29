package com.tricrotism.uworldguard.storage;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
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
        UNSUPPORTED,
        /** The server stores half of an uploaded value and reports success. */
        CUT_SHORT,
        /** The server stops reading, so the statement only ends when its thread is interrupted. */
        STUCK,
        /** No reply comes, and the statement reaches the server at {@link #arriveLate}. */
        LATE
    }

    /**
     * A statement still on its way, on a connection the server believes to be open.
     */
    private record Late(int connection, Runnable statement) {}

    private final List<Late> late = new CopyOnWriteArrayList<>();
    private final Map<String, Integer> locks = new ConcurrentHashMap<>();
    private final AtomicInteger connectionIds = new AtomicInteger();
    private final AtomicInteger writing = new AtomicInteger();
    final AtomicInteger mostWritingAtOnce = new AtomicInteger();
    /**
     * Whether the server refuses named locks, as some clusters do.
     */
    volatile boolean noLocks;

    void arriveLate() {
        late.forEach(each -> each.statement().run());
        late.clear();
    }

    final String url;
    final Map<String, String> rows = new ConcurrentHashMap<>();
    final List<String> statements = new CopyOnWriteArrayList<>();
    final List<Properties> connects = new CopyOnWriteArrayList<>();
    final Set<Connection> open = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    volatile boolean wideColumn = true;
    volatile long packetLimit = 16 << 20;
    volatile boolean uploads = true;
    /**
     * Thrown for every connection while set, after {@link #connectMillis}.
     */
    volatile @Nullable SQLException down;
    volatile long connectMillis;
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

    /**
     * The permissions the login lacks.
     */
    final Set<String> denied = ConcurrentHashMap.newKeySet();
    private static final Map<String, List<String>> NEEDED = Map.of(
        "INSERT", List.of("INSERT", "UPDATE"), "UPDATE", List.of("UPDATE"), "LOAD", List.of("INSERT", "DELETE"));

    private void checkPermissions(final String verb) throws SQLException {
        for (final String permission : NEEDED.getOrDefault(verb, List.of())) {
            if (denied.contains(permission)) {
                throw new SQLSyntaxErrorException("(conn=4) " + permission
                    + " command denied to user 'regions'@'10.0.0.7' for table 'uwg_regions'", "42000", 1142);
            }
        }
    }

    long count(final String verb) {
        return statements.stream().filter(sql -> sql.startsWith(verb)).count();
    }

    @Override
    public void close() throws SQLException {
        DriverManager.deregisterDriver(this);
    }

    @Override
    public @Nullable Connection connect(final String target, final Properties info) throws SQLException {
        if (!acceptsURL(target)) {
            return null;
        }
        connects.add((Properties) info.clone());
        final SQLException refusal = down;
        if (refusal != null) {
            try {
                Thread.sleep(connectMillis);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw refusal;
        }
        final Connection[] self = new Connection[1];
        final Map<String, String> uncommitted = new HashMap<>();
        final int id = connectionIds.incrementAndGet();
        self[0] = proxy(Connection.class, (_, method, args) -> switch (method.getName()) {
            case "getMetaData" -> proxy(DatabaseMetaData.class, (_, _, _) -> "MariaDB");
            case "createStatement" -> statement(null, uncommitted, id);
            case "prepareStatement" -> statement((String) args[0], uncommitted, id);
            case "getAutoCommit" -> true;
            case "commit" -> {
                rows.putAll(uncommitted);
                uncommitted.clear();
                yield null;
            }
            case "rollback" -> {
                uncommitted.clear();
                yield null;
            }
            case "close" -> {
                open.remove(self[0]);
                if (late.stream().noneMatch(each -> each.connection() == id)) {
                    locks.values().removeIf(holder -> holder == id);
                }
                yield null;
            }
            default -> null;
        });
        open.add(self[0]);
        return self[0];
    }

    private Statement statement(
        final @Nullable String prepared, final Map<String, String> uncommitted, final int connection
    ) {
        final String[] values = new String[3];
        return proxy(PreparedStatement.class, (_, method, args) -> switch (method.getName()) {
            case "setString" -> {
                values[(int) args[0]] = (String) args[1];
                yield null;
            }
            case "execute", "executeQuery", "executeUpdate" ->
                run(args == null ? prepared : (String) args[0], values, uncommitted, connection);
            default -> null;
        });
    }

    private void stopReading() throws SQLException {
        mostWritingAtOnce.accumulateAndGet(writing.incrementAndGet(), Math::max);
        try {
            new CountDownLatch(1).await();
        } catch (final InterruptedException e) {
            throw new SQLNonTransientConnectionException("closed by interrupt", "08S01", e);
        } finally {
            writing.decrementAndGet();
        }
    }

    /**
     * A longer reply comes in parts of this size, and MySQL's driver refuses a part larger than the
     * server's limit.
     */
    private static final int LARGEST_PACKET = (1 << 24) - 1;

    private @Nullable Object run(
        final String sql, final String[] values, final Map<String, String> uncommitted, final int connection
    ) throws SQLException, IOException {
        final String verb = sql.substring(0, sql.indexOf(' '));
        statements.add(sql);
        final Fault fault = faults.remove(verb);
        if (fault == Fault.STUCK) {
            stopReading();
        }
        if (fault == Fault.LATE) {
            late.add(new Late(connection, () -> rows.put(values[1], values[2])));
            throw new SQLNonTransientConnectionException("no reply", "08S01");
        }
        if (fault == Fault.LOST) {
            throw new SQLNonTransientConnectionException("connection lost", "08S01");
        }
        checkPermissions(verb);
        if (fault == Fault.UNSUPPORTED) {
            throw new SQLSyntaxErrorException("unknown syntax", "42000");
        }
        final Object result = switch (verb) {
            case "DO" -> {
                if (noLocks) {
                    throw new SQLException("named locks are not supported here", "HY000", 1105);
                }
                locks.put(sql.split("'")[1], connection);
                yield false;
            }
            case "KILL" -> {
                final int target = Integer.parseInt(sql.substring(5));
                late.removeIf(each -> each.connection() == target);
                locks.values().removeIf(holder -> holder == target);
                yield false;
            }
            case "SELECT" -> {
                if (sql.contains("IS_USED_LOCK")) {
                    final Integer holder = locks.get(sql.split("'")[1]);
                    yield proxy(ResultSet.class, (_, method, _) -> switch (method.getName()) {
                        case "next" -> true;
                        case "getString" -> holder == null ? null : holder.toString();
                        default -> null;
                    });
                }
                final boolean settings = sql.contains("@@");
                final String value = settings ? null : uncommitted.getOrDefault(values[1], rows.get(values[1]));
                if (value != null && Math.min(value.length(), LARGEST_PACKET) > packetLimit) {
                    throw new SQLException("Packet for query is too large", "S1000");
                }
                yield proxy(ResultSet.class, (_, method, args) -> switch (method.getName()) {
                    case "next" -> settings || value != null;
                    case "getString" -> value;
                    case "getLong" -> packetLimit;
                    case "getInt" -> (args[0].equals(2) ? uploads : wideColumn) ? 1 : 0;
                    default -> null;
                });
            }
            case "INSERT" -> {
                if (values[2].length() > packetLimit) {
                    throw new SQLException("Packet for query is too large", "S1000");
                }
                rows.put(values[1], values[2]);
                yield 1;
            }
            case "LOAD" -> {
                final String[] line = Files.readString(Path.of(sql.split("'")[1])).split("[\u0001\u0002]");
                uncommitted.put(line[0], fault == Fault.CUT_SHORT ? line[1].substring(line[1].length() / 2) : line[1]);
                yield false;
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

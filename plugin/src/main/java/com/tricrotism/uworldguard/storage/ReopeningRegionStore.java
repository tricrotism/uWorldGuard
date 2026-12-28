package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.SpatialIndex;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.sql.SQLException;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * A store that may not open, such as a database that is down when the server starts. Until it opens
 * every load fails, which leaves every world locked and tried again by the container, so the plugin can
 * start without the database and never runs a world without its regions.
 *
 * <p>Opening is tried when a world is loaded, once for all the worlds that ask around the same time. An
 * unreachable database costs its connect timeout per try, and paying that per world held up the start.
 */
@NullMarked
public final class ReopeningRegionStore implements RegionStore {

    /**
     * How long a failed try answers for other worlds. Shorter than the first pause between a world's own
     * tries, so it never answers for the same world twice.
     */
    private static final long SHARED_NANOS = TimeUnit.SECONDS.toNanos(5);

    /**
     * @param requests {@link #requests} when the try began
     */
    private record Failure(String reason, long at, int requests) {}

    private final Callable<RegionStore> opener;
    private final Logger log;
    private final LongSupplier nanos;
    private final Object openLock = new Object();
    private volatile @Nullable RegionStore opened;
    /**
     * Guarded by {@link #openLock}.
     */
    private @Nullable Failure failure;
    private boolean told;
    /**
     * Raised by {@link #retryNow}, so a failure from before the request does not answer it.
     */
    private volatile int requests;
    private volatile boolean starting = true;
    private volatile boolean closed;

    /**
     * @param opener opens the real store, or throws
     */
    public ReopeningRegionStore(final Callable<RegionStore> opener, final Logger log) {
        this(opener, log, System::nanoTime);
    }

    ReopeningRegionStore(final Callable<RegionStore> opener, final Logger log, final LongSupplier nanos) {
        this.opener = opener;
        this.log = log;
        this.nanos = nanos;
    }

    private RegionStore store() throws IOException {
        final RegionStore current = opened;
        if (current != null) {
            return current;
        }
        synchronized (openLock) {
            final RegionStore raced = opened;
            if (raced != null) {
                return raced;
            }
            final Failure last = failure;
            if (last != null && last.requests() == requests
                && (starting || nanos.getAsLong() - last.at() < SHARED_NANOS)) {
                throw new IOException(last.reason());
            }
            return open();
        }
    }

    /**
     * Called holding {@link #openLock}. The cause is left out of what is thrown and logged, as drivers
     * put the address, and with it sometimes the password, into their messages.
     */
    private RegionStore open() throws IOException {
        final int asked = requests;
        final RegionStore store;
        try {
            store = opener.call();
        } catch (final Exception | Error e) {
            final String reason = explain(e);
            failure = new Failure(reason, nanos.getAsLong(), asked);
            tell(reason);
            throw new IOException(reason);
        }
        opened = store;
        if (closed) {
            store.close();
            throw new IOException("the server is stopping");
        }
        if (!starting) {
            store.startupDone();
        }
        if (told) {
            log.info("The region database is open. The worlds unlock as their regions load.");
        }
        return store;
    }

    private void tell(final String reason) {
        if (told) {
            log.severe("Every world is still LOCKED: " + reason + ".");
            return;
        }
        told = true;
        log.severe("Every world is LOCKED, because the region database cannot be opened: " + reason + ". Until it"
            + " opens, nobody can build, break, open containers, use blocks or fight, except staff with /uwg bypass"
            + " on. Nothing is saved, so the stored regions stay as they are. What to do: start the database or"
            + " correct storage.sql in config.yml. A running database is found again by itself within 5 minutes, or"
            + " at once with /uwg reload. A change to storage.sql needs a restart.");
    }

    /**
     * What went wrong, in words of its own rather than the driver's.
     */
    static String explain(final Throwable failure) {
        if (!(failure instanceof final SQLException sql)) {
            return "opening it failed with " + failure.getClass().getSimpleName();
        }
        final String state = sql.getSQLState() == null ? "" : sql.getSQLState();
        if (sql.getMessage() != null && sql.getMessage().startsWith("No suitable driver")) {
            return "there is no database driver for the address in storage.sql.url, so it is probably misspelled";
        }
        if (state.startsWith("28")) {
            return "the database refused the user name or password in storage.sql";
        }
        if (sql.getErrorCode() == UNKNOWN_DATABASE) {
            return "the database named in storage.sql.url does not exist on that server";
        }
        if (state.startsWith("08")) {
            return "the database does not answer at the address in storage.sql.url";
        }
        return "it answered with an error (" + failure.getClass().getSimpleName() + ", state "
            + (state.isEmpty() ? "none" : state) + ", code " + sql.getErrorCode() + ")";
    }

    /**
     * MySQL's and MariaDB's error for a database that does not exist.
     */
    private static final int UNKNOWN_DATABASE = 1049;

    @Override
    public void load(final String worldName, final RegionManager manager) throws Exception {
        store().load(worldName, manager);
    }

    @Override
    public void save(final String worldName, final RegionManager manager) throws Exception {
        store().save(worldName, manager);
    }

    @Override
    public String location(final String worldName) {
        final RegionStore current = opened;
        return current != null ? current.location(worldName) : "the database set under storage.sql";
    }

    @Override
    public boolean isDown() {
        return opened == null;
    }

    @Override
    public void retryNow() {
        synchronized (this) {
            requests = requests + 1;
        }
    }

    @Override
    public @Nullable SpatialIndex index(final String worldName, final RegionManager manager) {
        final RegionStore current = opened;
        return current == null ? null : current.index(worldName, manager);
    }

    @Override
    public void unload(final String worldName) {
        final RegionStore current = opened;
        if (current != null) {
            current.unload(worldName);
        }
    }

    @Override
    public void startupDone() {
        starting = false;
        final RegionStore current = opened;
        if (current != null) {
            current.startupDone();
        }
    }

    /**
     * Does not wait for a try that is still running, which closes what it opened by itself.
     */
    @Override
    public void close() {
        closed = true;
        final RegionStore current = opened;
        if (current != null) {
            current.close();
        }
    }
}

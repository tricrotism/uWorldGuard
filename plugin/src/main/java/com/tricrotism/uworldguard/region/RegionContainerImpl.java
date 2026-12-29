package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.event.RegionsLoadedEvent;
import com.tricrotism.uworldguard.event.RegionsUnloadedEvent;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.storage.RegionStore.Stamp;
import com.tricrotism.uworldguard.util.VerboseLogging;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.logging.Level;

/**
 * Default {@link RegionContainer}. Holds one {@link RegionManager} per loaded world and
 * persists through a {@link RegionStore}. Loading/saving runs on the async scheduler so
 * file or database I/O never blocks a region thread; the managers themselves are
 * concurrent, so queries are safe while a load is still populating them.
 *
 * <p>No world is ever answered for as if it had no regions when in fact they are not there. Every
 * world starts out with a locked manager ({@link RegionManager#isLocked()}), and only a load that went
 * through completely replaces it. Whatever goes wrong, an {@link OutOfMemoryError} included, leaves the
 * lock in place, and a locked world is never saved.
 */
@NullMarked
public final class RegionContainerImpl implements RegionContainer {

    /**
     * A loaded world's regions together with the name they persist under. The name is held rather
     * than resolved: the autosave runs on the async scheduler, and {@code Bukkit.getWorld(uid)} walks
     * the server's world map, which is not concurrent. A world loading or unloading mid-sweep could
     * take the save down with a {@code ConcurrentModificationException}. The world is held so
     * {@link #get} can find it by reference. Nothing calls into it off its thread.
     *
     * @param lock why the manager is only a stand-in, or {@code null} once the regions have loaded
     */
    private record Loaded(World world, String name, RegionManager manager, @Nullable Lock lock) {}

    /**
     * A world waiting for its regions. The fields below the first two are guarded by this. It does not
     * hold the world, since a load can wait for a failing save long after the world was unloaded.
     */
    private static final class Lock {
        final UUID uid;
        final String name;
        boolean loading;
        boolean loadAgain;
        int loads;
        int failures;
        boolean announced;
        /**
         * Why the world is locked, once there is something to tell the staff.
         */
        @Nullable LockedWorld problem;
        int asked;
        /**
         * The file as the last load found it.
         */
        @Nullable Stamp tried;
        /**
         * The file as {@link RepairWatch} last allowed a load of it.
         */
        @Nullable Stamp allowed;
        /**
         * Admins who asked for a load and wait for its outcome.
         */
        final List<BiConsumer<String, @Nullable String>> waiting = new ArrayList<>();

        Lock(final World world) {
            this.uid = world.getUID();
            this.name = world.getName();
        }
    }

    /**
     * A world that stays locked, for the staff who can do something about it.
     *
     * @param reason why, on one line
     * @param remedy what to do
     * @param asked  how many loads an admin asked for have failed so far
     */
    public record LockedWorld(String name, String reason, String remedy, int asked) {

        /**
         * Whether somebody who was told {@code before} needs no word about this. Another reason alone is
         * none, since a database driver puts numbers into it that change with every try.
         */
        public boolean isNoNewsAfter(final LockedWorld before) {
            return name.equals(before.name) && remedy.equals(before.remedy) && asked == before.asked;
        }
    }

    /**
     * Seconds until a failed load is tried again, by how often it has failed. The last one repeats.
     */
    private static final long[] RETRY_SECONDS = {10, 30, 60, 120, 300};
    /**
     * How long a load may take before the console says why its world is locked.
     */
    private static final long SLOW_LOAD_SECONDS = 10;

    private final Plugin plugin;
    private final RegionStore store;
    private final Map<UUID, Loaded> loaded = new ConcurrentHashMap<>();
    /**
     * The managers in {@link #loaded}, republished whenever that map changes. {@link #anyRegionUses}
     * runs on hot event paths — hopper transfers, entity spawns, item use — and iterating the map
     * there allocates an iterator per call for a walk over two or three worlds. Reading a snapshot
     * array allocates nothing.
     */
    private volatile RegionManager[] managers = new RegionManager[0];
    /**
     * {@link #loaded} again as world, manager, world, manager, for {@link #get} to scan by reference.
     * Every query resolves its world first, and comparing a handful of references is cheaper than
     * hashing a UUID. Flat pairs rather than records so the scan never dereferences an entry, and one
     * array so a reader cannot pair a world with another snapshot's manager.
     */
    private volatile Object[] byWorld = new Object[0];
    /**
     * Answers for a world that is not in {@link #loaded} at all: one that is still being created, is
     * already unloaded, or never announced itself with a {@code WorldLoadEvent}.
     */
    private final RegionManager unlisted = RegionManager.uwgLocked("This world");
    private final AtomicBoolean lookingForUnlisted = new AtomicBoolean();
    /**
     * Held across each change to {@link #loaded} and the republish after it. The async load and the
     * global-thread unload otherwise interleave, and an unload landing between a load's check and its
     * put let a manager for a gone world be published.
     */
    private final Object publishLock = new Object();
    /**
     * Registered only while some world is locked, so it costs nothing the rest of the time. Guarded by
     * {@link #publishLock}, as is the flag.
     */
    private @Nullable Listener lockedWorldListener;
    private boolean lockedWorldListening;
    /**
     * Monitors guarding store access, one per world name. Three writers can reach the same
     * world's document — the autosave, the shutdown save, and a world unload — and the YAML backend
     * stages every write through one fixed temp path per world, so two overlapping saves interleave
     * their writes and the first move promotes a torn document over the live file. That file then
     * fails to parse at next boot, which locks the world. Same shape as
     * {@code MessageService}'s messages.yml lock.
     *
     * <p>Reads take it too. A world unloaded and loaded again — {@code /mv unload} then
     * {@code /mv load}, or a per-match world being recycled — queues the unload's save and the load's
     * read on the async scheduler with no ordering between them, and a read that wins that race
     * returns the document as it stood before the unload. Every edit since the last autosave is then
     * silently back, and the next autosave writes the reverted state over the good one.
     *
     * <p>No two worlds share one. A database that stops reading can hold a save, and its lock, until
     * the server restarts, and a world sharing that lock could then never load. An entry lasts while
     * somebody holds or waits for it, which {@link #withStoreLock} counts inside the map's own atomic
     * calls, so it is never removed under a waiter.
     */
    private final Map<String, StoreLock> storeLocks = new ConcurrentHashMap<>();

    private static final class StoreLock {
        int users;
    }

    private interface StoreCall {
        void run() throws Exception;
    }

    /**
     * Each unloaded world's save, by name, until it has gone through. A load of the same name waits for
     * it, and the shutdown takes over whatever is left, since the store lock alone serializes the two
     * but does not decide which goes first.
     */
    private final Map<String, UnloadSave> unloadSaves = new ConcurrentHashMap<>();

    private static final class UnloadSave {
        final String name;
        final RegionManager manager;
        final CompletableFuture<Void> done = new CompletableFuture<>();
        /**
         * Open while a try runs, and before the first.
         */
        volatile CountDownLatch attempt = new CountDownLatch(1);
        /**
         * Guarded by the world's store lock.
         */
        boolean stored;
        /**
         * Guarded by this, as is the next field.
         */
        int failures;
        /**
         * Whether the world has been loaded again and waits for this save.
         */
        boolean awaited;

        UnloadSave(final String name, final RegionManager manager) {
            this.name = name;
            this.manager = manager;
        }
    }

    /**
     * One world's save at the shutdown. The failure is written by the thread and read once it has ended.
     */
    private static final class FinalSave {
        final String name;
        final RegionManager manager;
        final StoreCall call;
        Thread thread = Thread.currentThread();
        @Nullable Throwable failure;

        FinalSave(final String name, final RegionManager manager, final StoreCall call) {
            this.name = name;
            this.manager = manager;
            this.call = call;
        }
    }

    /**
     * SQLite takes one writer at a time and refuses the ones that wait too long, and a MySQL server only
     * takes so many connections.
     */
    private static final int AUTOSAVES_AT_ONCE = 4;
    private static final long SLOW_AUTOSAVE_SECONDS = 30;
    /**
     * Edited worlds waiting for the autosave. Guards {@link #autosavesRunning} and the places as well.
     */
    private final LinkedHashSet<Loaded> autosaves = new LinkedHashSet<>();
    private int autosavesRunning;
    /**
     * The names of the worlds being saved by the autosave, those of saves that hang included.
     */
    private final Set<String> autosaving = ConcurrentHashMap.newKeySet();

    /**
     * The managers that held nothing when they loaded and that were never marked as edited since.
     * Weak, so none has to be taken out when its world goes.
     */
    private final Set<RegionManager> neverEdited = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /**
     * Seconds until a failed unload save is tried again, by how often it has failed. The last one repeats.
     */
    private static final long[] UNLOAD_RETRY_SECONDS = {5, 15, 30, 60, 120, 300};
    /**
     * The pauses before failed final saves are tried again.
     */
    private final long[] finalRetryMillis;
    /**
     * Set when the final saves begin, which take over from the planned tries.
     */
    private volatile boolean stopping;
    private volatile BiConsumer<World, Boolean> unloadWatcher = (_, _) -> {};
    private volatile Runnable lockWatcher = () -> {};
    /**
     * True until the server's first tick. This plugin enables at {@code STARTUP}, before any world
     * exists, so every startup world arrives through {@link #load}. Those load in place, the way
     * {@link #loadAll} does: spawn preparation and plugins enabling after the worlds query them before
     * an async load could finish, and blocking startup costs only a moment.
     */
    private volatile boolean starting = true;
    /**
     * Set once the final saves are done or given up. A save still queued must not write after that:
     * on a hot swap the next copy of the plugin may already have stored something newer.
     */
    private volatile boolean closed;
    /**
     * Set once by {@link #lockUntilRestart}, under {@link #publishLock}.
     */
    private volatile boolean lockedUntilRestart;
    /**
     * The longest one world's final save runs alone before the next world's starts beside it.
     */
    private static final long HEAD_START_NANOS = TimeUnit.SECONDS.toNanos(10);

    private void withStoreLock(final String world, final StoreCall call) throws Exception {
        final StoreLock lock = storeLocks.compute(world, (_, held) -> {
            final StoreLock entry = held == null ? new StoreLock() : held;
            entry.users++;
            return entry;
        });
        try {
            synchronized (lock) {
                call.run();
            }
        } finally {
            storeLocks.computeIfPresent(world, (_, held) -> --held.users == 0 ? null : held);
        }
    }

    public RegionContainerImpl(final Plugin plugin, final RegionStore store) {
        this(plugin, store, 3_000, 7_000);
    }

    RegionContainerImpl(final Plugin plugin, final RegionStore store, final long... finalRetryMillis) {
        this.plugin = plugin;
        this.store = store;
        this.finalRetryMillis = finalRetryMillis;
    }

    /**
     * Loads every world already present, on the calling thread.
     *
     * <p>Blocking is the point. This runs from {@code onEnable}, before the server accepts anyone, so
     * the I/O costs a moment of startup and nothing else, whereas loading these asynchronously would
     * leave them locked for the server's first ticks. Worlds that appear later go through {@link #load},
     * which loads in place too until the server's first tick.
     *
     * <p>Nothing thrown for one world leaves this method. It would disable the plugin and with it the
     * protection of every world, while a world left out here is locked by {@link #get}.
     */
    public void loadAll() {
        plugin.getServer().getGlobalRegionScheduler().run(plugin, _ -> {
            starting = false;
            plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> store.startupDone());
        });
        for (final World world : Bukkit.getWorlds()) {
            try {
                load(world);
            } catch (final RuntimeException | Error e) {
                plugin.getLogger().log(Level.SEVERE, "World '" + world.getName() + "' is LOCKED, because loading"
                    + " its regions could not even be started. Run /uwg reload once the cause is fixed.", e);
            }
        }
    }

    /**
     * Locks the world and loads its regions, which unlocks it. A load that fails leaves it locked and
     * is tried again, see {@link #retryLocked}.
     *
     * <p>The real manager is published only once it is complete. Until then {@link #get} answers with the
     * locked one, so a world whose file or query takes a while never reads as wilderness. The load runs
     * off-thread, or in place while the server is still starting.
     *
     * <p>A world unloaded a moment ago is read only once its unload save has written, however long that
     * takes. What is stored until then lacks the last edits, and saving over it would lose them.
     */
    public void load(final World world) {
        final Lock lock = new Lock(world);
        final RegionManager standIn = RegionManager.uwgLocked("World '" + lock.name + "'");
        synchronized (publishLock) {
            if (lockedUntilRestart) {
                return;
            }
            loaded.put(lock.uid, new Loaded(world, lock.name, standIn, lock));
            republishManagers();
        }
        startLoad(lock);
    }

    /**
     * Tries every locked world again now, for {@code /uwg reload} after an admin has repaired what was
     * wrong. Also tries the saves of unloaded worlds that failed, which a locked world can be waiting for,
     * and picks up worlds that are loaded without this container knowing.
     *
     * @param done called once per locked world, on any thread, with its name and why it is still locked,
     *             or {@code null} when it is unlocked. Not called while a load hangs
     * @return the names of the locked worlds
     */
    public List<String> retryLocked(final BiConsumer<String, @Nullable String> done) {
        store.retryNow();
        final List<String> names = new ArrayList<>();
        for (final Loaded entry : loaded.values()) {
            final Lock lock = entry.lock();
            if (lock != null) {
                names.add(lock.name);
                synchronized (lock) {
                    lock.waiting.add(done);
                    lock.loadAgain = lock.loading;
                }
                startLoad(lock);
            }
        }
        for (final UnloadSave save : unloadSaves.values()) {
            if (save.attempt.getCount() == 0) {
                plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> trySave(save));
            }
        }
        lookForUnlisted();
        return names;
    }

    /**
     * Starts loading {@code lock}'s world. While a load is already running another follows it, since the
     * running one may have read the file before it was repaired. A load that could not even be handed
     * over does not count as running, or no later one could start.
     */
    private void startLoad(final Lock lock) {
        final int load;
        synchronized (lock) {
            if (lock.loading) {
                lock.loadAgain = true;
                return;
            }
            lock.loading = true;
            load = ++lock.loads;
        }
        try {
            watchLoad(lock, load, SLOW_LOAD_SECONDS);
            dispatchLoad(lock);
        } catch (final RuntimeException | Error e) {
            synchronized (lock) {
                lock.loading = false;
            }
            throw e;
        }
    }

    private void dispatchLoad(final Lock lock) {
        final UnloadSave unloadSave = unloadSaves.get(lock.name);
        if (unloadSave != null) {
            final boolean failing;
            synchronized (unloadSave) {
                unloadSave.awaited = true;
                failing = unloadSave.failures > 0;
            }
            if (failing) {
                plugin.getLogger().warning("The last changes to the regions of world " + lock.name + " are not saved yet. "
                    + awaitsUnloadSave(lock.name));
            }
            unloadSave.done.whenComplete((_, _) -> plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> runLoad(lock)));
        } else if (starting) {
            runLoad(lock);
        } else {
            plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> runLoad(lock));
        }
    }

    private void runLoad(final Lock lock) {
        while (true) {
            final Throwable failure = tryLoad(lock);
            final List<BiConsumer<String, @Nullable String>> waiting;
            synchronized (lock) {
                if (failure != null && lock.loadAgain) {
                    lock.loadAgain = false;
                    continue;
                }
                lock.loading = false;
                lock.loadAgain = false;
                waiting = List.copyOf(lock.waiting);
                lock.waiting.clear();
                if (failure != null && !waiting.isEmpty()) {
                    lock.asked++;
                }
            }
            if (failure != null) {
                stayLocked(lock, failure);
            }
            for (final BiConsumer<String, @Nullable String> done : waiting) {
                done.accept(lock.name, failure == null ? null : reason(failure));
            }
            return;
        }
    }

    /**
     * Reads the world into a manager nobody else can see, and publishes it only when every step has
     * worked. Catches everything: whatever escaped here used to leave the world without a manager, or
     * take the whole plugin down during startup.
     *
     * @return what went wrong, or {@code null} when the world is unlocked or no longer wants loading
     */
    private @Nullable Throwable tryLoad(final Lock lock) {
        final RegionManager manager;
        final World world;
        try {
            manager = new RegionManager();
            if (!isWaiting(lock)) {
                return null;
            }
            withStoreLock(lock.name, () -> loadUnchanged(lock, manager));
            if (holdsNothing(manager)) {
                neverEdited.add(manager);
            }
            if (manager.getRegion(GlobalProtectedRegion.ID) == null) {
                manager.addRegion(new GlobalProtectedRegion());
            }
            manager.clearDirty();
            synchronized (publishLock) {
                if (!isWaiting(lock)) {
                    return null;
                }
                manager.uwgUseIndex(store.index(lock.name, manager));
                world = publish(lock, manager);
            }
        } catch (final Throwable failure) {
            return failure;
        }
        try {
            announce(lock, world, manager);
        } catch (final Exception | Error e) {
            plugin.getLogger().log(Level.WARNING, "The regions of world '" + lock.name + "' are loaded and in"
                + " force, but a step after loading them failed.", e);
        }
        return null;
    }

    /**
     * Loads a world, but not from a file somebody is changing right now. A file that was there and could
     * not be read, and is gone now, is only taken for a new world when an admin asks for it. It may be
     * about to be replaced.
     */
    private void loadUnchanged(final Lock lock, final RegionManager manager) throws Exception {
        final Stamp now = store.stamp(lock.name);
        if (now == null) {
            store.load(lock.name, manager);
            return;
        }
        synchronized (lock) {
            if (lock.waiting.isEmpty()) {
                if (now.equals(Stamp.MISSING) && lock.tried != null && !lock.tried.equals(Stamp.MISSING)) {
                    throw new IOException("its file is not there any more. Put it back, or run /uwg reload if the world is"
                        + " meant to start without regions");
                }
                if (lock.allowed != null && !lock.allowed.equals(now)) {
                    throw new IOException("its file is being changed right now");
                }
            }
            lock.tried = now;
        }
        store.load(lock.name, manager);
        if (!now.equals(store.stamp(lock.name))) {
            throw new IOException("its file was changed while it was being read");
        }
    }

    /**
     * Whether {@code lock} still guards its world: false once the world is unlocked or unloaded.
     */
    private boolean isWaiting(final Lock lock) {
        final Loaded entry = loaded.get(lock.uid);
        return entry != null && entry.lock() == lock && !closed;
    }

    /**
     * Swaps the locked manager for the real one, or leaves everything as it was. Called holding
     * {@link #publishLock}, while {@code lock} still guards its world.
     */
    private World publish(final Lock lock, final RegionManager manager) {
        final Loaded locked = Objects.requireNonNull(loaded.get(lock.uid));
        loaded.put(lock.uid, new Loaded(locked.world(), lock.name, manager, null));
        try {
            republishManagers();
        } catch (final RuntimeException | Error e) {
            loaded.put(lock.uid, locked);
            throw e;
        }
        return locked.world();
    }

    private void announce(final Lock lock, final World world, final RegionManager manager) {
        final boolean wasAnnounced;
        synchronized (lock) {
            wasAnnounced = lock.announced;
        }
        if (wasAnnounced) {
            plugin.getLogger().info("World '" + lock.name + "' is unlocked: its regions are loaded ("
                + manager.size() + " with the global one).");
        }
        FlagLifecycle.resolvePending(manager);
        warnAboutUnenforcedGroups(lock.name, manager);
        for (final String note : manager.uwgLoadNotes()) {
            plugin.getLogger().warning("Unclear in world '" + lock.name + "': " + note + ". The next save writes it that way.");
        }
        Bukkit.getPluginManager().callEvent(new RegionsLoadedEvent(world, manager));
        if (wasAnnounced) {
            lockWatcher.run();
        }
    }

    /**
     * The values that were unclear when the regions of the worlds here were loaded, and what is used
     * instead.
     */
    public List<String> regionNotes() {
        final List<String> notes = new ArrayList<>();
        for (final Loaded entry : loaded.values()) {
            for (final String note : entry.manager().uwgLoadNotes()) {
                notes.add("world '" + entry.name() + "': " + note);
            }
        }
        return notes;
    }

    /**
     * Plans the next try, then tells the console. An error raised while doing so changes nothing: the
     * world is locked already, and letting it out could disable the plugin during startup.
     */
    private void stayLocked(final Lock lock, final Throwable failure) {
        if (!isWaiting(lock)) {
            return;
        }
        try {
            final long seconds;
            final int failures;
            final Stamp tried;
            synchronized (lock) {
                seconds = failure instanceof VirtualMachineError ? RETRY_SECONDS[RETRY_SECONDS.length - 1]
                    : RETRY_SECONDS[Math.min(lock.failures, RETRY_SECONDS.length - 1)];
                failures = ++lock.failures;
                lock.announced = true;
                tried = lock.tried;
            }
            if (tried == null) {
                plugin.getServer().getAsyncScheduler().runDelayed(plugin, _ -> retry(lock, failures),
                    seconds, TimeUnit.SECONDS);
            } else {
                watchFile(lock, failures, new RepairWatch(tried, seconds));
            }
            final String remedy = remedy(lock.name, failure);
            synchronized (lock) {
                lock.problem = new LockedWorld(lock.name, reason(failure),
                    store.isDown() ? "The console says what to do." : capitalized(remedy), lock.asked);
            }
            lockWatcher.run();
            if (store.isDown()) {
                return;
            }
            if (failures > 1) {
                plugin.getLogger().severe("World '" + lock.name + "' is still LOCKED: " + reason(failure)
                    + ". Next try in " + seconds + " seconds, or run /uwg reload.");
                return;
            }
            plugin.getLogger().log(Level.SEVERE, "World '" + lock.name + "' is LOCKED, because its regions could"
                + " not be loaded: " + reason(failure) + ". " + LOCKED_MEANS + " Nothing is saved for it, so the"
                + " stored regions stay as they are. What to do: " + remedy
                + " uWorldGuard also tries again by itself, next in " + seconds + " seconds.", failure);
        } catch (final RuntimeException | Error e) {
            if (!isRefusedByTheStop(e)) {
                lockedWithoutRetry(lock, e);
            }
        }
    }

    /**
     * Does nothing when a {@code /uwg reload} has unlocked the world since this was planned, or has failed,
     * as that planned a later one, or when the server is stopping.
     */
    private void retry(final Lock lock, final int failures) {
        if (!isWaiting(lock)) {
            return;
        }
        synchronized (lock) {
            if (lock.failures != failures) {
                return;
            }
        }
        unlessStopping(() -> startLoad(lock));
    }

    /**
     * Looks at the file until {@code watch} allows another load. Ends like {@link #retry}.
     */
    private void watchFile(final Lock lock, final int failures, final RepairWatch watch) {
        plugin.getServer().getAsyncScheduler().runDelayed(plugin, _ -> {
            if (!isWaiting(lock)) {
                return;
            }
            final Stamp now = store.stamp(lock.name);
            final boolean mayLoad = now == null || watch.mayLoad(now);
            synchronized (lock) {
                if (lock.failures != failures) {
                    return;
                }
                if (mayLoad) {
                    lock.allowed = now;
                }
            }
            unlessStopping(() -> {
                if (mayLoad) {
                    startLoad(lock);
                } else {
                    watchFile(lock, failures, watch);
                }
            });
        }, RepairWatch.LOOK_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Runs what plans a task from inside another one. The server refuses tasks once the plugin counts as
     * disabled, but it cancels the planned ones only after the final saves, so one can still come round.
     */
    private void unlessStopping(final Runnable step) {
        try {
            step.run();
        } catch (final IllegalPluginAccessException e) {
            if (!isRefusedByTheStop(e)) {
                throw e;
            }
        }
    }

    private boolean isRefusedByTheStop(final Throwable failure) {
        return failure instanceof IllegalPluginAccessException && !plugin.isEnabled();
    }

    private void lockedWithoutRetry(final Lock lock, final Throwable cause) {
        try {
            plugin.getLogger().severe("World '" + lock.name + "' is LOCKED and could not be scheduled for another"
                + " try (" + cause.getClass().getSimpleName() + "). Run /uwg reload once the cause is fixed.");
        } catch (final RuntimeException | Error _) {
            return;
        }
    }

    private static final String LOCKED_MEANS = "Until they load, nobody can build, break, open containers, use"
        + " blocks or fight there, except staff with /uwg bypass on.";

    private String remedy(final String world, final Throwable failure) {
        if (failure instanceof OutOfMemoryError) {
            return "the server has too little memory for this world's regions. Raise -Xmx and restart.";
        }
        return "repair " + store.location(world) + " or put a backup in its place, then run /uwg reload"
            + (store.stamp(world) == null ? "." : " once it is saved or uploaded completely.");
    }

    private static String capitalized(final String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /**
     * The worlds that stay locked and why, by name. One whose regions are only being loaded is not
     * among them until that takes long.
     */
    public List<LockedWorld> lockedWorlds() {
        final List<LockedWorld> locked = new ArrayList<>();
        for (final Loaded entry : loaded.values()) {
            final Lock lock = entry.lock();
            if (lock != null) {
                synchronized (lock) {
                    if (lock.problem != null) {
                        locked.add(lock.problem);
                    }
                }
            }
        }
        locked.sort(Comparator.comparing(LockedWorld::name));
        return locked;
    }

    /**
     * The worlds whose regions are loaded, by name. Safe on any thread.
     */
    public Map<String, RegionManager> openWorlds() {
        final Map<String, RegionManager> open = new HashMap<>();
        for (final Loaded entry : loaded.values()) {
            if (entry.lock() == null) {
                open.put(entry.name(), entry.manager());
            }
        }
        return open;
    }

    /**
     * Whether the regions of a world of that name are loaded.
     */
    public boolean isOpen(final String world) {
        for (final Loaded entry : loaded.values()) {
            if (entry.lock() == null && entry.name().equals(world)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param watcher run on any thread whenever {@link #lockedWorlds} may have changed
     */
    public void watchLocks(final Runnable watcher) {
        lockWatcher = watcher;
    }

    /**
     * On one line. A YAML error spreads the line it found and the reason over several.
     */
    private static String reason(final Throwable failure) {
        final String message = failure.getMessage() == null ? "" : failure.getMessage().replaceAll("\\s+", " ").strip();
        if (failure instanceof OutOfMemoryError) {
            return "the server ran out of memory (" + message + ")";
        }
        final String text = failure instanceof IOException || failure instanceof SQLException
            || failure instanceof InvalidConfigurationException ? message : failure.getClass().getSimpleName() + " " + message;
        return text.isBlank() ? failure.getClass().getSimpleName()
            : text.length() <= MAX_REASON ? text.strip() : text.substring(0, MAX_REASON).strip() + "...";
    }

    private static final int MAX_REASON = 400;

    /**
     * Says so when a load has not ended after {@code seconds}, and again every few minutes while it
     * hangs. A database can hang without an error, and then nothing else would tell the console.
     */
    private void watchLoad(final Lock lock, final int load, final long seconds) {
        plugin.getServer().getAsyncScheduler().runDelayed(plugin, _ -> {
            synchronized (lock) {
                if (!lock.loading || lock.loads != load || !isWaiting(lock)) {
                    return;
                }
                lock.announced = true;
                if (lock.problem == null) {
                    lock.problem = new LockedWorld(lock.name, "its regions take long to load",
                        "It opens by itself once they are there. If it does not, look into the console.", lock.asked);
                }
            }
            lockWatcher.run();
            if (unloadSaves.containsKey(lock.name)) {
                plugin.getLogger().warning("World '" + lock.name + "' is LOCKED: it was unloaded and loaded again, and"
                    + " the last changes to its regions are not saved yet. " + LOCKED_MEANS + " It unlocks by itself once"
                    + " they are. If this message comes back, the region storage does not answer, so check "
                    + store.location(lock.name) + ".");
            } else if (!store.isDown()) {
                plugin.getLogger().warning("World '" + lock.name + "' is LOCKED while its regions load, which is"
                    + " taking long. " + LOCKED_MEANS + " It unlocks by itself once they are there. If this message"
                    + " comes back, check " + store.location(lock.name) + ". An earlier save of this world that hangs"
                    + " also holds it up, until the server is restarted.");
            }
            unlessStopping(() -> watchLoad(lock, load, RETRY_SECONDS[RETRY_SECONDS.length - 1]));
        }, seconds, TimeUnit.SECONDS);
    }

    /**
     * Loads worlds the server has and this container does not, which happens when one was loaded without
     * a {@code WorldLoadEvent} or handling that event failed. Until then they are locked. Waits a second
     * first, as a world being created is asked about before its event fires, and so that a plugin
     * holding on to an unloaded world cannot make this run every tick.
     */
    private void lookForUnlisted() {
        if (closed || !plugin.isEnabled() || !lookingForUnlisted.compareAndSet(false, true)) {
            return;
        }
        plugin.getServer().getGlobalRegionScheduler().runDelayed(plugin, _ -> {
            lookingForUnlisted.set(false);
            for (final World world : Bukkit.getWorlds()) {
                if (!loaded.containsKey(world.getUID())) {
                    load(world);
                }
            }
        }, 20L);
    }

    /**
     * Locks every world, those that load later included, until the server restarts. No load that is
     * still running can unlock one, and nothing is written any more. For a plugin that could not finish
     * starting. Regions already loaded are dropped, as nobody has been able to edit them yet.
     */
    public void lockUntilRestart() {
        closed = true;
        synchronized (publishLock) {
            lockedUntilRestart = true;
            byWorld = new Object[0];
            managers = new RegionManager[]{unlisted};
            loaded.clear();
        }
    }

    public boolean isLockedUntilRestart() {
        return lockedUntilRestart;
    }

    /**
     * Registers {@code listener} for as long as a world is locked, now and later, for what no region
     * flag covers.
     */
    public void listenWhileLocked(final Listener listener) {
        synchronized (publishLock) {
            lockedWorldListener = listener;
            syncLockedWorldListener();
        }
    }

    /**
     * Called holding {@link #publishLock}.
     */
    private void syncLockedWorldListener() {
        final Listener listener = lockedWorldListener;
        if (listener == null || !plugin.isEnabled()) {
            return;
        }
        boolean locked = false;
        for (final Loaded entry : loaded.values()) {
            locked |= entry.lock() != null;
        }
        if (locked == lockedWorldListening) {
            return;
        }
        if (locked) {
            plugin.getServer().getPluginManager().registerEvents(listener, plugin);
        } else {
            HandlerList.unregisterAll(listener);
        }
        lockedWorldListening = locked;
    }

    /**
     * Logs the group qualifiers this world carries that their flag does not yet act on, and the
     * regions that opt out of build protection via passthrough. Both are cases where the stored
     * configuration and the enforced behaviour differ, so they are stated at load rather than left
     * for someone to deduce from a bug report.
     */
    private void warnAboutUnenforcedGroups(final String world, final RegionManager manager) {
        final List<FlagGroupSupport.Finding> findings = FlagGroupSupport.audit(world, manager);
        if (!findings.isEmpty()) {
            final StringBuilder sb = new StringBuilder();
            for (final FlagGroupSupport.Finding f : findings) {
                if (!sb.isEmpty()) {
                    sb.append(", ");
                }
                sb.append(f.region()).append('/').append(f.flag()).append('=').append(f.group().serialized());
            }
            plugin.getLogger().warning("World '" + world + "': " + findings.size()
                + " flag group qualifier(s) are stored but not yet enforced, so those flags apply to"
                + " everyone in the region: " + sb);
        }

        final List<String> passthrough = FlagGroupSupport.passthroughRegions(manager);
        if (VerboseLogging.enabled() && !passthrough.isEmpty()) {
            plugin.getLogger().info("World '" + world + "': " + passthrough.size()
                + " region(s) allow passthrough and so do not protect against building: "
                + String.join(", ", passthrough));
        }
    }

    /**
     * Saves the world's regions off-thread, then lets the store drop the world. Dropping it first
     * cost the universe store its record of what was already saved, so the unload save resent every
     * region and refilled that record for a world nobody manages any more.
     *
     * <p>A locked world has nothing to save, and a load of it still running then publishes nothing.
     *
     * <p>Nothing else saves an unloaded world later, so a save that fails is tried again until it
     * works or the server stops, see {@link #trySave}.
     */
    public void unload(final World world) {
        final Loaded removed;
        synchronized (publishLock) {
            removed = loaded.remove(world.getUID());
            republishManagers();
        }
        if (removed == null) {
            return;
        }
        if (removed.lock() != null) {
            unloadWatcher.accept(world, true);
            return;
        }
        final String name = removed.name();
        final RegionManager manager = removed.manager();
        Bukkit.getPluginManager().callEvent(new RegionsUnloadedEvent(world, manager));
        final UnloadSave save = new UnloadSave(name, manager);
        unloadSaves.put(name, save);
        plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> trySave(save));
        unloadWatcher.accept(world, false);
    }

    /**
     * @param watcher told of every world that is unloaded from now on, on the thread that unloads it, and
     *                whether it was locked. Must not keep the world
     */
    public void watchUnloads(final BiConsumer<World, Boolean> watcher) {
        unloadWatcher = watcher;
    }

    /**
     * Tries an unload save once. After a failure the regions stay in memory and another try is planned,
     * later each time, so no thread waits and the store lock is free in between.
     */
    private void trySave(final UnloadSave save) {
        if (save.attempt.getCount() == 0) {
            save.attempt = new CountDownLatch(1);
        }
        try {
            storeUnloaded(save);
        } catch (final Exception | Error e) {
            planAnotherTry(save, e);
        } finally {
            save.attempt.countDown();
        }
    }

    private void planAnotherTry(final UnloadSave save, final Throwable failure) {
        final long seconds;
        final int failures;
        final boolean awaited;
        synchronized (save) {
            seconds = UNLOAD_RETRY_SECONDS[Math.min(save.failures, UNLOAD_RETRY_SECONDS.length - 1)];
            failures = ++save.failures;
            awaited = save.awaited;
        }
        if (stopping) {
            return;
        }
        plugin.getLogger().log(Level.WARNING, "Failed to save regions for world " + save.name + ", which has been"
            + " unloaded. They are kept in memory, so nothing is lost while the server runs. Next try in " + seconds
            + " seconds, and a last one when the server stops." + (awaited ? " " + awaitsUnloadSave(save.name) : ""), failure);
        try {
            plugin.getServer().getAsyncScheduler().runDelayed(plugin, _ -> tryPlanned(save, failures),
                seconds, TimeUnit.SECONDS);
        } catch (final RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "The next try to save regions for world " + save.name
                + " could not be planned, so it comes when the server stops.", e);
        }
    }

    /**
     * Does nothing when a {@code /uwg reload} has tried and failed since this was planned, as that
     * planned a later one.
     */
    private void tryPlanned(final UnloadSave save, final int failures) {
        synchronized (save) {
            if (save.failures != failures) {
                return;
            }
        }
        trySave(save);
    }

    private static String awaitsUnloadSave(final String name) {
        return "World " + name + " has been loaded again and stays LOCKED until they are. /uwg reload tries at once.";
    }

    /**
     * Stores an unloaded world and lets go of it, unless another try already has.
     */
    private void storeUnloaded(final UnloadSave save) throws Exception {
        withStoreLock(save.name, () -> {
            if (closed || save.stored) {
                return;
            }
            write(save.name, save.manager);
            save.stored = true;
            store.unload(save.name);
            unloadSaves.remove(save.name, save);
            save.done.complete(null);
        });
    }

    /**
     * The worlds held here that the server no longer has, because it let go of them without an event.
     * Only for the global thread, on which worlds come and go. Compared by id, so a world the server
     * still has is never among them.
     *
     * @param arriving a world being loaded right now, or {@code null}. An earlier copy of it that is
     *                 still held is gone too, although the server has a world of that id
     */
    public List<World> goneWorlds(final @Nullable World arriving) {
        final Set<UUID> present = new HashSet<>();
        for (final World world : Bukkit.getWorlds()) {
            present.add(world.getUID());
        }
        final List<World> gone = new ArrayList<>();
        loaded.forEach((uid, held) -> {
            final boolean replaced = arriving != null && arriving != held.world() && uid.equals(arriving.getUID());
            if (replaced || !present.contains(uid)) {
                gone.add(held.world());
            }
        });
        return gone;
    }

    /**
     * Persist every dirty world off-thread, {@link #AUTOSAVES_AT_ONCE} at a time. Locked worlds are left
     * out. A world that is still waiting from the last call is not queued again, and one that is still
     * being saved is left to the next call.
     */
    public void saveAll() {
        synchronized (autosaves) {
            for (final Loaded world : loaded.values()) {
                if (world.lock() == null && world.manager().uwgIsUnsaved() && !autosaving.contains(world.name())) {
                    autosaves.add(world);
                }
            }
        }
        startAutosaves();
    }

    /**
     * Fills the free places. A save that takes longer than {@link #SLOW_AUTOSAVE_SECONDS} gives its
     * place back while it goes on, so a few that hang cannot keep the other worlds from being saved.
     */
    private void startAutosaves() {
        while (true) {
            final AutosavePlace place;
            synchronized (autosaves) {
                if (stopping || autosaves.isEmpty() || autosavesRunning == AUTOSAVES_AT_ONCE) {
                    return;
                }
                autosavesRunning++;
                place = new AutosavePlace();
            }
            try {
                plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> runAutosaves(place));
            } catch (final RuntimeException | Error e) {
                place.giveBack();
                if (isRefusedByTheStop(e)) {
                    return;
                }
                throw e;
            }
        }
    }

    /**
     * Saves waiting worlds one after another until none is left or the place is gone.
     */
    private void runAutosaves(final AutosavePlace place) {
        try {
            while (place.isHeld()) {
                final Loaded next;
                synchronized (autosaves) {
                    if (autosaves.isEmpty() || stopping) {
                        place.giveBack();
                        return;
                    }
                    next = autosaves.removeFirst();
                    place.saving = next;
                }
                plugin.getServer().getAsyncScheduler().runDelayed(plugin, _ -> {
                    if (place.giveBackIfStill(next)) {
                        startAutosaves();
                    }
                }, SLOW_AUTOSAVE_SECONDS, TimeUnit.SECONDS);
                autosave(next);
            }
        } catch (final IllegalPluginAccessException e) {
            if (!isRefusedByTheStop(e)) {
                throw e;
            }
        } finally {
            place.giveBack();
        }
    }

    /**
     * One of the {@link #AUTOSAVES_AT_ONCE} places, given back once.
     */
    private final class AutosavePlace {
        private boolean held = true;
        private @Nullable Loaded saving;

        boolean isHeld() {
            synchronized (autosaves) {
                return held;
            }
        }

        void giveBack() {
            synchronized (autosaves) {
                if (held) {
                    held = false;
                    saving = null;
                    autosavesRunning--;
                }
            }
        }

        /**
         * @return whether {@code world} was still being saved, so the place was given back
         */
        boolean giveBackIfStill(final Loaded world) {
            synchronized (autosaves) {
                if (saving != world) {
                    return false;
                }
                giveBack();
                return true;
            }
        }
    }

    /**
     * Persist every world and wait for it, for plugin shutdown, where the async scheduler is stopping.
     * Unload saves still running are waited for first, up to {@code waitSeconds} in total. Those not
     * through by then, or waiting for their next try, are among the final saves like any world.
     *
     * <p>All of it ends after {@code limitSeconds}, since a database that has gone silent would
     * otherwise keep the server from stopping. Worlds are written one after another, and one that
     * takes long only delays the next for a while, so a single stuck world does not cost the others
     * their save. The ones that failed are tried again after a pause they share, long enough for a
     * database that is restarting. One that is switched off refuses connections in just the same way, so
     * the pauses are only skipped when no failed world has anything to lose. A world not written in time keeps what its last successful save
     * stored.
     *
     * <p>Each save has a virtual thread because interrupting one closes the socket it is blocked on.
     * Nothing else ends an upload the database has stopped reading, and left alone it could still
     * arrive after a hot swap and overwrite newer regions.
     *
     * @param limitSeconds 0 for no limit
     */
    public void saveAllBlocking(final int waitSeconds, final int limitSeconds) {
        stopping = true;
        final long limit = limitSeconds > 0 ? TimeUnit.SECONDS.toNanos(limitSeconds) : Long.MAX_VALUE / 2;
        final long end = System.nanoTime() + limit;
        store.stopping(limitSeconds > 0 ? Math.clamp(limitSeconds / 3, 1, 60) : 60);
        final long deadline = System.nanoTime() + Math.min(limit, TimeUnit.SECONDS.toNanos(waitSeconds));
        for (final UnloadSave save : unloadSaves.values()) {
            waitThrough(wait -> save.attempt.await(wait, TimeUnit.NANOSECONDS), deadline - System.nanoTime());
        }
        final List<FinalSave> open = new ArrayList<>();
        for (final UnloadSave save : unloadSaves.values()) {
            open.add(new FinalSave(save.name, save.manager, () -> storeUnloaded(save)));
        }
        for (final Loaded world : loaded.values()) {
            if (world.lock() == null) {
                open.add(new FinalSave(world.name(), world.manager(), () -> saveLoaded(world.name(), world.manager())));
            }
        }
        for (int round = 0; ; round++) {
            runFinalSaves(open, end);
            open.removeIf(save -> !save.thread.isAlive() && save.failure == null);
            final boolean failed = open.stream().anyMatch(save -> save.failure != null && !losesNothing(save, false));
            if (!failed || round == finalRetryMillis.length
                || end - System.nanoTime() <= TimeUnit.MILLISECONDS.toNanos(finalRetryMillis[round])) {
                break;
            }
            for (final FinalSave save : open) {
                plugin.getLogger().log(Level.WARNING, "Failed to save regions for world " + save.name
                    + " before stopping, trying again in " + finalRetryMillis[round] / 1000 + " seconds", save.failure);
            }
            waitThrough(TimeUnit.NANOSECONDS::sleep, TimeUnit.MILLISECONDS.toNanos(finalRetryMillis[round]));
        }
        closed = true;
        for (final FinalSave save : open) {
            final boolean hangs = save.thread.isAlive();
            if (hangs) {
                save.thread.interrupt();
            }
            if (losesNothing(save, hangs)) {
                plugin.getLogger().warning("The regions of world " + save.name + " could not be saved, but nobody has"
                    + " changed them, so nothing is lost.");
            } else if (hangs) {
                plugin.getLogger().severe("Gave up saving regions for world " + save.name + ": the final saves did not"
                    + " finish within " + limitSeconds + " seconds (storage.shutdown-save-limit-seconds)."
                    + " Changes made there since its last successful save are lost.");
            } else {
                plugin.getLogger().log(Level.SEVERE, "Failed to save regions for world " + save.name
                    + ". Changes made there since its last successful save are lost.", save.failure);
            }
        }
    }

    /**
     * Whether a world whose final save did not go through is stored as it is all the same, or has never
     * had anything to store. False when nobody can tell.
     *
     * @param hangs whether the save has not ended, so the store may not answer either
     */
    private boolean losesNothing(final FinalSave save, final boolean hangs) {
        final RegionManager manager = save.manager;
        if (takeEdited(manager)) {
            manager.uwgMarkUnsaved();
            return false;
        }
        if (neverEdited.contains(manager) && holdsNothing(manager)) {
            return true;
        }
        try {
            return !hangs && store.holds(save.name, manager);
        } catch (final Exception | Error _) {
            return false;
        }
    }

    /**
     * Whether the world was marked as edited since the last call, for the save that takes care of it.
     */
    private boolean takeEdited(final RegionManager manager) {
        final boolean edited = manager.clearDirty();
        if (edited) {
            neverEdited.remove(manager);
        }
        return edited;
    }

    /**
     * Whether there is nothing in it but a global region without any setting, as in a new world.
     */
    public static boolean holdsNothing(final RegionManager manager) {
        for (final ProtectedRegion region : manager.getRegions()) {
            if (region.getType() != RegionType.GLOBAL || !region.getFlags().isEmpty() || !region.getUnresolvedFlags().isEmpty()
                || region.getOwners().size() > 0 || region.getMembers().size() > 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Runs each of {@code saves} once, on threads of their own, and returns when all have ended or the
     * time is up.
     */
    private static void runFinalSaves(final List<FinalSave> saves, final long end) {
        for (int i = 0; i < saves.size(); i++) {
            final FinalSave save = saves.get(i);
            save.failure = null;
            save.thread = Thread.ofVirtual().name("uWorldGuard final save " + save.name).start(() -> {
                try {
                    save.call.run();
                } catch (final Exception | Error e) {
                    save.failure = e;
                }
            });
            join(save.thread, Math.min(HEAD_START_NANOS, (end - System.nanoTime()) / (saves.size() - i + 1)));
        }
        for (final FinalSave save : saves) {
            join(save.thread, end - System.nanoTime());
        }
    }

    private void saveLoaded(final String name, final RegionManager manager) throws Exception {
        withStoreLock(name, () -> {
            if (!closed) {
                write(name, manager);
            }
        });
    }

    /**
     * Giving up on a save because of an interrupt would cost the world its save.
     */
    private static void join(final Thread save, final long nanos) {
        waitThrough(wait -> save.join(Duration.ofNanos(wait)), nanos);
    }

    private interface Wait {
        void upTo(long nanos) throws InterruptedException;
    }

    /**
     * Waits through interrupts, which are handed back afterwards.
     */
    private static void waitThrough(final Wait wait, final long nanos) {
        final long end = System.nanoTime() + nanos;
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    wait.upTo(Math.max(0L, end - System.nanoTime()));
                    return;
                } catch (final InterruptedException _) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Stores a world whether or not it is marked as edited. An edited one is always written, any other
     * only if the store finds a difference. The mark comes back when the write fails. A locked manager is
     * refused whatever a caller checked, since writing it would replace the stored regions.
     *
     * <p>A world that held nothing when it loaded, was never marked and still holds nothing is not
     * written, or a server with a new world per match would keep an empty file or row for each. Members
     * can be added without a mark, which is why its content counts as well.
     */
    private void write(final String name, final RegionManager manager) throws Exception {
        if (manager.isLocked()) {
            return;
        }
        if (!takeEdited(manager)) {
            if (neverEdited.contains(manager) && holdsNothing(manager)) {
                return;
            }
            store.saveIfChanged(name, manager);
            return;
        }
        try {
            store.save(name, manager);
        } catch (final Exception | Error e) {
            manager.uwgMarkUnsaved();
            throw e;
        }
    }

    /**
     * Saves a world that was edited when it was queued. The mark is only taken now, under the lock, so
     * edits made while it waited are in this save, and a world that has been unloaded or saved since is
     * left alone: its unload save has taken the mark, or still will.
     */
    private void autosave(final Loaded world) {
        autosaving.add(world.name());
        try {
            withStoreLock(world.name(), () -> {
                if (!closed && loaded.get(world.world().getUID()) == world && world.manager().uwgIsUnsaved()) {
                    write(world.name(), world.manager());
                }
            });
        } catch (final Exception | Error e) {
            plugin.getLogger().log(Level.WARNING, "Failed to save regions for world " + world.name(), e);
        } finally {
            autosaving.remove(world.name());
        }
    }

    /**
     * Never {@code null}: a world this container does not know is locked, and looked for.
     */
    @Override
    public RegionManager get(final World world) {
        final Object[] snapshot = byWorld;
        for (int i = 0; i < snapshot.length; i += 2) {
            if (snapshot[i] == world) {
                return (RegionManager) snapshot[i + 1];
            }
        }
        final Loaded found = loaded.get(world.getUID());
        if (found != null) {
            return found.manager();
        }
        lookForUnlisted();
        return unlisted;
    }

    @Override
    public @Nullable RegionEditor editor(final World world) {
        final RegionManager manager = get(world);
        return manager.isLocked() ? null : new RegionEditorImpl(world, manager);
    }

    /**
     * Whether any loaded world has a region setting {@code flag}. Cheap to poll: each manager
     * answers from a cached index. Lets periodic tasks skip work entirely when a flag is unused.
     */
    public boolean anyRegionUses(final com.tricrotism.uworldguard.flags.Flag<?> flag) {
        final RegionManager[] snapshot = managers;
        for (int i = 0; i < snapshot.length; i++) {
            if (snapshot[i].anyRegionUses(flag)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether any loaded world holds a region besides its global one. A handler that only guards
     * region borders has nothing to do while this is false.
     */
    public boolean anyClaims() {
        final RegionManager[] snapshot = managers;
        for (int i = 0; i < snapshot.length; i++) {
            if (snapshot[i].size() > 1) {
                return true;
            }
        }
        return false;
    }

    private static final long[] EVERY_FLAG = everyFlag();

    private static long[] everyFlag() {
        final long[] mask = new long[64];
        java.util.Arrays.fill(mask, -1L);
        return mask;
    }

    /**
     * Whether anything at all is configured: a region besides a global one, or a flag on a global
     * one. While this is false no query can refuse anything, so a per-tick handler can return on it.
     */
    public boolean anyRules() {
        final RegionManager[] snapshot = managers;
        for (int i = 0; i < snapshot.length; i++) {
            if (snapshot[i].size() > 1 || snapshot[i].anyRegionUsesAny(EVERY_FLAG)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The manager of every world whose regions are loaded, as of the last load or unload. Immutable.
     */
    public List<RegionManager> managers() {
        final List<RegionManager> held = new ArrayList<>();
        for (final RegionManager manager : managers) {
            if (!manager.isLocked()) {
                held.add(manager);
            }
        }
        return List.copyOf(held);
    }

    /**
     * Rebuilds the {@link #managers} snapshot. Called after every {@link #loaded} mutation; world
     * loads and unloads are rare enough that rebuilding beats keeping the two in step incrementally.
     * Callers hold {@link #publishLock} with the mutation, or a load and an unload racing here could
     * publish a copy that misses a world.
     */
    private void republishManagers() {
        if (lockedUntilRestart) {
            return;
        }
        final List<Loaded> worlds = new ArrayList<>(loaded.values());
        final RegionManager[] snapshot = new RegionManager[worlds.size()];
        final Object[] pairs = new Object[snapshot.length * 2];
        for (int i = 0; i < snapshot.length; i++) {
            snapshot[i] = worlds.get(i).manager();
            pairs[2 * i] = worlds.get(i).world();
            pairs[2 * i + 1] = snapshot[i];
        }
        syncLockedWorldListener();
        managers = snapshot;
        byWorld = pairs;
    }

    @Override
    public RegionQuery createQuery() {
        return new RegionQuery(this);
    }
}

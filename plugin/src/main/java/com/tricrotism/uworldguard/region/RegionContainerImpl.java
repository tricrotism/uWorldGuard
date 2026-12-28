package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.event.RegionsLoadedEvent;
import com.tricrotism.uworldguard.event.RegionsUnloadedEvent;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.VerboseLogging;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;

/**
 * Default {@link RegionContainer}. Holds one {@link RegionManager} per loaded world and
 * persists through a {@link RegionStore}. Loading/saving runs on the async scheduler so
 * file or database I/O never blocks a region thread; the managers themselves are
 * concurrent, so queries are safe while a load is still populating them.
 */
@NullMarked
public final class RegionContainerImpl implements RegionContainer {

    /**
     * A loaded world's regions together with the name they persist under. The name is held rather
     * than resolved: the autosave runs on the async scheduler, and {@code Bukkit.getWorld(uid)} walks
     * the server's world map, which is not concurrent. A world loading or unloading mid-sweep could
     * take the save down with a {@code ConcurrentModificationException}. The world is held so
     * {@link #get} can find it by reference. Nothing calls into it off its thread.
     */
    private record Loaded(World world, String name, RegionManager manager) {}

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
    private final Set<String> failedLoads = ConcurrentHashMap.newKeySet();
    /**
     * Worlds whose async populate is still in flight. The publish at the end of {@link #load} claims
     * its entry, so a world unloaded while its regions were being read is never published: without
     * it {@link #unload} had nothing to remove yet and the task afterwards put a manager for a world
     * that is gone into the map, where it stayed for the session. The populate takes the world from here
     * and does not hold it itself, since it can wait for a failing save long after an unload.
     */
    private final Map<UUID, World> loading = new ConcurrentHashMap<>();
    /**
     * Held across each change to {@link #loading} and {@link #loaded} and the republish after it. The
     * async populate and the global-thread unload otherwise interleave, and an unload landing between
     * a populate's claim and its put let a manager for a gone world be published.
     */
    private final Object publishLock = new Object();
    /**
     * Monitors guarding store access, one per world name by hash. Three writers can reach the same
     * world's document — the autosave, the shutdown save, and a world unload — and the YAML backend
     * stages every write through one fixed temp path per world, so two overlapping saves interleave
     * their writes and the first move promotes a torn document over the live file. That file then
     * fails to parse at next boot, which also disables saving for the world. Same shape as
     * {@code MessageService}'s messages.yml lock.
     *
     * <p>Reads take it too. A world unloaded and loaded again — {@code /mv unload} then
     * {@code /mv load}, or a per-match world being recycled — queues the unload's save and the load's
     * read on the async scheduler with no ordering between them, and a read that wins that race
     * returns the document as it stood before the unload. Every edit since the last autosave is then
     * silently back, and the next autosave writes the reverted state over the good one.
     *
     * <p>A fixed set of stripes rather than a monitor per name: two worlds sharing a stripe only ever
     * wait for each other on the async scheduler, whereas a map keyed by name has to answer what
     * removes an entry, and removing one is exactly what reopens the race above.
     */
    private static final int STORE_LOCKS = 16;
    private final Object[] storeLocks = newStoreLocks();
    /**
     * Each unloaded world's save, by name, until it has gone through. A load of the same name waits for
     * it, and the shutdown takes over whatever is left, since the stripe lock alone serializes the two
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

    private interface SaveCall {
        void run() throws Exception;
    }

    /**
     * One world's save at the shutdown. The failure is written by the thread and read once it has ended.
     */
    private static final class FinalSave {
        final String name;
        final SaveCall call;
        Thread thread = Thread.currentThread();
        @Nullable Throwable failure;

        FinalSave(final String name, final SaveCall call) {
            this.name = name;
            this.call = call;
        }
    }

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
     * The longest one world's final save runs alone before the next world's starts beside it.
     */
    private static final long HEAD_START_NANOS = TimeUnit.SECONDS.toNanos(10);

    private static Object[] newStoreLocks() {
        final Object[] locks = new Object[STORE_LOCKS];
        for (int i = 0; i < STORE_LOCKS; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    private Object storeLock(final String world) {
        return storeLocks[Math.floorMod(world.hashCode(), STORE_LOCKS)];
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
     * the I/O costs a moment of startup and nothing else — whereas loading these asynchronously left
     * a window where {@link #get} answered "no manager" for a world that has regions, and
     * {@code RegionQuery} cannot tell that apart from wilderness. Worlds that appear later go through
     * {@link #load}, which loads in place too until the server's first tick.
     */
    public void loadAll() {
        plugin.getServer().getGlobalRegionScheduler().run(plugin, _ -> {
            starting = false;
            plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> store.startupDone());
        });
        for (final World world : Bukkit.getWorlds()) {
            final RegionManager manager = new RegionManager();
            final String name = world.getName();
            try {
                synchronized (storeLock(name)) {
                    store.load(name, manager);
                }
            } catch (final Exception e) {
                failedLoads.add(name);
                plugin.getLogger().log(Level.SEVERE, "Failed to load regions for world " + name
                    + "; saving is disabled for this world to avoid overwriting stored regions.", e);
            }
            if (manager.getRegion(GlobalProtectedRegion.ID) == null) {
                manager.addRegion(new GlobalProtectedRegion());
            }
            manager.clearDirty();
            manager.uwgUseIndex(store.index(name, manager));
            synchronized (publishLock) {
                loaded.put(world.getUID(), new Loaded(world, name, manager));
                republishManagers();
            }
            warnAboutUnenforcedGroups(name, manager);
            Bukkit.getPluginManager().callEvent(new RegionsLoadedEvent(world, manager));
        }
    }

    /**
     * Create (or replace) the manager for a world and populate it asynchronously.
     *
     * <p>The manager is published only once it is populated. Publishing the empty one first and
     * filling it in afterwards left a window — short at startup, but a whole file or query's worth of
     * latency on a world loaded into a running server — in which every lookup answered "no regions
     * here", which listeners cannot tell apart from wilderness. For that window the world read as
     * completely unprotected. Until the load finishes {@link #get} returns {@code null}, which is the
     * "not loaded" answer callers already handle. While the server is still starting the load runs in
     * place instead, so there is no such window for startup worlds.
     *
     * <p>A world unloaded a moment ago is read only once its unload save has written, however long that
     * takes. What is stored until then lacks the last edits, and saving over it would lose them.
     */
    public RegionManager load(final World world) {
        final RegionManager manager = new RegionManager();
        final String name = world.getName();
        final UUID uid = world.getUID();
        loading.put(uid, world);
        final Runnable populate = () -> {
            try {
                synchronized (storeLock(name)) {
                    store.load(name, manager);
                }
                failedLoads.remove(name);
            } catch (final Exception e) {
                failedLoads.add(name);
                plugin.getLogger().log(Level.SEVERE, "Failed to load regions for world " + name
                    + "; saving is disabled for this world to avoid overwriting stored regions.", e);
            }
            if (manager.getRegion(GlobalProtectedRegion.ID) == null) {
                manager.addRegion(new GlobalProtectedRegion());
            }
            manager.clearDirty();
            final World present;
            synchronized (publishLock) {
                present = loading.remove(uid);
                if (present == null) {
                    return;
                }
                // index only records the manager in memory, so it is safe under the lock
                manager.uwgUseIndex(store.index(name, manager));
                loaded.put(uid, new Loaded(present, name, manager));
                republishManagers();
            }
            FlagLifecycle.resolvePending(manager);
            warnAboutUnenforcedGroups(name, manager);
            Bukkit.getPluginManager().callEvent(new RegionsLoadedEvent(present, manager));
        };
        final UnloadSave unloadSave = unloadSaves.get(name);
        if (unloadSave != null) {
            final boolean failing;
            synchronized (unloadSave) {
                unloadSave.awaited = true;
                failing = unloadSave.failures > 0;
            }
            if (failing) {
                plugin.getLogger().warning("The last changes to the regions of world " + name + " are not saved yet. "
                    + awaitsUnloadSave(name));
            }
            unloadSave.done.whenComplete((_, _) -> plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> populate.run()));
        } else if (starting) {
            populate.run();
        } else {
            plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> populate.run());
        }
        return manager;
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
     * <p>Nothing else saves an unloaded world later, so a save that fails is tried again until it
     * works or the server stops, see {@link #trySave}.
     */
    public void unload(final World world) {
        final Loaded removed;
        synchronized (publishLock) {
            loading.remove(world.getUID());
            removed = loaded.remove(world.getUID());
            republishManagers();
        }
        if (removed == null) {
            return;
        }
        final String name = removed.name();
        final RegionManager manager = removed.manager();
        Bukkit.getPluginManager().callEvent(new RegionsUnloadedEvent(world, manager));
        final UnloadSave save = new UnloadSave(name, manager);
        unloadSaves.put(name, save);
        plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> trySave(save));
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
        final boolean awaited;
        synchronized (save) {
            seconds = UNLOAD_RETRY_SECONDS[Math.min(save.failures, UNLOAD_RETRY_SECONDS.length - 1)];
            save.failures++;
            awaited = save.awaited;
        }
        if (stopping) {
            return;
        }
        plugin.getLogger().log(Level.WARNING, "Failed to save regions for world " + save.name + ", which has been"
            + " unloaded. They are kept in memory, so nothing is lost while the server runs. Next try in " + seconds
            + " seconds, and a last one when the server stops." + (awaited ? " " + awaitsUnloadSave(save.name) : ""), failure);
        try {
            plugin.getServer().getAsyncScheduler().runDelayed(plugin, _ -> trySave(save), seconds, TimeUnit.SECONDS);
        } catch (final RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "The next try to save regions for world " + save.name
                + " could not be planned, so it comes when the server stops.", e);
        }
    }

    private static String awaitsUnloadSave(final String name) {
        return "World " + name + " has been loaded again, and its regions load once they are saved.";
    }

    /**
     * Stores an unloaded world and lets go of it, unless another try already has.
     */
    private void storeUnloaded(final UnloadSave save) throws Exception {
        synchronized (storeLock(save.name)) {
            if (closed || save.stored) {
                return;
            }
            if (failedLoads.contains(save.name)) {
                plugin.getLogger().warning("Skipping region save for world " + save.name
                    + ": its regions failed to load and saving would overwrite the stored data.");
            } else {
                write(save.name, save.manager);
            }
            save.stored = true;
            store.unload(save.name);
        }
        unloadSaves.remove(save.name, save);
        save.done.complete(null);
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
     * Persist every dirty world off-thread.
     */
    public void saveAll() {
        loaded.forEach((_, world) -> {
            final RegionManager manager = world.manager();
            if (manager.clearDirty()) {
                saveAsync(world.name(), manager, manager::uwgMarkUnsaved);
            }
        });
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
     * database that is restarting. A world not written in time keeps what its last successful save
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
        final long deadline = System.nanoTime() + Math.min(limit, TimeUnit.SECONDS.toNanos(waitSeconds));
        for (final UnloadSave save : unloadSaves.values()) {
            waitThrough(wait -> save.attempt.await(wait, TimeUnit.NANOSECONDS), deadline - System.nanoTime());
        }
        final List<FinalSave> open = new ArrayList<>();
        for (final UnloadSave save : unloadSaves.values()) {
            open.add(new FinalSave(save.name, () -> storeUnloaded(save)));
        }
        for (final Loaded world : loaded.values()) {
            if (!failedLoads.contains(world.name())) {
                open.add(new FinalSave(world.name(), () -> saveLoaded(world.name(), world.manager())));
            }
        }
        for (int round = 0; ; round++) {
            runFinalSaves(open, end);
            open.removeIf(save -> !save.thread.isAlive() && save.failure == null);
            final boolean failed = open.stream().anyMatch(save -> save.failure != null);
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
            if (save.thread.isAlive()) {
                save.thread.interrupt();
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
        synchronized (storeLock(name)) {
            if (!closed) {
                write(name, manager);
            }
        }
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
     * only if the store finds a difference. The mark comes back when the write fails.
     */
    private void write(final String name, final RegionManager manager) throws Exception {
        if (!manager.clearDirty()) {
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
     * @param onFailure run when the write throws. The autosave consumes the dirty bit before
     *                  dispatching — it has to, or edits made while the write is in flight would be
     *                  cleared by it — so a failed write has to put the bit back, otherwise the world
     *                  looks clean and is never retried until something else edits it.
     */
    private void saveAsync(final String name, final RegionManager manager, final Runnable onFailure) {
        if (failedLoads.contains(name)) {
            plugin.getLogger().warning("Skipping region save for world " + name
                + ": its regions failed to load and saving would overwrite the stored data.");
            return;
        }
        plugin.getServer().getAsyncScheduler().runNow(plugin, task -> {
            try {
                synchronized (storeLock(name)) {
                    if (!closed) {
                        store.save(name, manager);
                    }
                }
            } catch (final Exception e) {
                onFailure.run();
                plugin.getLogger().log(Level.WARNING, "Failed to save regions for world " + name, e);
            }
        });
    }

    @Override
    public @Nullable RegionManager get(final World world) {
        final Object[] snapshot = byWorld;
        for (int i = 0; i < snapshot.length; i += 2) {
            if (snapshot[i] == world) {
                return (RegionManager) snapshot[i + 1];
            }
        }
        final Loaded found = loaded.get(world.getUID());
        return found == null ? null : found.manager();
    }

    @Override
    public @Nullable RegionEditor editor(final World world) {
        final RegionManager manager = get(world);
        return manager == null ? null : new RegionEditorImpl(world, manager);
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
     * Every loaded world's manager, as of the last load or unload. Immutable.
     */
    public List<RegionManager> managers() {
        return List.of(managers);
    }

    /**
     * Rebuilds the {@link #managers} snapshot. Called after every {@link #loaded} mutation; world
     * loads and unloads are rare enough that rebuilding beats keeping the two in step incrementally.
     * Callers hold {@link #publishLock} with the mutation, or a load and an unload racing here could
     * publish a copy that misses a world.
     */
    private void republishManagers() {
        final List<Loaded> worlds = new ArrayList<>(loaded.values());
        final RegionManager[] snapshot = new RegionManager[worlds.size()];
        final Object[] pairs = new Object[snapshot.length * 2];
        for (int i = 0; i < snapshot.length; i++) {
            snapshot[i] = worlds.get(i).manager();
            pairs[2 * i] = worlds.get(i).world();
            pairs[2 * i + 1] = snapshot[i];
        }
        managers = snapshot;
        byWorld = pairs;
    }

    @Override
    public RegionQuery createQuery() {
        return new RegionQuery(this);
    }
}

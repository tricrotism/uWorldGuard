// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Sage Kummer
// Clean-room reimplementation of the public WorldGuard 7 API for interoperability.
// Not derived from WorldGuard source code.

package com.sk89q.worldguard.session;

import com.sk89q.worldedit.util.Location;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.protection.ApplicableRegionSet;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.sk89q.worldguard.protection.regions.RegionQuery;
import com.sk89q.worldguard.session.handler.Handler;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * One player's live session state and the handlers attached to it.
 *
 * <p>uWorldGuard creates real sessions, registers the handlers a consumer asked for, and drives
 * them from its own movement tracker and player tick — see
 * {@code com.tricrotism.uworldguard.wgcompat.SessionDispatch}.
 */
public class Session {

    /**
     * Handler classes already reported as throwing, so one broken handler logs once rather than on
     * every movement. Bounded by the number of handler classes registered on the server.
     */
    private static final Set<Class<?>> REPORTED = ConcurrentHashMap.newKeySet();

    private static final Handler[] NO_HANDLERS = new Handler[0];

    private final SessionManager manager;
    /**
     * WorldGuard's own field name and type, keyed by handler class. Plugins such as PvPManager read it
     * by reflection, cast it to {@code HashMap} and remove their stale handler from it before
     * registering a new one, so any other shape fails their hook outright.
     */
    private final HashMap<Class<?>, Handler> handlers = new LinkedHashMap<>();
    /**
     * What dispatch iterates, rebuilt on every {@link #register}. Reflective edits to
     * {@link #handlers} show up here at the next register, which is when those plugins make them.
     */
    private volatile Handler[] dispatch = NO_HANDLERS;

    private volatile boolean bypassDisabled;

    /**
     * Whether a handler given to this session overrides {@link Handler#tick}. While none does, the
     * once-a-second tick has nothing to run and skips the region lookup. Never cleared, as a stale
     * {@code true} only costs that shortcut.
     */
    private volatile boolean ticks;

    public Session(final SessionManager manager) {
        this.manager = manager;
    }

    public SessionManager getManager() {
        return manager;
    }

    public void register(final Handler handler) {
        synchronized (handlers) {
            handlers.put(handler.getClass(), handler);
            dispatch = handlers.values().toArray(NO_HANDLERS);
        }
        final Class<?> type = handler.getClass();
        if (!anyTestsMoves && overrides(type, "testMoveTo", LocalPlayer.class, Location.class, Location.class,
            ApplicableRegionSet.class, com.sk89q.worldguard.session.MoveType.class)) {
            anyTestsMoves = true;
        }
        if (!ticks && overrides(type, "tick", LocalPlayer.class, ApplicableRegionSet.class)) {
            ticks = true;
        }
    }

    /**
     * Whether any session has been given a handler that overrides {@link Handler#testMoveTo}. While none
     * does, a move that stays in the same regions needs no session. Never cleared, as a stale
     * {@code true} only costs that shortcut.
     */
    private static volatile boolean anyTestsMoves;

    /**
     * Internal: see {@link #anyTestsMoves}.
     */
    public static boolean uwgAnyTestsMoves() {
        return anyTestsMoves;
    }

    /**
     * Internal: see {@link #ticks}.
     */
    public boolean uwgTicks() {
        return ticks;
    }

    private static boolean overrides(final Class<?> type, final String name, final Class<?>... parameters) {
        try {
            return type.getMethod(name, parameters).getDeclaringClass() != Handler.class;
        } catch (final NoSuchMethodException e) {
            return true;
        }
    }

    /**
     * A handler of {@code type}: one a consumer registered first, then WorldGuard's built-in of that
     * type, which every WorldGuard session carries.
     *
     * @param type the handler class
     * @return the handler, or {@code null} when neither a consumer nor WorldGuard provides one
     */
    @SuppressWarnings("unchecked")
    public <T extends Handler> T getHandler(final Class<T> type) {
        for (final Handler handler : dispatch) {
            if (type.isInstance(handler)) {
                return (T) handler;
            }
        }
        for (final Handler handler : builtIns()) {
            if (type.isInstance(handler)) {
                return (T) handler;
            }
        }
        return null;
    }

    /**
     * WorldGuard's default handlers, in its order. Kept out of {@link #dispatch}: uWorldGuard applies
     * these flags itself, so the instances only answer {@link #getHandler} and hold what a consumer
     * sets on them, and moves never iterate them.
     */
    private static final Handler.Factory<?>[] BUILT_IN = {
        com.sk89q.worldguard.session.handler.HealFlag.FACTORY,
        com.sk89q.worldguard.session.handler.FeedFlag.FACTORY,
        com.sk89q.worldguard.session.handler.NotifyEntryFlag.FACTORY,
        com.sk89q.worldguard.session.handler.NotifyExitFlag.FACTORY,
        com.sk89q.worldguard.session.handler.EntryFlag.FACTORY,
        com.sk89q.worldguard.session.handler.ExitFlag.FACTORY,
        com.sk89q.worldguard.session.handler.FarewellFlag.FACTORY,
        com.sk89q.worldguard.session.handler.GreetingFlag.FACTORY,
        com.sk89q.worldguard.session.handler.GameModeFlag.FACTORY,
        com.sk89q.worldguard.session.handler.InvincibilityFlag.FACTORY,
        com.sk89q.worldguard.session.handler.TimeLockFlag.FACTORY,
        com.sk89q.worldguard.session.handler.WeatherLockFlag.FACTORY,
        com.sk89q.worldguard.session.handler.GodMode.FACTORY,
        com.sk89q.worldguard.session.handler.WaterBreathing.FACTORY
    };

    /**
     * Built on the first {@link #getHandler} miss, so a session nobody asks about allocates none.
     */
    private volatile Handler[] builtIns;

    private Handler[] builtIns() {
        Handler[] current = builtIns;
        if (current == null) {
            synchronized (BUILT_IN) {
                current = builtIns;
                if (current == null) {
                    current = new Handler[BUILT_IN.length];
                    for (int i = 0; i < BUILT_IN.length; i++) {
                        current[i] = BUILT_IN[i].create(this);
                    }
                    builtIns = current;
                }
            }
        }
        return current;
    }

    public boolean hasBypassDisabled() {
        return bypassDisabled;
    }

    public void setBypassDisabled(final boolean disabled) {
        this.bypassDisabled = disabled;
    }

    public void initialize(final LocalPlayer player) {
        final Location location = player.getLocation();
        final ApplicableRegionSet set = regionsAt(location);
        for (final Handler handler : dispatch) {
            try {
                handler.initialize(player, location, set);
            } catch (final RuntimeException | LinkageError e) {
                threw(handler, "initialize", e);
            }
        }
    }

    public void uninitialize(final LocalPlayer player) {
        final Location location = player.getLocation();
        final ApplicableRegionSet set = regionsAt(location);
        for (final Handler handler : dispatch) {
            try {
                handler.uninitialize(player, location, set);
            } catch (final RuntimeException | LinkageError e) {
                threw(handler, "uninitialize", e);
            }
        }
    }

    public void resetState(final LocalPlayer player) {
        uninitialize(player);
        initialize(player);
    }

    public void tick(final LocalPlayer player) {
        if (!ticks) {
            return;
        }
        uwgTick(player, regionsAt(player.getLocation()));
    }

    /**
     * Internal: the same tick with the region set the caller already resolved. Callers check
     * {@link #uwgTicks()} first, so a session with nothing to tick costs no lookup.
     */
    public void uwgTick(final LocalPlayer player, final ApplicableRegionSet set) {
        for (final Handler handler : dispatch) {
            try {
                handler.tick(player, set);
            } catch (final RuntimeException | LinkageError e) {
                threw(handler, "tick", e);
            }
        }
        com.tricrotism.uworldguard.wgcompat.CompatDiagnostics.SESSION_DISPATCHES.increment();
    }

    /**
     * WorldGuard's answer: any handler saying {@code DENY} wins, otherwise any {@code ALLOW} makes the
     * player invincible. Built-in handlers count only once something asked for them, as nothing else
     * can have set god mode on one.
     *
     * @param player the player
     * @return whether the player is invincible
     */
    public boolean isInvincible(final LocalPlayer player) {
        boolean invincible = false;
        for (final Handler handler : dispatch) {
            final StateFlag.State state;
            try {
                state = handler.getInvincibility(player);
            } catch (final RuntimeException | LinkageError e) {
                threw(handler, "getInvincibility", e);
                continue;
            }
            if (state == StateFlag.State.DENY) {
                return false;
            }
            if (state == StateFlag.State.ALLOW) {
                invincible = true;
            }
        }
        final Handler[] built = builtIns;
        if (built != null) {
            for (final Handler handler : built) {
                final StateFlag.State state = handler.getInvincibility(player);
                if (state == StateFlag.State.DENY) {
                    return false;
                }
                if (state == StateFlag.State.ALLOW) {
                    invincible = true;
                }
            }
        }
        return invincible;
    }

    public Location testMoveTo(final LocalPlayer player, final Location to, final MoveType moveType) {
        return testMoveTo(player, to, moveType, false);
    }

    /**
     * The location the player should end up at, or {@code null} when no handler objected. A forced
     * move skips the handlers entirely, as does a movement type that cannot be canceled.
     */
    public Location testMoveTo(
        final LocalPlayer player, final Location to, final MoveType moveType, final boolean forced
    ) {
        if (forced) {
            return null;
        }
        return uwgTestMoveTo(player, player.getLocation(), to, moveType);
    }

    /**
     * Internal: the same test with the origin supplied rather than read back off the player, which
     * is what uWorldGuard's polled movement tracker has and a {@code PlayerMoveEvent} gives for
     * free. Runs the handlers' {@code testMoveTo}, then their {@code onCrossBoundary} when the region
     * set changed or the move changed world.
     *
     * <p>A movement that cannot be cancelled (a respawn) still runs every handler, so their entry
     * and exit bookkeeping stays correct; only the veto is dropped. Stopping short would leave a
     * handler believing the player is still in the region they respawned out of.
     */
    public Location uwgTestMoveTo(
        final LocalPlayer player, final Location from, final Location to, final MoveType moveType
    ) {
        if (dispatch.length == 0) {
            return null;
        }
        return uwgTestMoveTo(player, from, to, moveType, null, regionsAt(to));
    }

    /**
     * Internal: the same, with the region sets the caller already resolved, so a move it has just
     * looked up is not looked up again. {@code fromSet} may be {@code null} to resolve it only if the
     * handlers let the move through.
     */
    public Location uwgTestMoveTo(
        final LocalPlayer player, final Location from, final Location to, final MoveType moveType,
        final @Nullable ApplicableRegionSet knownFrom, final ApplicableRegionSet toSet
    ) {
        final Handler[] current = dispatch;
        if (current.length == 0) {
            return null;
        }
        final boolean cancellable = moveType.isCancellable();
        for (final Handler handler : current) {
            final boolean allowed;
            try {
                allowed = handler.testMoveTo(player, from, to, toSet, moveType);
            } catch (final RuntimeException | LinkageError e) {
                threw(handler, "testMoveTo", e);
                continue;
            }
            if (!allowed && cancellable) {
                return from;
            }
        }

        final ApplicableRegionSet fromSet = knownFrom != null ? knownFrom : regionsAt(from);
        if (((fromSet.size() == 0 && toSet.size() == 0) || sameRegions(fromSet, toSet)) && sameWorld(from, to)) {
            com.tricrotism.uworldguard.wgcompat.CompatDiagnostics.SESSION_DISPATCHES.increment();
            return null;
        }
        final Set<ProtectedRegion> entered;
        final Set<ProtectedRegion> exited;
        if (fromSet instanceof com.tricrotism.uworldguard.wgcompat.WrappedRegionSet wrappedFrom
            && toSet instanceof com.tricrotism.uworldguard.wgcompat.WrappedRegionSet wrappedTo) {
            entered = onlyIn(wrappedTo, wrappedFrom);
            exited = onlyIn(wrappedFrom, wrappedTo);
        } else {
            final Set<ProtectedRegion> toRegions = setOf(toSet);
            final Set<ProtectedRegion> fromRegions = setOf(fromSet);
            entered = difference(toRegions, fromRegions);
            exited = difference(fromRegions, toRegions);
        }
        if (!entered.isEmpty() || !exited.isEmpty() || !sameWorld(from, to)) {
            for (final Handler handler : current) {
                final boolean allowed;
                try {
                    allowed = handler.onCrossBoundary(player, from, to, toSet, entered, exited, moveType);
                } catch (final RuntimeException | LinkageError e) {
                    threw(handler, "onCrossBoundary", e);
                    continue;
                }
                if (!allowed && cancellable) {
                    return from;
                }
            }
        }

        com.tricrotism.uworldguard.wgcompat.CompatDiagnostics.SESSION_DISPATCHES.increment();
        return null;
    }

    /**
     * Records a handler that threw and carries on without it, once per handler class.
     *
     * <p>These handlers belong to other plugins, and they run inside uWorldGuard's own movement and
     * tick paths. One of them throwing used to take the rest of the pass with it: the tick stopped
     * before uWorldGuard applied heal, feed and the time and weather locks, and on the polled path
     * the tracker never recorded the position it had just moved to, so the same crossing was
     * processed again on every poll. A thrower is treated as raising no objection.
     */
    private static void threw(final Handler handler, final String stage, final Throwable error) {
        final Class<?> type = handler.getClass();
        if (REPORTED.add(type)) {
            Logger.getLogger("uWorldGuard").log(Level.WARNING, "[wg-compat] Session handler "
                + type.getName() + " threw from " + stage + "; continuing without it. This is a bug"
                + " in the plugin that registered the handler, not in uWorldGuard.", error);
        }
    }

    /**
     * Whether both locations are in one world. A world change crosses every handler even with no
     * named region on either side, as each world has its own {@code __global__}. The shim caches one
     * world wrapper per world, so identity answers the usual case. A move with no known start, as
     * when the caller already holds the start's regions, counts as staying in the world.
     *
     * @param from where the move started, or {@code null} when unknown
     * @param to   where the move ends
     * @return whether the extents are the same world
     */
    private static boolean sameWorld(final @Nullable Location from, final Location to) {
        return from == null || from.getExtent() == to.getExtent() || from.getExtent().equals(to.getExtent());
    }

    /**
     * Whether two sets hold the same engine regions, answered without wrapping or allocating.
     *
     * <p>Nearly every block crossing stays inside the regions it started in, and the boundary check
     * below builds two hash sets of wrapped regions just to learn that. Comparing the engine lists by
     * identity settles the common case first. Order is not trusted, because regions of equal
     * priority can come back in a different order from neighboring chunks, so this is a
     * containment test: a handful of regions at most, so the quadratic walk is cheaper than hashing.
     * Anything other than two plain engine-backed sets returns false and takes the full path.
     */
    private static boolean sameRegions(final ApplicableRegionSet a, final ApplicableRegionSet b) {
        if (!(a instanceof com.tricrotism.uworldguard.wgcompat.WrappedRegionSet wrappedA)
            || !(b instanceof com.tricrotism.uworldguard.wgcompat.WrappedRegionSet wrappedB)) {
            return false;
        }
        return uwgSameRegions(wrappedA.uwgBacking(), wrappedB.uwgBacking());
    }

    /**
     * Internal: {@link #sameRegions} on the engine sets themselves. Two points in one claim usually
     * share one set object, which answers before any region is compared.
     */
    public static boolean uwgSameRegions(
        final com.tricrotism.uworldguard.region.ApplicableRegionSet engineA,
        final com.tricrotism.uworldguard.region.ApplicableRegionSet engineB
    ) {
        if (engineA == engineB) {
            return true;
        }
        final int n = engineA.size();
        if (n != engineB.size()) {
            return false;
        }
        outer:
        for (int i = 0; i < n; i++) {
            final com.tricrotism.uworldguard.region.ProtectedRegion region = engineA.get(i);
            for (int j = 0; j < n; j++) {
                if (engineB.get(j) == region) {
                    continue outer;
                }
            }
            return false;
        }
        return true;
    }

    /**
     * The regions of {@code a} that {@code b} does not hold, as a fresh set since it goes to consumer
     * handlers. A handful of regions at most, so the nested walk beats hashing.
     */
    private static Set<ProtectedRegion> onlyIn(
        final com.tricrotism.uworldguard.wgcompat.WrappedRegionSet a,
        final com.tricrotism.uworldguard.wgcompat.WrappedRegionSet b
    ) {
        final com.tricrotism.uworldguard.region.ApplicableRegionSet engineA = a.uwgBacking();
        final com.tricrotism.uworldguard.region.ApplicableRegionSet engineB = b.uwgBacking();
        Set<ProtectedRegion> out = null;
        outer:
        for (int i = 0, n = engineA.size(); i < n; i++) {
            final com.tricrotism.uworldguard.region.ProtectedRegion region = engineA.get(i);
            for (int j = 0, m = engineB.size(); j < m; j++) {
                if (engineB.get(j) == region) {
                    continue outer;
                }
            }
            if (out == null) {
                out = new HashSet<>(4);
            }
            out.add(a.uwgWrap(i));
        }
        return out != null ? out : new HashSet<>(0);
    }

    private static Set<ProtectedRegion> setOf(final ApplicableRegionSet set) {
        final Set<ProtectedRegion> regions = new HashSet<>(Math.max(2, set.size() * 2));
        for (final ProtectedRegion region : set) {
            regions.add(region);
        }
        return regions;
    }

    /**
     * Always a fresh set: the result is handed to consumer handlers, and returning {@code a} itself
     * when {@code b} is empty would alias the caller's live region set into their hands.
     */
    private static Set<ProtectedRegion> difference(final Set<ProtectedRegion> a, final Set<ProtectedRegion> b) {
        final Set<ProtectedRegion> out = new HashSet<>(a);
        out.removeAll(b);
        return out;
    }

    private static ApplicableRegionSet regionsAt(final Location location) {
        return RegionQuery.UWG_SHARED.getApplicableRegions(location);
    }
}

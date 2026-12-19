package com.tricrotism.uworldguard.packet;

import org.bukkit.entity.Player;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The seam the rest of the plugin uses to reach the packet layer.
 *
 * <p>PacketEvents is an optional dependency, so nothing here names a {@code com.github.retrooper}
 * type — loading this class on a server without PacketEvents must not fail. {@link PacketSink},
 * which does name them, is reachable only through the {@link Sink} it installs, and it installs one
 * only after uWorldGuard has seen the PacketEvents plugin.
 *
 * <p>{@link #ACTIVE} is the gate every caller reads first: one volatile boolean, false on every
 * server that does not have PacketEvents.
 */
@NullMarked
public final class PacketHooks {

    /**
     * Bukkit-typed view of the packet layer.
     */
    public interface Sink {

        /**
         * Publish the no-collision state of the player named {@code entry} to the clients that the
         * server-side scoreboard team does not reach. Must be called on the global region thread: it
         * reads every online player's scoreboard, which is server-wide state.
         */
        void collision(String entry, boolean disabled, boolean everyone);

        /**
         * Sends {@code viewer} the no-collision team for every entry in {@code entries}, from that
         * viewer's own thread. For a viewer who joined after the teams went out.
         */
        void collisionTo(Player viewer, Collection<String> entries);

        /**
         * Withdraws the no-collision team for the player named {@code entry} at once, from every
         * online viewer. For disable, when no task can be scheduled any more.
         */
        void clearCollisionNow(String entry);
    }

    /**
     * True once PacketEvents is present and the sink is installed.
     */
    public static volatile boolean ACTIVE;

    private static volatile @Nullable Sink sink;

    /**
     * Per player, the {@link System#nanoTime} deadline before which a spear jab loses its Lunge push.
     * Written on the player's thread by {@code item-cooldowns}, read on Netty threads by {@link LungeGate}.
     */
    private static final Map<UUID, Long> LUNGE_BLOCKED_UNTIL = new ConcurrentHashMap<>();

    private PacketHooks() {
    }

    /**
     * Jabs {@code player} makes before {@code untilNanos} lose their Lunge push.
     */
    public static void blockLunge(final UUID player, final long untilNanos) {
        LUNGE_BLOCKED_UNTIL.put(player, untilNanos);
    }

    /**
     * Whether a jab {@code player} makes at {@code nowNanos} loses its Lunge push. Forgets an expired
     * deadline.
     */
    public static boolean lungeBlocked(final UUID player, final long nowNanos) {
        final Long until = LUNGE_BLOCKED_UNTIL.get(player);
        if (until == null) {
            return false;
        }
        if (nowNanos - until < 0) {
            return true;
        }
        LUNGE_BLOCKED_UNTIL.remove(player, until);
        return false;
    }

    public static void forgetLunge(final UUID player) {
        LUNGE_BLOCKED_UNTIL.remove(player);
    }

    /**
     * For disable.
     */
    public static void clearLunges() {
        LUNGE_BLOCKED_UNTIL.clear();
    }

    static void install(final Sink installed) {
        sink = installed;
        ACTIVE = true;
    }

    static void uninstall() {
        ACTIVE = false;
        sink = null;
    }

    /**
     * @param entry    the player name the team holds
     * @param disabled whether collision is now off for them
     * @param everyone send to viewers on the main scoreboard too, for servers where the server-side
     *                 team cannot be created
     */
    public static void collision(final String entry, final boolean disabled, final boolean everyone) {
        final Sink current = sink;
        if (current != null) {
            current.collision(entry, disabled, everyone);
        }
    }

    public static void collisionTo(final Player viewer, final Collection<String> entries) {
        final Sink current = sink;
        if (current != null) {
            current.collisionTo(viewer, entries);
        }
    }

    public static void clearCollisionNow(final String entry) {
        final Sink current = sink;
        if (current != null) {
            current.clearCollisionNow(entry);
        }
    }
}

package com.tricrotism.uworldguard.packet;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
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
         * Publishes who has no collision to the clients that the server-side scoreboard team does not
         * reach. Must be called on the global region thread. The lists are read later from other
         * threads, so they must not change afterwards.
         *
         * @param entered  names of the players whose collision is now off
         * @param left     names of the players whose collision is back on
         * @param inside   everyone whose collision is off, for the clients that were not told yet
         * @param everyone send to viewers on the main scoreboard too, for servers where the server-side
         *                 team cannot be created
         */
        void collision(List<String> entered, List<String> left, List<String> inside, boolean everyone);

        /**
         * Withdraws every no-collision team from every online viewer, with nothing scheduled through
         * the server. For disable.
         *
         * @param inside everyone whose collision is off
         */
        void clearCollision(List<String> inside);

        /**
         * Keeps every packet about the scoreboard team {@code name} from every client, from now until
         * disable. Has to be called before the team exists: a client that never heard of a team ignores
         * whatever still reaches it about that team.
         */
        void hideTeam(String name);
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
     * See {@link Sink#collision}.
     */
    public static void collision(final List<String> entered, final List<String> left, final List<String> inside,
        final boolean everyone) {
        final Sink current = sink;
        if (current != null) {
            current.collision(entered, left, inside, everyone);
        }
    }

    /**
     * See {@link Sink#hideTeam}.
     *
     * @return whether the team is hidden, which it is not without PacketEvents
     */
    public static boolean hideTeam(final String name) {
        final Sink current = sink;
        if (current == null) {
            return false;
        }
        current.hideTeam(name);
        return true;
    }

    /**
     * See {@link Sink#clearCollision}.
     */
    public static void clearCollision(final List<String> inside) {
        final Sink current = sink;
        if (current != null) {
            current.clearCollision(inside);
        }
    }
}

package com.tricrotism.uworldguard.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.ScoreBoardTeamInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.TeamMode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.scoreboard.Scoreboard;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The no-collision teams one connection has been sent.
 *
 * <p>Everything but {@link #board} belongs to the connection's event loop. Packets leave in the order
 * that thread writes them, so what is recorded here matches what the client holds.
 *
 * <p>The client (1.21.11 to 26.4) disconnects on one team packet only: {@code REMOVE_ENTITIES} for a
 * player it does not hold in that team. A second {@code CREATE} and any packet for an unknown team are
 * logged and ignored, and a player added to a team leaves the one they were in. So this class never
 * sends {@code REMOVE_ENTITIES}. To let go of some of the shared team it moves them to a
 * {@link #leaving} team and removes that.
 */
@NullMarked
final class ClientTeams {

    private static final ScoreBoardTeamInfo PLAIN = info(Component.empty(), Component.empty(), Component.empty(),
        // not ALL, which would let everyone in the shared team see each other while invisible
        NamedTextColor.WHITE, WrapperPlayServerTeams.OptionData.FRIENDLY_FIRE);

    private final Object channel;
    private final String shared;
    private final String leaving;
    /**
     * Players the client holds in the shared team.
     */
    private final Set<String> pooled = new HashSet<>();
    /**
     * Players with a team of their own on the client, and whether they are still in it.
     */
    private final Map<String, Boolean> solo = new HashMap<>();
    private boolean sharedExists;
    private boolean writing;
    /**
     * The scoreboard the client was last brought up to date for, or null when it needs every entry.
     */
    volatile @Nullable Scoreboard board;

    /**
     * @param prefix starts the name of every team, and differs for each enable, so a team an earlier
     *               copy of the plugin failed to withdraw never shares a name with one of these
     */
    ClientTeams(final Object channel, final String prefix) {
        this.channel = channel;
        this.shared = prefix;
        this.leaving = prefix + "-out";
    }

    static ScoreBoardTeamInfo info(final Component name, final Component prefix, final Component suffix,
        final NamedTextColor color, final WrapperPlayServerTeams.OptionData options) {
        return new ScoreBoardTeamInfo(name, prefix, suffix, WrapperPlayServerTeams.NameTagVisibility.ALWAYS,
            WrapperPlayServerTeams.CollisionRule.NEVER, color, options);
    }

    /**
     * @param left    players whose collision is back on
     * @param homes   the team each player in {@code left} has on the viewer's scoreboard, if any
     * @param entered players whose collision is now off
     * @param looks   for each player in {@code entered} with a team on the viewer's scoreboard, that
     *                team's look
     */
    void update(final Collection<String> left, final Map<String, String> homes,
        final Collection<String> entered, final Map<String, ScoreBoardTeamInfo> looks) {
        writing = true;
        try {
            release(left, homes);
            hold(entered, looks);
            if (sharedExists && pooled.isEmpty()) {
                send(shared, TeamMode.REMOVE, null, List.of());
                sharedExists = false;
            }
            ChannelHelper.flush(channel);
        } finally {
            writing = false;
        }
    }

    void clear(final Map<String, String> homes) {
        final List<String> all = new ArrayList<>(pooled);
        all.addAll(solo.keySet());
        update(all, homes, List.of(), Map.of());
    }

    /**
     * A player another plugin has since taken into its own team is left there.
     */
    private void release(final Collection<String> left, final Map<String, String> homes) {
        final List<String> moved = new ArrayList<>();
        final Map<String, List<String>> returned = new HashMap<>();
        for (final String entry : left) {
            final Boolean alone = solo.remove(entry);
            if (alone != null) {
                send(shared + '_' + entry, TeamMode.REMOVE, null, List.of());
            }
            final boolean wasPooled = pooled.remove(entry);
            if (wasPooled) {
                moved.add(entry);
            }
            final String home = homes.get(entry);
            if (home != null && (wasPooled || Boolean.TRUE.equals(alone))) {
                returned.computeIfAbsent(home, _ -> new ArrayList<>()).add(entry);
            }
        }
        if (!moved.isEmpty() && !pooled.isEmpty()) {
            send(leaving, TeamMode.CREATE, PLAIN, moved);
            send(leaving, TeamMode.REMOVE, null, List.of());
        } else if (!moved.isEmpty()) {
            send(shared, TeamMode.REMOVE, null, List.of());
            sharedExists = false;
        }
        returned.forEach((team, entries) -> send(team, TeamMode.ADD_ENTITIES, null, entries));
    }

    private void hold(final Collection<String> entered, final Map<String, ScoreBoardTeamInfo> looks) {
        final List<String> joining = new ArrayList<>();
        for (final String entry : entered) {
            if (solo.remove(entry) != null) {
                send(shared + '_' + entry, TeamMode.REMOVE, null, List.of());
            }
            final ScoreBoardTeamInfo look = looks.get(entry);
            if (look != null) {
                pooled.remove(entry);
                send(shared + '_' + entry, TeamMode.CREATE, look, List.of(entry));
                solo.put(entry, true);
            } else if (pooled.add(entry)) {
                joining.add(entry);
            }
        }
        if (!joining.isEmpty()) {
            send(shared, sharedExists ? TeamMode.ADD_ENTITIES : TeamMode.CREATE, sharedExists ? null : PLAIN, joining);
            sharedExists = true;
        }
    }

    /**
     * Whether the packet now passing is one of ours.
     */
    boolean writing() {
        return writing;
    }

    /**
     * The server or another plugin put {@code entries} in a team of its own, which takes them out of ours.
     */
    void taken(final Collection<String> entries) {
        for (final String entry : entries) {
            pooled.remove(entry);
            solo.replace(entry, false);
        }
    }

    /**
     * The players in {@code entries} the client does not hold in one of our teams. Taking the others
     * out of any other team would disconnect the client.
     */
    List<String> notHeld(final Collection<String> entries) {
        final List<String> others = new ArrayList<>(entries.size());
        for (final String entry : entries) {
            if (!pooled.contains(entry) && !Boolean.TRUE.equals(solo.get(entry))) {
                others.add(entry);
            }
        }
        return others;
    }

    /**
     * The client started over with an empty scoreboard.
     */
    void forget() {
        pooled.clear();
        solo.clear();
        sharedExists = false;
        board = null;
    }

    private void send(final String team, final TeamMode mode, final @Nullable ScoreBoardTeamInfo info,
        final Collection<String> entries) {
        PacketEvents.getAPI().getProtocolManager().writePacket(channel,
            new WrapperPlayServerTeams(team, mode, info, entries));
    }
}

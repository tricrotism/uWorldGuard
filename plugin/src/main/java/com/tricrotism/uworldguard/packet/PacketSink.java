package com.tricrotism.uworldguard.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;

/**
 * Publishes {@code disable-collision} to the clients the server-side scoreboard team cannot reach, and
 * owns the {@link LungeGate} registration.
 *
 * <p>uWorldGuard puts no-collision players in a team on the <em>main</em> scoreboard, which the
 * server itself consults. A player whom another plugin has moved to a per-player scoreboard never
 * receives that team, and collision is predicted on every client — so their client keeps pushing.
 * This sends them the team directly.
 *
 * <p>Not a packet listener itself: it reads nothing off the wire. {@link #collision}
 * walks every online player's scoreboard, which is server-wide state, so it is called on the global
 * region thread — the one that owns it.
 */
@NullMarked
public final class PacketSink implements PacketHooks.Sink {

    /**
     * One team per affected player, named {@code uwg_nc_<player>}.
     *
     * <p>Not the server-side team name, and not a single shared one either. A client on a per-player
     * scoreboard may already hold a team named like the server's from the plugin that put them there,
     * and a second {@code CREATE} for a name the client already holds is a protocol error — so the
     * name has to be ours and it has to be unique per player. Sharing one name across every
     * no-collision player looks cheaper and is wrong twice over: the second player to enter sends a
     * duplicate {@code CREATE}, and the first to leave sends the {@code REMOVE} that deletes the team
     * out from under everyone still inside, silently returning them to client-side collision with
     * nothing left to re-send it.
     */
    private static final String TEAM_PREFIX = "uwg_nc_";

    private final Plugin plugin;

    private PacketSink(final Plugin plugin) {
        this.plugin = plugin;
    }

    private static volatile @Nullable PacketListenerCommon lungeGate;

    /**
     * Arms {@link PacketHooks} and registers the {@link LungeGate}. Only called once uWorldGuard has
     * seen the PacketEvents plugin, so this class is never loaded on a server without it.
     */
    public static void install(final Plugin plugin) {
        lungeGate = PacketEvents.getAPI().getEventManager().registerListener(new LungeGate(), PacketListenerPriority.NORMAL);
        PacketHooks.install(new PacketSink(plugin));
    }

    /**
     * Idempotent, and safe on a server that never installed one.
     */
    public static void uninstall() {
        PacketHooks.uninstall();
        final PacketListenerCommon gate = lungeGate;
        lungeGate = null;
        if (gate != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(gate);
        }
        PacketHooks.clearLunges();
    }

    /**
     * Sends every client that needs it the no-collision team for the player named {@code entry}.
     *
     * <p>It goes to all viewers off the main scoreboard, and to every viewer when {@code everyone} is
     * set (Folia, where the main-scoreboard team cannot be created), not just to that player: each client
     * predicts collision for <em>its own</em> player, so a bystander who does not know they are
     * uncollidable keeps pushing themselves off them and rubber-bands against a server that
     * disagrees. Sending to the affected player alone covers one of the two clients involved.
     *
     * <p>The team entry is passed by name rather than as a {@link Player}, because the caller has it
     * on the thread that owns that player and this runs on the global one.
     *
     * <p>Which scoreboard a viewer is on, and what team it has the entry in, are that viewer's own
     * state: the server keeps the player-to-scoreboard mapping in a plain map that every region
     * thread writes through {@code setScoreboard}, so reading it from here raced whichever
     * scoreboard or tab plugin last moved someone. Each viewer therefore gets one hop to their own
     * scheduler, which is the same shape the rest of the plugin uses to reach another player.
     *
     * <p>Disabling sends a {@code REMOVE} of the team before its {@code CREATE}, so calling this again
     * for a player already disabled is safe. That is what the collision resync relies on. A second
     * {@code CREATE} for a name the client holds disconnects it, while a {@code REMOVE} for a name it
     * does not hold is only logged by the client and ignored. Tracking per viewer what was sent would
     * avoid the extra packet, but would go stale the moment a viewer changes scoreboard.
     */
    @Override
    public void collision(final String entry, final boolean disabled, final boolean everyone) {
        final ScoreboardManager manager = Bukkit.getScoreboardManager();
        if (manager == null || !plugin.isEnabled()) {
            return;
        }
        final Scoreboard main = manager.getMainScoreboard();
        for (final Player viewer : Bukkit.getOnlinePlayers()) {
            viewer.getScheduler().run(plugin, _ -> {
                final Scoreboard board = viewer.getScoreboard();
                if ((everyone || board != main) && PacketHooks.ACTIVE) {
                    send(viewer, remove(entry));
                    if (disabled && PacketHooks.ACTIVE) {
                        send(viewer, create(entry, board));
                    }
                }
            }, null);
        }
    }

    /**
     * Runs one task on {@code viewer}'s thread that sends every team in {@code entries}, so a viewer
     * who joined late costs one hop however many players are collision-free.
     */
    @Override
    public void collisionTo(final Player viewer, final Collection<String> entries) {
        if (!plugin.isEnabled() || entries.isEmpty()) {
            return;
        }
        final List<String> snapshot = List.copyOf(entries);
        viewer.getScheduler().run(plugin, _ -> {
            final Scoreboard board = viewer.getScoreboard();
            for (final String entry : snapshot) {
                if (!PacketHooks.ACTIVE) {
                    return;
                }
                send(viewer, remove(entry));
                send(viewer, create(entry, board));
            }
        }, null);
    }

    private static WrapperPlayServerTeams create(final String entry, final Scoreboard board) {
        return new WrapperPlayServerTeams(TEAM_PREFIX + entry,
            WrapperPlayServerTeams.TeamMode.CREATE, info(board.getEntryTeam(entry)), List.of(entry));
    }

    /**
     * Sends the {@code REMOVE} inline, with no scheduling. The plugin already counts as disabled
     * during {@code onDisable}, so {@link #collision} would send nothing, and on Folia a disabled
     * plugin's entity tasks never run: {@code execute} wraps them in an {@code isEnabled} check and
     * {@code run} throws.
     *
     * <p>Sending is a write to the viewer's connection, which any thread may do. Only the scoreboard
     * read needs the viewer's own thread, so a viewer another thread owns (everyone, on Folia) gets
     * the {@code REMOVE} unconditionally, which a client without the team logs and ignores.
     */
    @Override
    public void clearCollisionNow(final String entry) {
        final ScoreboardManager manager = Bukkit.getScoreboardManager();
        if (manager == null) {
            return;
        }
        final Scoreboard main = manager.getMainScoreboard();
        for (final Player viewer : Bukkit.getOnlinePlayers()) {
            if (PacketHooks.ACTIVE && (!plugin.getServer().isOwnedByCurrentRegion(viewer)
                || viewer.getScoreboard() != main)) {
                send(viewer, remove(entry));
            }
        }
    }

    private static WrapperPlayServerTeams remove(final String entry) {
        return new WrapperPlayServerTeams(TEAM_PREFIX + entry, WrapperPlayServerTeams.TeamMode.REMOVE,
            (WrapperPlayServerTeams.ScoreBoardTeamInfo) null);
    }

    private static void send(final Player viewer, final WrapperPlayServerTeams packet) {
        try {
            PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, packet);
        } catch (final LinkageError | RuntimeException e) {
            // A PacketEvents build that does not match this server writes a malformed packet rather
            // than failing cleanly. Losing client-side collision is survivable; killing the global
            // region thread is not, so the layer stands itself down.
            PacketHooks.uninstall();
        }
    }

    /**
     * A client can only hold a player in one team, so this assignment replaces whatever team the
     * viewer's scoreboard had them in. Carrying that team's prefix, suffix and colour across keeps
     * the nametag the other plugin drew, instead of blanking it.
     */
    private static WrapperPlayServerTeams.ScoreBoardTeamInfo info(final @Nullable Team existing) {
        if (existing == null) {
            return new WrapperPlayServerTeams.ScoreBoardTeamInfo(
                Component.empty(), null, null,
                WrapperPlayServerTeams.NameTagVisibility.ALWAYS,
                WrapperPlayServerTeams.CollisionRule.NEVER,
                NamedTextColor.WHITE,
                WrapperPlayServerTeams.OptionData.ALL);
        }
        final NamedTextColor color = NamedTextColor.namedColor(existing.color().value());
        return new WrapperPlayServerTeams.ScoreBoardTeamInfo(
            existing.displayName(), existing.prefix(), existing.suffix(),
            WrapperPlayServerTeams.NameTagVisibility.ALWAYS,
            WrapperPlayServerTeams.CollisionRule.NEVER,
            color == null ? NamedTextColor.WHITE : color,
            WrapperPlayServerTeams.OptionData.ALL);
    }
}

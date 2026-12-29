package com.tricrotism.uworldguard.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.ScoreBoardTeamInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.TeamMode;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Publishes {@code disable-collision} to the clients the server-side scoreboard team cannot reach, and
 * owns the {@link LungeGate} registration.
 *
 * <p>uWorldGuard puts no-collision players in a team on the <em>main</em> scoreboard, which the
 * server itself consults. A player whom another plugin has moved to a per-player scoreboard never
 * receives that team, and collision is predicted on every client — so their client keeps pushing.
 * This sends them the team directly.
 *
 * <p>Every client gets one team for all the players its scoreboard has no team for, and a team per
 * player for the others, so each keeps the nametag it had. {@link ClientTeams} holds what each client
 * was sent.
 *
 * <p>Once the first team goes out, or from the start after a hot swap, this also listens to outgoing
 * team packets. Holding a player takes them out of the team the server or another plugin put them in,
 * and a client told to remove a player from a team they are not in disconnects.
 *
 * <p>The same listener drops everything about the team {@link #hideTeam} names, which only the server
 * itself reads.
 */
@NullMarked
public final class PacketSink implements PacketHooks.Sink, PacketListener {

    private final Plugin plugin;
    private final String prefix = "uwg_nc" + Long.toString(System.currentTimeMillis(), Character.MAX_RADIX);
    /**
     * By connection, so a player who rejoins starts with nothing. Dropped when the connection closes.
     */
    private final Map<Object, ClientTeams> clients = new ConcurrentHashMap<>();
    private volatile boolean closed;
    private volatile @Nullable String hidden;

    private PacketSink(final Plugin plugin) {
        this.plugin = plugin;
    }

    private static volatile @Nullable PacketListenerCommon lungeGate;
    private static volatile @Nullable PacketListenerCommon teamListener;

    /**
     * Arms {@link PacketHooks} and registers the {@link LungeGate}. Only called once uWorldGuard has
     * seen the PacketEvents plugin, so this class is never loaded on a server without it.
     */
    public static void install(final Plugin plugin) {
        lungeGate = PacketEvents.getAPI().getEventManager().registerListener(new LungeGate(), PacketListenerPriority.NORMAL);
        final PacketSink sink = new PacketSink(plugin);
        sink.adopt();
        PacketHooks.install(sink);
    }

    /**
     * Watches the connections already open, which is none at startup. After a hot swap the copy before
     * this one may have taken players out of a team that only another plugin knows about.
     */
    private void adopt() {
        for (final Player viewer : Bukkit.getOnlinePlayers()) {
            final Object channel = PacketEvents.getAPI().getPlayerManager().getChannel(viewer);
            if (channel != null) {
                watch();
                client(channel);
            }
        }
    }

    private void watch() {
        if (teamListener == null) {
            teamListener = PacketEvents.getAPI().getEventManager().registerListener(this, PacketListenerPriority.MONITOR);
        }
    }

    /**
     * Null once the connection has closed.
     */
    private @Nullable ClientTeams client(final Object channel) {
        final ClientTeams client = clients.computeIfAbsent(channel, opened -> new ClientTeams(opened, prefix));
        // the disconnect may already have been handled
        if (!ChannelHelper.isOpen(channel)) {
            clients.remove(channel);
            return null;
        }
        return client;
    }

    /**
     * Idempotent, and safe on a server that never installed one.
     */
    public static void uninstall() {
        PacketHooks.uninstall();
        final PacketListenerCommon gate = lungeGate;
        lungeGate = null;
        unregister(gate);
        final PacketListenerCommon teams = teamListener;
        teamListener = null;
        unregister(teams);
        PacketHooks.clearLunges();
    }

    private static void unregister(final @Nullable PacketListenerCommon listener) {
        if (listener != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(listener);
        }
    }

    /**
     * Brings every client that needs it up to date, in one task per viewer.
     *
     * <p>It goes to all viewers off the main scoreboard, and to every viewer when {@code everyone} is
     * set (Folia, where the main-scoreboard team cannot be created), not just to the players who
     * crossed: each client predicts collision for <em>its own</em> player, so a bystander who does not
     * know someone is uncollidable keeps pushing themselves off them and rubber-bands against a server
     * that disagrees.
     *
     * <p>A client that has not been sent the players already inside (it joined since, or its player
     * moved to another scoreboard) gets all of {@code inside} instead of only {@code entered}.
     *
     * <p>Players are passed by name rather than as a {@link Player}, because the caller has the names
     * on the thread that owns each player and this runs on the global one.
     *
     * <p>Which scoreboard a viewer is on, and what teams it has, are that viewer's own state, so they
     * are read on the thread that owns the viewer: here when this thread does, which is always so on
     * Paper, else in a task on their scheduler.
     */
    @Override
    public void collision(final List<String> entered, final List<String> left, final List<String> inside,
        final boolean everyone) {
        final ScoreboardManager manager = Bukkit.getScoreboardManager();
        if (manager == null || !plugin.isEnabled()) {
            return;
        }
        watch();
        final Scoreboard main = manager.getMainScoreboard();
        final boolean unchanged = entered.isEmpty() && left.isEmpty();
        for (final Player viewer : Bukkit.getOnlinePlayers()) {
            if (plugin.getServer().isOwnedByCurrentRegion(viewer)) {
                update(viewer, main, entered, left, inside, everyone);
            } else if (!unchanged || !everyone || !upToDate(viewer)) {
                viewer.getScheduler().run(plugin,
                    _ -> update(viewer, main, entered, left, inside, everyone), null);
            }
        }
    }

    private boolean upToDate(final Player viewer) {
        final Object channel = PacketEvents.getAPI().getPlayerManager().getChannel(viewer);
        final ClientTeams client = channel == null ? null : clients.get(channel);
        return client != null && client.board != null;
    }

    /**
     * Reads the viewer's scoreboard, then hands the packets to their connection's event loop.
     */
    private void update(final Player viewer, final Scoreboard main, final List<String> entered,
        final List<String> left, final List<String> inside, final boolean everyone) {
        final Scoreboard board = viewer.getScoreboard();
        final boolean reached = !everyone && board == main;
        if (!PacketHooks.ACTIVE || (reached && clients.isEmpty())) {
            return;
        }
        final Object channel = PacketEvents.getAPI().getPlayerManager().getChannel(viewer);
        if (channel == null) {
            return;
        }
        if (reached) {
            final ClientTeams moved = clients.get(channel);
            if (moved != null && moved.board != null && moved.board != main) {
                moved.board = main;
                run(channel, () -> moved.clear(Map.of()));
            }
            return;
        }
        final ClientTeams client = client(channel);
        if (client == null) {
            return;
        }
        final List<String> missing = client.board == board ? entered : inside;
        client.board = board;
        if (missing.isEmpty() && left.isEmpty()) {
            return;
        }
        final Map<String, String> homes = homes(board, left);
        final Map<String, ScoreBoardTeamInfo> looks = new HashMap<>();
        if (!board.getTeams().isEmpty()) {
            for (final String entry : missing) {
                final Team team = board.getEntryTeam(entry);
                if (team != null) {
                    looks.put(entry, look(team));
                }
            }
        }
        run(channel, () -> {
            if (!closed) {
                client.update(left, homes, missing, looks);
            }
        });
    }

    private static Map<String, String> homes(final Scoreboard board, final Collection<String> entries) {
        if (entries.isEmpty() || board.getTeams().isEmpty()) {
            return Map.of();
        }
        final Map<String, String> homes = new HashMap<>();
        for (final String entry : entries) {
            final Team team = board.getEntryTeam(entry);
            if (team != null) {
                homes.put(entry, team.getName());
            }
        }
        return homes;
    }

    /**
     * Queues the withdrawal with no Bukkit scheduling. The plugin already counts as disabled during
     * {@code onDisable}, so {@link #collision} would send nothing, and on Folia a disabled plugin's
     * entity tasks never run.
     *
     * <p>Only the scoreboard read needs the viewer's own thread, so a viewer another thread owns
     * (everyone, on Folia) loses the teams without being put back in the ones on their scoreboard.
     */
    @Override
    public void clearCollision(final List<String> inside) {
        closed = true;
        final PacketListenerCommon listener = teamListener;
        teamListener = null;
        // team packets already queued ahead of a withdrawal still need the listener
        final AtomicInteger waiting = new AtomicInteger(1);
        for (final Player viewer : Bukkit.getOnlinePlayers()) {
            final Object channel = PacketEvents.getAPI().getPlayerManager().getChannel(viewer);
            final ClientTeams client = channel == null ? null : clients.get(channel);
            if (client != null) {
                final Map<String, String> homes = plugin.getServer().isOwnedByCurrentRegion(viewer)
                    ? homes(viewer.getScoreboard(), inside) : Map.of();
                waiting.incrementAndGet();
                run(channel, () -> {
                    try {
                        client.clear(homes);
                    } finally {
                        // after a hot swap this connection belongs to the next copy's listener
                        clients.remove(channel);
                        if (waiting.decrementAndGet() == 0) {
                            unregister(listener);
                        }
                    }
                });
            }
        }
        if (waiting.decrementAndGet() == 0) {
            unregister(listener);
        }
    }

    @Override
    public void hideTeam(final String name) {
        hidden = name;
        watch();
    }

    /**
     * The team a passing packet is about, without decoding the rest: a tab plugin can send a team packet
     * per player to every viewer.
     */
    private static String teamName(final PacketSendEvent event) {
        if (event.getLastUsedWrapper() instanceof WrapperPlayServerTeams decoded) {
            return decoded.getTeamName();
        }
        final Object buffer = event.getByteBuf();
        final int start = ByteBufHelper.readerIndex(buffer);
        try {
            return new PacketWrapper<>(event, false).readString();
        } finally {
            ByteBufHelper.readerIndex(buffer, start);
        }
    }

    private static void run(final Object channel, final Runnable packets) {
        try {
            ChannelHelper.runInEventLoop(channel, () -> {
                try {
                    packets.run();
                } catch (final LinkageError | RuntimeException e) {
                    // A PacketEvents build that does not match this server writes a malformed packet rather
                    // than failing cleanly. Losing client-side collision is survivable, so the layer
                    // stands itself down.
                    PacketHooks.uninstall();
                }
            });
        } catch (final LinkageError | RuntimeException e) {
            PacketHooks.uninstall();
        }
    }

    /**
     * Runs on the connection's event loop for every packet, so it returns on a packet type compare.
     */
    @Override
    public void onPacketSend(final PacketSendEvent event) {
        final boolean teams = event.getPacketType() == PacketType.Play.Server.TEAMS;
        if (!teams && event.getPacketType() != PacketType.Play.Server.JOIN_GAME) {
            return;
        }
        final String secret = hidden;
        if (teams && secret != null && secret.equals(teamName(event))) {
            event.setCancelled(true);
            return;
        }
        final ClientTeams client = clients.get(event.getChannel());
        if (client == null) {
            return;
        }
        if (!teams) {
            client.forget();
        } else if (!client.writing() && !event.isCancelled()) {
            onForeignTeam(event, client);
        }
    }

    /**
     * Keeps a team packet that is not ours from disconnecting the client. A player we hold is not in
     * the team the packet names, so they are dropped from a {@code REMOVE_ENTITIES}. The others may be
     * in no team at all, since we took and released them, so they are added to that team first. That
     * changes nothing for a player already in it.
     */
    private static void onForeignTeam(final PacketSendEvent event, final ClientTeams client) {
        final PacketWrapper<?> previous = event.getLastUsedWrapper();
        final WrapperPlayServerTeams packet;
        try {
            packet = new WrapperPlayServerTeams(event);
        } catch (final LinkageError | RuntimeException e) {
            event.setLastUsedWrapper(previous);
            return;
        }
        final Collection<String> entries = packet.getPlayers();
        switch (packet.getTeamMode()) {
            case CREATE, ADD_ENTITIES -> client.taken(entries);
            case REMOVE_ENTITIES -> {
                final List<String> others = client.notHeld(entries);
                if (others.isEmpty()) {
                    event.setCancelled(true);
                    return;
                }
                event.getUser().writePacketSilently(new WrapperPlayServerTeams(packet.getTeamName(),
                    TeamMode.ADD_ENTITIES, (ScoreBoardTeamInfo) null, others));
                if (others.size() < entries.size()) {
                    packet.setPlayers(others);
                    event.markForReEncode(true);
                    return;
                }
            }
            default -> {
            }
        }
        event.setLastUsedWrapper(previous);
    }

    @Override
    public void onUserDisconnect(final UserDisconnectEvent event) {
        clients.remove(event.getUser().getChannel());
    }

    /**
     * A client can only hold a player in one team, so ours replaces whatever team the viewer's
     * scoreboard had them in. Carrying that team's prefix, suffix and colour across keeps the nametag
     * the other plugin drew, instead of blanking it.
     */
    private static ScoreBoardTeamInfo look(final Team team) {
        final NamedTextColor color = team.hasColor() ? NamedTextColor.namedColor(team.color().value()) : null;
        return ClientTeams.info(team.displayName(), team.prefix(), team.suffix(),
            color == null ? NamedTextColor.WHITE : color, WrapperPlayServerTeams.OptionData.ALL);
    }
}

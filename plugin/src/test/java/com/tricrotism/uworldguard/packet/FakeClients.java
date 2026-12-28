package com.tricrotism.uworldguard.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.injector.ChannelInjector;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.NettyManager;
import com.github.retrooper.packetevents.netty.channel.ChannelOperator;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.ScoreBoardTeamInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.TeamMode;
import io.github.retrooper.packetevents.impl.netty.buffer.ByteBufAllocationOperatorImpl;
import io.github.retrooper.packetevents.impl.netty.buffer.ByteBufOperatorImpl;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

/**
 * A PacketEvents API whose connections are in memory. Each has an event loop that runs when told to,
 * and a client that applies team packets the way {@code ClientPacketListener} does.
 */
final class FakeClients extends PacketEventsAPI<Object> {

    final Map<UUID, Connection> connections = new HashMap<>();
    private @Nullable Connection draining;

    static FakeClients install() {
        final FakeClients clients = new FakeClients();
        PacketEvents.setAPI(clients);
        PacketType.prepare();
        return clients;
    }

    Connection connect(final Player player) {
        final Connection connection = new Connection(player);
        connections.put(player.getUniqueId(), connection);
        return connection;
    }

    void disconnect(final Player player) {
        final Connection connection = connections.remove(player.getUniqueId());
        connection.open = false;
        getEventManager().callEvent(new UserDisconnectEvent(connection.user));
    }

    void drain() {
        connections.values().forEach(Connection::drain);
    }

    final class Connection {
        final User user;
        final Queue<Runnable> loop = new ArrayDeque<>();
        final Client client = new Client();
        boolean open = true;

        private Connection(final Player player) {
            user = new User(this, ConnectionState.PLAY, ClientVersion.V_1_21_11,
                new UserProfile(player.getUniqueId(), player.getName()));
        }

        void drain() {
            draining = this;
            for (Runnable next = loop.poll(); next != null; next = loop.poll()) {
                next.run();
            }
            draining = null;
        }

        /**
         * A team packet from the server or another plugin, queued like any write from another thread.
         */
        void server(final String team, final TeamMode mode, final @Nullable ScoreBoardTeamInfo info,
            final Collection<String> entries) {
            final WrapperPlayServerTeams packet = new WrapperPlayServerTeams(team, mode, info, List.copyOf(entries));
            loop.add(() -> pass(PacketType.Play.Server.TEAMS, packet));
        }

        /**
         * The client was sent back to configuration and logs in again on the same connection.
         */
        void restart() {
            loop.add(() -> {
                pass(PacketType.Play.Server.JOIN_GAME, null);
                client.teams.clear();
                client.teamOf.clear();
            });
        }

        private void pass(final PacketTypeCommon type, final @Nullable WrapperPlayServerTeams packet) {
            final SendEvent event = new SendEvent(type, this);
            event.setLastUsedWrapper(packet);
            event.markForReEncode(true);
            getEventManager().callEvent(event);
            if (packet != null && !event.isCancelled()) {
                client.handle((WrapperPlayServerTeams) event.getLastUsedWrapper());
            }
        }
    }

    private static final class SendEvent extends PacketSendEvent {
        private SendEvent(final PacketTypeCommon type, final Connection connection) {
            super(0, type, ServerVersion.V_1_21_11, connection, connection.user, null, null);
        }
    }

    /**
     * The team half of the client's {@code Scoreboard} and {@code ClientPacketListener}, the same in
     * 1.21.11, 26.2, 26.3 and 26.4.
     */
    static final class Client {
        final Map<String, @Nullable ScoreBoardTeamInfo> teams = new HashMap<>();
        final Map<String, String> teamOf = new HashMap<>();
        final List<String> fatal = new ArrayList<>();
        int duplicates;
        int packets;

        void handle(final WrapperPlayServerTeams packet) {
            packets++;
            final String team = packet.getTeamName();
            final TeamMode mode = packet.getTeamMode();
            if (mode == TeamMode.CREATE) {
                if (teams.containsKey(team)) {
                    duplicates++;
                }
            } else if (!teams.containsKey(team)) {
                return;
            }
            if (mode == TeamMode.CREATE || mode == TeamMode.UPDATE) {
                teams.put(team, packet.getTeamInfo().orElse(null));
            }
            switch (mode) {
                case CREATE, ADD_ENTITIES -> packet.getPlayers().forEach(entry -> teamOf.put(entry, team));
                case REMOVE_ENTITIES -> {
                    for (final String entry : packet.getPlayers()) {
                        if (!team.equals(teamOf.get(entry))) {
                            fatal.add(entry + " is not in " + team + " but in " + teamOf.get(entry));
                        } else {
                            teamOf.remove(entry);
                        }
                    }
                }
                case REMOVE -> {
                    teams.remove(team);
                    teamOf.values().removeIf(team::equals);
                }
                default -> {
                }
            }
        }

        boolean noCollision(final String entry) {
            final ScoreBoardTeamInfo info = teams.get(teamOf.get(entry));
            return info != null && info.getCollisionRule() == WrapperPlayServerTeams.CollisionRule.NEVER;
        }

        String prefix(final String entry) {
            final ScoreBoardTeamInfo info = teams.get(teamOf.get(entry));
            return info == null ? "" : PlainTextComponentSerializer.plainText().serialize(info.getPrefix());
        }

        Set<String> ours() {
            final Set<String> ours = new HashSet<>(teams.keySet());
            ours.removeIf(team -> !team.startsWith("uwg_nc"));
            return ours;
        }
    }

    @SuppressWarnings("unchecked")
    static <T> T proxy(final Class<T> type, final InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) ->
            switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == args[0];
                case "toString" -> type.getSimpleName();
                default -> handler.invoke(self, method, args);
            });
    }

    private final PlayerManager players = proxy(PlayerManager.class, (_, method, args) -> {
        final Connection connection = connections.get(((Player) args[0]).getUniqueId());
        switch (method.getName()) {
            case "getChannel" -> {
                return connection;
            }
            case "sendPacket", "writePacket" -> write(connection, args[1]);
            default -> throw new UnsupportedOperationException(method.getName());
        }
        return null;
    });

    private final ProtocolManager protocol = proxy(ProtocolManager.class, (_, method, args) -> {
        switch (method.getName()) {
            case "sendPacket", "writePacket", "sendPacketSilently", "writePacketSilently" ->
                write((Connection) args[0], args[1]);
            default -> throw new UnsupportedOperationException(method.getName());
        }
        return null;
    });

    /**
     * Written at once from the event loop, else queued behind what is already there.
     */
    private void write(final @Nullable Connection connection, final Object packet) {
        if (connection != null && connection.open) {
            if (draining == connection) {
                connection.client.handle((WrapperPlayServerTeams) packet);
            } else {
                connection.loop.add(() -> connection.client.handle((WrapperPlayServerTeams) packet));
            }
        }
    }

    private final ChannelOperator channels = proxy(ChannelOperator.class, (_, method, args) -> {
        final Connection connection = (Connection) args[0];
        return switch (method.getName()) {
            case "isOpen" -> connection.open;
            case "flush" -> null;
            case "runInEventLoop" -> {
                connection.loop.add((Runnable) args[1]);
                yield null;
            }
            default -> throw new UnsupportedOperationException(method.getName());
        };
    });

    private final NettyManager netty = proxy(NettyManager.class, (_, method, _) -> switch (method.getName()) {
        case "getChannelOperator" -> channels;
        case "getByteBufOperator" -> new ByteBufOperatorImpl();
        default -> new ByteBufAllocationOperatorImpl();
    });

    private final ServerManager server = proxy(ServerManager.class, (_, _, _) -> ServerVersion.V_1_21_11);

    @Override
    public void load() {
    }

    @Override
    public boolean isLoaded() {
        return true;
    }

    @Override
    public void init() {
    }

    @Override
    public boolean isInitialized() {
        return true;
    }

    @Override
    public void terminate() {
    }

    @Override
    public boolean isTerminated() {
        return false;
    }

    @Override
    public Object getPlugin() {
        return this;
    }

    @Override
    public ServerManager getServerManager() {
        return server;
    }

    @Override
    public ProtocolManager getProtocolManager() {
        return protocol;
    }

    @Override
    public PlayerManager getPlayerManager() {
        return players;
    }

    @Override
    public NettyManager getNettyManager() {
        return netty;
    }

    @Override
    public ChannelInjector getInjector() {
        throw new UnsupportedOperationException();
    }
}

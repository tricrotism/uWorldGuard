package com.tricrotism.uworldguard.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.ScoreBoardTeamInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.TeamMode;
import com.tricrotism.uworldguard.service.CollisionService;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What {@code disable-collision} leaves on each client, by replaying every team packet through the
 * client's own rules. A client told to remove a player from a team they are not in disconnects.
 */
class CollisionPacketsTest {

    private static final int RESYNC = 41;

    private ServerMock server;
    private PluginMock plugin;
    private FakeClients clients;
    private CollisionService collision;
    private boolean ownsViewers;

    @BeforeEach
    void setUp() {
        start();
    }

    @AfterEach
    void tearDown() {
        stop();
    }

    private void start() {
        ownsViewers = true;
        server = MockBukkit.mock(new Server());
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        clients = FakeClients.install();
        PacketSink.install(plugin);
        collision = new CollisionService(plugin);
    }

    private void stop() {
        collision.shutdown();
        PacketSink.uninstall();
        clients.drain();
        PacketEvents.setAPI(null);
        MockBukkit.unmock();
    }

    /**
     * MockBukkit cannot cancel a global region task, nor act as a server where the global thread owns
     * nobody.
     */
    private final class Server extends ServerMock {
        @Override
        public GlobalRegionScheduler getGlobalRegionScheduler() {
            return FakeClients.proxy(GlobalRegionScheduler.class, (_, method, args) -> {
                if (method.getName().equals("execute")) {
                    getScheduler().runTask((Plugin) args[0], (Runnable) args[1]);
                    return null;
                }
                @SuppressWarnings("unchecked")
                final Consumer<ScheduledTask> work = (Consumer<ScheduledTask>) args[1];
                final BukkitTask[] running = new BukkitTask[1];
                final ScheduledTask task = FakeClients.proxy(ScheduledTask.class, (_, _, _) -> {
                    running[0].cancel();
                    return ScheduledTask.CancelledState.CANCELLED_BY_CALLER;
                });
                running[0] = getScheduler().runTaskTimer((Plugin) args[0], () -> work.accept(task),
                    (long) args[2], (long) args[3]);
                return task;
            });
        }

        @Override
        public boolean isOwnedByCurrentRegion(final Entity entity) {
            return ownsViewers;
        }
    }

    /**
     * What Folia and Canvas switch to when the main scoreboard refuses the team.
     */
    private void packetsOnly() {
        try {
            final Field field = CollisionService.class.getDeclaredField("packetsOnly");
            field.setAccessible(true);
            field.set(collision, true);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private PlayerMock join(final String name) {
        final PlayerMock player = new PlayerMock(server, name,
            UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)));
        server.addPlayer(player);
        clients.connect(player);
        return player;
    }

    private PlayerMock joinOnOwnBoard(final String name) {
        final PlayerMock player = join(name);
        player.setScoreboard(server.getScoreboardManager().getNewScoreboard());
        return player;
    }

    private void quit(final PlayerMock player) {
        collision.set(player, false);
        clients.disconnect(player);
        player.disconnect();
    }

    private void ticks(final int ticks) {
        server.getScheduler().performTicks(ticks);
        clients.drain();
    }

    private FakeClients.Client client(final Player player) {
        return clients.connections.get(player.getUniqueId()).client;
    }

    private static ScoreBoardTeamInfo info(final Team team) {
        return new ScoreBoardTeamInfo(team.displayName(), team.prefix(), team.suffix(),
            WrapperPlayServerTeams.NameTagVisibility.ALWAYS, WrapperPlayServerTeams.CollisionRule.ALWAYS,
            NamedTextColor.WHITE, WrapperPlayServerTeams.OptionData.ALL);
    }

    /**
     * A team on the viewer's own scoreboard, sent to them the way the server does.
     */
    private Team team(final Player viewer, final String name, final String... entries) {
        final Team team = viewer.getScoreboard().registerNewTeam(name);
        team.prefix(Component.text(name + " "));
        for (final String entry : entries) {
            team.addEntry(entry);
        }
        clients.connections.get(viewer.getUniqueId()).server(name, TeamMode.CREATE, info(team), List.of(entries));
        return team;
    }

    private void assertHealthy(final Player viewer) {
        assertEquals(List.of(), client(viewer).fatal, "the client disconnected");
        assertEquals(0, client(viewer).duplicates, "a team was created twice");
    }

    @Test
    void aTeamWithoutAColourDoesNotStopTheViewerGettingTheState() {
        final PlayerMock viewer = joinOnOwnBoard("viewer");
        final PlayerMock walker = join("walker");
        team(viewer, "VIP", "walker");

        collision.set(walker, true);
        ticks(2);

        assertTrue(client(viewer).noCollision("walker"));
        assertEquals("VIP ", client(viewer).prefix("walker"));
        assertHealthy(viewer);
    }

    @Test
    void leavingGivesBackTheNametagOfTheViewersOwnScoreboard() {
        final PlayerMock viewer = joinOnOwnBoard("viewer");
        final PlayerMock walker = join("walker");
        team(viewer, "VIP", "walker").color(NamedTextColor.GOLD);

        collision.set(walker, true);
        ticks(2);
        collision.set(walker, false);
        ticks(2);

        assertFalse(client(viewer).noCollision("walker"));
        assertEquals("VIP ", client(viewer).prefix("walker"));
        assertHealthy(viewer);
    }

    @Test
    void aLateJoinerOnTheirOwnScoreboardIsToldWhoIsInside() {
        final PlayerMock walker = join("walker");
        collision.set(walker, true);
        ticks(2);

        final PlayerMock viewer = joinOnOwnBoard("viewer");
        ticks(RESYNC);

        assertTrue(client(viewer).noCollision("walker"));
    }

    @Test
    void aViewerMovedToTheirOwnScoreboardIsToldWhoIsInside() {
        final PlayerMock walker = join("walker");
        final PlayerMock viewer = join("viewer");
        collision.set(walker, true);
        ticks(2);

        viewer.setScoreboard(server.getScoreboardManager().getNewScoreboard());
        ticks(RESYNC);

        assertTrue(client(viewer).noCollision("walker"));
    }

    @Test
    void aViewerWhoRejoinsBetweenTwoPassesIsToldWhoIsInside() {
        packetsOnly();
        final PlayerMock walker = join("walker");
        PlayerMock viewer = join("viewer");
        collision.set(walker, true);
        ticks(2);

        quit(viewer);
        viewer = join("viewer");
        ticks(RESYNC);

        assertTrue(client(viewer).noCollision("walker"));
    }

    /**
     * The server sends a removal from the team the player was in, but the client holds them in ours.
     */
    @Test
    void aPluginMovingAPlayerWhoIsInsideDoesNotDisconnectTheViewer() {
        final PlayerMock viewer = joinOnOwnBoard("viewer");
        final PlayerMock walker = join("walker");
        final Team vip = team(viewer, "VIP", "walker");
        vip.color(NamedTextColor.GOLD);
        collision.set(walker, true);
        ticks(2);

        vip.removeEntry("walker");
        clients.connections.get(viewer.getUniqueId()).server("VIP", TeamMode.REMOVE_ENTITIES, null, List.of("walker"));
        ticks(2);

        assertHealthy(viewer);
        assertTrue(client(viewer).noCollision("walker"));
    }

    @Test
    void aPluginRemovingAPlayerFromItsPacketTeamAfterTheyLeftDoesNotDisconnectTheViewer() {
        packetsOnly();
        final PlayerMock viewer = join("viewer");
        final PlayerMock walker = join("walker");
        final FakeClients.Connection connection = clients.connections.get(viewer.getUniqueId());
        connection.server("tab", TeamMode.CREATE, null, List.of("walker", "other"));
        collision.set(walker, true);
        ticks(2);
        collision.set(walker, false);
        ticks(2);

        connection.server("tab", TeamMode.REMOVE_ENTITIES, null, List.of("walker", "other"));
        ticks(2);

        assertHealthy(viewer);
        assertEquals(Map.of(), client(viewer).teamOf);
    }

    @Test
    void oneTickOfFlipsIsOneTeamPerViewer() {
        packetsOnly();
        final List<PlayerMock> crowd = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            crowd.add(join("p" + i));
        }
        crowd.forEach(player -> collision.set(player, true));
        ticks(2);
        for (final PlayerMock viewer : crowd) {
            assertEquals(1, client(viewer).packets);
            assertEquals(30, client(viewer).teamOf.size());
        }

        crowd.subList(0, 10).forEach(player -> collision.set(player, false));
        ticks(2);
        crowd.forEach(viewer -> assertEquals(20, client(viewer).teamOf.size()));
        crowd.forEach(viewer -> assertEquals(3, client(viewer).packets));

        crowd.forEach(player -> collision.set(player, false));
        ticks(2);
        for (final PlayerMock viewer : crowd) {
            assertEquals(4, client(viewer).packets);
            assertEquals(Map.of(), client(viewer).teams);
            assertHealthy(viewer);
        }
    }

    @Test
    void enteringAndLeavingInOneTickSendsNothing() {
        packetsOnly();
        final PlayerMock viewer = join("viewer");
        final PlayerMock walker = join("walker");

        collision.set(walker, true);
        collision.set(walker, false);
        ticks(RESYNC);

        assertEquals(0, client(viewer).packets);
    }

    @Test
    void aPlayerWhoQuitsBeforeTheFlushLeavesNothingBehind() {
        final PlayerMock viewer = joinOnOwnBoard("viewer");
        final PlayerMock walker = join("walker");

        collision.set(walker, true);
        quit(walker);
        ticks(RESYNC);

        assertEquals(0, client(viewer).packets);
        final Team team = server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nocollision");
        assertTrue(team == null || team.getEntries().isEmpty());
    }

    @Test
    void aPlayerRenamedInsideLeavesUnderTheNameTheyEnteredWith() {
        packetsOnly();
        final PlayerMock viewer = join("viewer");
        final PlayerMock walker = join("walker");
        collision.set(walker, true);
        ticks(2);

        walker.setName("renamed");
        collision.set(walker, true);
        collision.set(walker, false);
        ticks(2);

        assertEquals(Map.of(), client(viewer).teamOf);
        assertEquals(Set.of(), client(viewer).ours());
    }

    @Test
    void theSharedTeamDoesNotShowInvisiblePlayers() {
        packetsOnly();
        final PlayerMock viewer = join("viewer");
        collision.set(viewer, true);
        ticks(2);

        final ScoreBoardTeamInfo info = client(viewer).teams.get(client(viewer).teamOf.get("viewer"));
        assertNotNull(info);
        assertEquals(0, info.getOptionData().getByteValue() & 2);
    }

    /**
     * Random crowds, with every order of crossings, quits, rejoins, scoreboard changes, team moves by
     * another plugin (on the scoreboard and by packet only), logins on the same connection and hot
     * swaps. After things settle each client must hold what one team per player would have left it with.
     */
    @Test
    void randomSequencesNeverDisconnectAClientAndEndInTheRightState() {
        for (int seed = 0; seed < 1000; seed++) {
            if (seed > 0) {
                stop();
                start();
            }
            new Sequence(seed).run();
        }
    }

    private final class Sequence {
        private final int seed;
        private final Random random;
        private final boolean packetsOnly;
        private final Map<String, PlayerMock> online = new HashMap<>();
        private final Set<String> inside = new HashSet<>();
        private final Map<String, Boolean> flips = new HashMap<>();
        /**
         * Viewer to what their client should show for each player: a team name, or OURS and the prefix.
         */
        private final Map<String, Map<String, String>> expected = new HashMap<>();
        private final Set<String> current = new HashSet<>();
        private final Map<String, Map<String, String>> packetTeams = new HashMap<>();

        private Sequence(final int seed) {
            this.seed = seed;
            this.random = new Random(seed);
            this.packetsOnly = random.nextBoolean();
            ownsViewers = !packetsOnly || random.nextBoolean();
        }

        /**
         * With viewers on other threads their scoreboard is read a tick later than the reference reads
         * it, so only what must hold in any order is compared.
         */
        private void run() {
            if (packetsOnly) {
                packetsOnly();
            }
            for (int i = 0; i < 5; i++) {
                arrive("p" + i);
            }
            for (int step = 0; step < 60; step++) {
                step();
                if (random.nextInt(4) == 0) {
                    clients.connections.values().forEach(connection -> {
                        if (random.nextBoolean()) {
                            connection.drain();
                        }
                    });
                }
            }
            tick();
            settle();
            check();
            inside.clear();
            online.values().forEach(player -> collision.set(player, false));
            ticks(RESYNC);
            online.values().forEach(viewer ->
                assertEquals(Set.of(), client(viewer).ours(), "seed " + seed + " left a team on " + viewer.getName()));
        }

        private boolean own(final PlayerMock viewer) {
            return packetsOnly
                || viewer.getScoreboard() != server.getScoreboardManager().getMainScoreboard();
        }

        private void arrive(final String name) {
            final PlayerMock player = join(name);
            online.put(name, player);
            expected.put(name, new HashMap<>());
            packetTeams.put(name, new HashMap<>());
            current.remove(name);
            if (random.nextBoolean()) {
                player.setScoreboard(server.getScoreboardManager().getNewScoreboard());
            }
        }

        private void step() {
            final String name = "p" + random.nextInt(5);
            final PlayerMock player = online.get(name);
            final int choice = random.nextInt(100);
            if (player == null) {
                arrive(name);
            } else if (choice < 40) {
                final boolean enter = random.nextBoolean();
                if (enter ? inside.add(name) : inside.remove(name)) {
                    flips.put(name, enter);
                }
                collision.set(player, enter);
            } else if (choice < 60) {
                tick();
            } else if (choice < 72) {
                boardTeam(player, "p" + random.nextInt(5));
            } else if (choice < 82) {
                packetTeam(player, "p" + random.nextInt(5));
            } else if (choice < 88) {
                switchBoard(player);
            } else if (choice < 93) {
                if (inside.remove(name)) {
                    flips.put(name, false);
                }
                quit(player);
                online.remove(name);
            } else if (choice < 96) {
                restart(player);
            } else if (choice < 98) {
                settle();
            } else {
                swap();
            }
        }

        /**
         * Moves a player to another team on the viewer's scoreboard, or out of all of them.
         */
        private void boardTeam(final PlayerMock viewer, final String entry) {
            final Scoreboard board = viewer.getScoreboard();
            if (board == server.getScoreboardManager().getMainScoreboard()) {
                return;
            }
            final FakeClients.Connection connection = clients.connections.get(viewer.getUniqueId());
            final Map<String, String> state = expected.get(viewer.getName());
            final Team old = board.getEntryTeam(entry);
            if (old != null) {
                old.removeEntry(entry);
                connection.server(old.getName(), TeamMode.REMOVE_ENTITIES, null, List.of(entry));
                state.remove(entry, old.getName());
            }
            if (random.nextInt(3) > 0) {
                final String name = "T" + random.nextInt(3);
                Team team = board.getTeam(name);
                if (team == null) {
                    team = board.registerNewTeam(name);
                    team.prefix(Component.text(name + " "));
                    if (random.nextBoolean()) {
                        team.color(NamedTextColor.GOLD);
                    }
                    connection.server(name, TeamMode.CREATE, info(team), List.of());
                }
                team.addEntry(entry);
                connection.server(name, TeamMode.ADD_ENTITIES, null, List.of(entry));
                state.put(entry, name);
                packetTeams.get(viewer.getName()).remove(entry);
            }
        }

        /**
         * A tab plugin that sends teams the server knows nothing about.
         */
        private void packetTeam(final PlayerMock viewer, final String entry) {
            if (viewer.getScoreboard().getEntryTeam(entry) != null) {
                return;
            }
            final FakeClients.Connection connection = clients.connections.get(viewer.getUniqueId());
            final Map<String, String> state = expected.get(viewer.getName());
            final Map<String, String> sent = packetTeams.get(viewer.getName());
            final String old = sent.remove(entry);
            if (old == null) {
                final String name = "tab_" + entry;
                connection.server(name, TeamMode.REMOVE, null, List.of());
                connection.server(name, TeamMode.CREATE, null, List.of(entry));
                sent.put(entry, name);
                state.put(entry, name);
            } else {
                connection.server(old, TeamMode.REMOVE_ENTITIES, null, List.of(entry));
                state.remove(entry, old);
            }
        }

        private void switchBoard(final PlayerMock viewer) {
            final Scoreboard main = server.getScoreboardManager().getMainScoreboard();
            final Scoreboard from = viewer.getScoreboard();
            final Scoreboard to = from != main && random.nextBoolean()
                ? main : server.getScoreboardManager().getNewScoreboard();
            final FakeClients.Connection connection = clients.connections.get(viewer.getUniqueId());
            final Map<String, String> state = expected.get(viewer.getName());
            for (final Team team : from.getTeams()) {
                connection.server(team.getName(), TeamMode.REMOVE, null, List.of());
                state.values().removeIf(team.getName()::equals);
            }
            viewer.setScoreboard(to);
            if (to == main && !packetsOnly) {
                state.values().removeIf(shown -> shown.startsWith("OURS"));
            }
        }

        private void restart(final PlayerMock viewer) {
            clients.connections.get(viewer.getUniqueId()).restart();
            final Scoreboard board = viewer.getScoreboard();
            final Map<String, String> state = expected.get(viewer.getName());
            state.clear();
            packetTeams.get(viewer.getName()).clear();
            clients.connections.get(viewer.getUniqueId()).drain();
            current.remove(viewer.getName());
            for (final Team team : board.getTeams()) {
                if (team.getName().startsWith("T")) {
                    clients.connections.get(viewer.getUniqueId())
                        .server(team.getName(), TeamMode.CREATE, info(team), team.getEntries());
                    team.getEntries().forEach(entry -> state.put(entry, team.getName()));
                }
            }
        }

        private void swap() {
            tick();
            if (ownsViewers) {
                // what is still queued at a swap is never sent, so the reference would be ahead
                clients.drain();
            }
            collision.shutdown();
            PacketSink.uninstall();
            for (final Map.Entry<String, Map<String, String>> viewer : expected.entrySet()) {
                final PlayerMock player = online.get(viewer.getKey());
                if (player != null) {
                    release(player, viewer.getValue(), List.copyOf(viewer.getValue().keySet()));
                }
            }
            PacketSink.install(plugin);
            collision = new CollisionService(plugin);
            if (packetsOnly) {
                packetsOnly();
            }
            current.clear();
            boards.clear();
            for (final String name : inside) {
                collision.set(online.get(name), true);
                flips.put(name, true);
            }
        }

        private final Map<String, Scoreboard> boards = new HashMap<>();

        private void tick() {
            server.getScheduler().performTicks(1);
            if (!flips.isEmpty()) {
                final Set<String> entered = new HashSet<>();
                final Set<String> left = new HashSet<>();
                flips.forEach((name, enter) -> (enter ? entered : left).add(name));
                flips.clear();
                left.retainAll(applied);
                applied.removeAll(left);
                applied.addAll(entered);
                if (!entered.isEmpty() || !left.isEmpty()) {
                    publish(entered, left);
                }
            }
        }

        private final Set<String> applied = new HashSet<>();

        /**
         * What the one team per player this replaced would leave, with the nametag given back.
         */
        private void publish(final Set<String> entered, final Set<String> left) {
            for (final PlayerMock viewer : online.values()) {
                final Map<String, String> state = expected.get(viewer.getName());
                if (!own(viewer)) {
                    boards.put(viewer.getName(), viewer.getScoreboard());
                    current.remove(viewer.getName());
                    continue;
                }
                release(viewer, state, left);
                final boolean told = current.contains(viewer.getName())
                    && boards.get(viewer.getName()) == viewer.getScoreboard();
                for (final String entry : told ? entered : applied) {
                    final Team team = viewer.getScoreboard().getEntryTeam(entry);
                    final String shown = state.get(entry);
                    if (team == null && shown != null && shown.startsWith("OURS")) {
                        state.put(entry, "OURS");
                    } else {
                        state.put(entry, "OURS" + (team == null ? "" : team.getName() + " "));
                    }
                }
                current.add(viewer.getName());
                boards.put(viewer.getName(), viewer.getScoreboard());
            }
        }

        private void release(final PlayerMock viewer, final Map<String, String> state,
            final Iterable<String> left) {
            for (final String entry : left) {
                final String shown = state.get(entry);
                if (shown != null && shown.startsWith("OURS")) {
                    final Team home = viewer.getScoreboard().getEntryTeam(entry);
                    if (home == null) {
                        state.remove(entry);
                    } else {
                        state.put(entry, home.getName());
                    }
                }
            }
        }

        private void settle() {
            tick();
            server.getScheduler().performTicks(RESYNC + 1);
            if (!applied.isEmpty()) {
                publish(Set.of(), Set.of());
            }
            clients.drain();
        }

        private void check() {
            for (final PlayerMock viewer : online.values()) {
                final FakeClients.Client client = client(viewer);
                final String who = "seed " + seed + " viewer " + viewer.getName();
                assertEquals(List.of(), client.fatal, who + " disconnected");
                assertEquals(0, client.duplicates, who + " was sent a team twice");
                if (!own(viewer)) {
                    assertEquals(Set.of(), client.ours(), who + " is on the main scoreboard");
                    continue;
                }
                if (!ownsViewers) {
                    for (final String entry : List.of("p0", "p1", "p2", "p3", "p4")) {
                        assertTrue(inside.contains(entry) || !client.noCollision(entry), who + " still holds " + entry);
                    }
                    continue;
                }
                final Map<String, String> shown = new HashMap<>();
                client.teamOf.forEach((entry, team) -> shown.put(entry, client.noCollision(entry)
                    ? "OURS" + client.prefix(entry) : team));
                assertEquals(expected.get(viewer.getName()), shown, who);
            }
        }
    }
}

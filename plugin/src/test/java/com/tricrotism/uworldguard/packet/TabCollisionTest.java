package com.tricrotism.uworldguard.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.ScoreBoardTeamInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.TeamMode;
import com.tricrotism.uworldguard.service.CollisionService;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import me.neznamy.tab.api.TabAPI;
import me.neznamy.tab.api.TabPlayer;
import me.neznamy.tab.api.event.EventBus;
import me.neznamy.tab.api.event.EventHandler;
import me.neznamy.tab.api.event.TabEvent;
import me.neznamy.tab.api.event.player.PlayerLoadEvent;
import me.neznamy.tab.api.event.plugin.TabLoadEvent;
import me.neznamy.tab.api.nametag.NameTagManager;
import me.neznamy.tab.shared.features.nametags.NameTagPlayerData;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Team;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code disable-collision} beside a stand-in for the TAB plugin, on a server that takes packets only.
 * The stand-in has TAB's shape: a team per player sent to every client, changes queued for a thread of
 * its own, a rule that is lost with the player object, and a nametag manager that dies on reload.
 */
class TabCollisionTest {

    private static final int PASS = 41;
    private static final int SETTLE = 6 * PASS;
    private static final TabEvent TAB_LOADED = new TabLoadEvent() {};
    private static final TabEvent PLAYER_LOADED = new PlayerLoadEvent() {};

    private ServerMock server;
    private PluginMock plugin;
    private FakeClients clients;
    private CollisionService collision;
    private final Map<String, PlayerMock> online = new LinkedHashMap<>();
    private final Set<String> inside = new HashSet<>();
    private @Nullable FakeTab tab;
    private @Nullable PluginMock tabPlugin;
    private boolean ownsViewers;
    private @Nullable MethodHandle withoutLuckPerms;

    @BeforeEach
    void setUp() {
        begin();
    }

    @AfterEach
    void tearDown() {
        end();
    }

    private void begin() {
        ownsViewers = true;
        server = MockBukkit.mock(new Server());
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        clients = FakeClients.install();
        enableOurs();
    }

    private void end() {
        disableOurs();
        clients.drain();
        PacketEvents.setAPI(null);
        MockBukkit.unmock();
        TabAPI.instance = null;
        tab = null;
        tabPlugin = null;
        online.clear();
        inside.clear();
    }

    private void enableOurs() {
        PacketSink.install(plugin);
        collision = new CollisionService(plugin);
        packetsOnly(true);
        collision.start();
    }

    private void disableOurs() {
        collision.shutdown();
        PacketSink.uninstall();
    }

    private void packetsOnly(final boolean only) {
        try {
            final Field field = CollisionService.class.getDeclaredField("packetsOnly");
            field.setAccessible(true);
            field.set(collision, only);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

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
                if (method.getName().equals("runDelayed")) {
                    getScheduler().runTaskLater((Plugin) args[0], () -> work.accept(null), (long) args[2]);
                    return null;
                }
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
     * Public with a public {@code teamData}, as in TAB, where uWorldGuard reads it by name.
     */
    public static class FakePlayer implements TabPlayer {
        public final NameTagPlayerData teamData = new NameTagPlayerData();
        private final String name;
        private final FakeClients.Connection connection;
        private final Set<FakePlayer> registered = new HashSet<>();
        private boolean loaded;
        private @Nullable Boolean forced;

        FakePlayer(final String name, final FakeClients.Connection connection) {
            this.name = name;
            this.connection = connection;
        }

        @Override
        public boolean isLoaded() {
            return loaded;
        }
    }

    /**
     * A TAB player class with a public field of a type that is not installed, as TAB's has for LuckPerms.
     * It is generated, as no source with a missing type compiles.
     */
    private static MethodHandle playerWithAMissingFieldType() throws ReflectiveOperationException {
        final ClassDesc parent = ClassDesc.ofDescriptor(FakePlayer.class.descriptorString());
        final MethodTypeDesc arguments = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String,
            ClassDesc.ofDescriptor(FakeClients.Connection.class.descriptorString()));
        final byte[] code = ClassFile.of().build(
            ClassDesc.of(TabCollisionTest.class.getPackageName(), "PlayerWithoutLuckPerms"), type -> type
                .withFlags(ClassFile.ACC_PUBLIC)
                .withSuperclass(parent)
                .withField("luckPermsUser", ClassDesc.of("not.installed.User"), ClassFile.ACC_PUBLIC)
                .withMethodBody(ConstantDescs.INIT_NAME, arguments, ClassFile.ACC_PUBLIC, body -> body
                    .aload(0).aload(1).aload(2)
                    .invokespecial(parent, ConstantDescs.INIT_NAME, arguments)
                    .return_()));
        final MethodHandles.Lookup lookup = MethodHandles.lookup();
        return lookup.findConstructor(lookup.defineClass(code),
            MethodType.methodType(void.class, String.class, FakeClients.Connection.class));
    }

    /**
     * One enabled TAB. {@link #work} is what TAB's own threads have not done yet.
     */
    private final class FakeTab extends TabAPI {
        private final Queue<Runnable> work = new ArrayDeque<>();
        private final Map<String, FakePlayer> players = new LinkedHashMap<>();
        private final List<EventHandler<?>> handlers = new ArrayList<>();
        private @Nullable FakeManager manager;

        private final EventBus bus = new EventBus() {
            @Override
            public <E extends TabEvent> void register(final Class<E> type, final EventHandler<E> handler) {
                assertTrue(type == TabLoadEvent.class || type == PlayerLoadEvent.class);
                handlers.add(handler);
            }

            @Override
            public <E extends TabEvent> void unregister(final EventHandler<E> handler) {
                handlers.removeIf(registered -> registered == handler);
            }
        };

        @Override
        public @Nullable TabPlayer getPlayer(final String name) {
            return players.get(name);
        }

        @Override
        public @Nullable NameTagManager getNameTagManager() {
            return manager;
        }

        @Override
        public EventBus getEventBus() {
            return bus;
        }

        /**
         * uWorldGuard registers one handler, for TAB's load first and for players second.
         */
        private void fire(final TabEvent event) {
            if (!handlers.isEmpty()) {
                assertEquals(2, handlers.size());
                @SuppressWarnings("unchecked")
                final EventHandler<TabEvent> handler = (EventHandler<TabEvent>) handlers.getFirst();
                handler.handle(event);
            }
        }

        private void drain() {
            for (Runnable next = work.poll(); next != null; next = work.poll()) {
                next.run();
            }
        }

        /**
         * TAB tracks which teams each viewer has, so it never repeats one or changes one they lack.
         */
        private void send(final FakePlayer viewer, final FakePlayer target, final TeamMode mode) {
            final boolean valid = switch (mode) {
                case CREATE -> viewer.registered.add(target);
                case REMOVE -> viewer.registered.remove(target);
                default -> viewer.registered.contains(target);
            };
            if (valid) {
                viewer.connection.server(teamOf(target.name), mode, mode == TeamMode.REMOVE ? null : info(target),
                    mode == TeamMode.CREATE ? List.of(target.name) : List.of());
            }
        }

        private void sendAll(final FakePlayer target, final TeamMode mode) {
            players.values().forEach(viewer -> send(viewer, target, mode));
        }

        private FakePlayer player(final String name) {
            final FakeClients.Connection connection = clients.connections.get(online.get(name).getUniqueId());
            if (withoutLuckPerms == null) {
                return new FakePlayer(name, connection);
            }
            try {
                return (FakePlayer) withoutLuckPerms.invoke(name, connection);
            } catch (final Throwable e) {
                throw new AssertionError(e);
            }
        }

        private void join(final String name) {
            final FakePlayer player = player(name);
            work.add(() -> {
                players.put(name, player);
                if (manager != null) {
                    players.values().forEach(other -> {
                        if (other != player && !other.teamData.isDisabled()) {
                            send(player, other, TeamMode.CREATE);
                        }
                    });
                    sendAll(player, TeamMode.CREATE);
                }
                player.loaded = true;
                fire(PLAYER_LOADED);
            });
        }

        private void quit(final String name) {
            work.add(() -> {
                final FakePlayer player = players.remove(name);
                if (player != null && manager != null && !player.teamData.isDisabled()) {
                    sendAll(player, TeamMode.REMOVE);
                }
            });
        }

        private void condition(final String name, final boolean disabled) {
            work.add(() -> {
                final FakePlayer player = players.get(name);
                if (player == null || manager == null || player.teamData.condition == disabled) {
                    return;
                }
                final boolean had = !player.teamData.isDisabled();
                player.teamData.condition = disabled;
                final boolean has = !player.teamData.isDisabled();
                if (had != has) {
                    sendAll(player, has ? TeamMode.CREATE : TeamMode.REMOVE);
                }
            });
        }

        private void unload() {
            drain();
            if (manager != null) {
                manager.active = false;
                players.values().forEach(player -> {
                    if (!player.teamData.isDisabled()) {
                        sendAll(player, TeamMode.REMOVE);
                    }
                });
            }
            players.clear();
        }

        private void load(final boolean nametags) {
            manager = nametags ? new FakeManager(this) : null;
            online.keySet().forEach(name -> players.put(name, player(name)));
            if (nametags) {
                players.values().forEach(player -> sendAll(player, TeamMode.CREATE));
            }
            players.values().forEach(player -> {
                player.loaded = true;
                fire(PLAYER_LOADED);
            });
            fire(TAB_LOADED);
        }
    }

    private static final class FakeManager implements NameTagManager {
        private final FakeTab tab;
        private boolean active = true;

        private FakeManager(final FakeTab tab) {
            this.tab = tab;
        }

        private void queue(final Runnable change) {
            if (!active) {
                throw new IllegalStateException("discarded by a reload");
            }
            tab.work.add(change);
        }

        @Override
        public void setCollisionRule(final TabPlayer player, final Boolean collision) {
            final FakePlayer target = (FakePlayer) player;
            queue(() -> {
                assertTrue(target.loaded);
                if (target.forced != collision) {
                    target.forced = collision;
                    if (tab.players.get(target.name) == target && !target.teamData.isDisabled()) {
                        tab.sendAll(target, TeamMode.UPDATE);
                    }
                }
            });
        }

        @Override
        public boolean hasTeamHandlingPaused(final TabPlayer player) {
            return ((FakePlayer) player).teamData.paused;
        }

        @Override
        public void pauseTeamHandling(final TabPlayer player) {
            final FakePlayer target = (FakePlayer) player;
            queue(() -> {
                if (!target.teamData.paused) {
                    if (!target.teamData.isDisabled() && tab.players.get(target.name) == target) {
                        tab.sendAll(target, TeamMode.REMOVE);
                    }
                    target.teamData.paused = true;
                }
            });
        }

        @Override
        public void resumeTeamHandling(final TabPlayer player) {
            final FakePlayer target = (FakePlayer) player;
            queue(() -> {
                if (target.teamData.paused) {
                    target.teamData.paused = false;
                    if (!target.teamData.isDisabled() && tab.players.get(target.name) == target) {
                        tab.sendAll(target, TeamMode.CREATE);
                    }
                }
            });
        }
    }

    private static String teamOf(final String name) {
        return "tab_" + name;
    }

    private static ScoreBoardTeamInfo info(final FakePlayer player) {
        return new ScoreBoardTeamInfo(Component.empty(), Component.text("[" + player.name + "] "), Component.empty(),
            WrapperPlayServerTeams.NameTagVisibility.ALWAYS, Boolean.FALSE.equals(player.forced)
            ? WrapperPlayServerTeams.CollisionRule.NEVER : WrapperPlayServerTeams.CollisionRule.ALWAYS,
            NamedTextColor.WHITE, WrapperPlayServerTeams.OptionData.NONE);
    }

    private void enableTab(final boolean nametags) {
        tab = new FakeTab();
        TabAPI.instance = tab;
        tab.load(nametags);
        if (tabPlugin == null) {
            tabPlugin = MockBukkit.createMockPlugin("TAB");
        } else {
            server.getPluginManager().enablePlugin(tabPlugin);
        }
    }

    private void disableTab() {
        server.getPluginManager().disablePlugin(tabPlugin);
        tab.unload();
        tab = null;
    }

    private void reloadTab(final boolean nametags) {
        tab.unload();
        tab.load(nametags);
    }

    private PlayerMock join(final String name) {
        final PlayerMock player = new PlayerMock(server, name,
            UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)));
        server.addPlayer(player);
        clients.connect(player);
        online.put(name, player);
        if (tab != null) {
            tab.join(name);
        }
        return player;
    }

    private void quit(final String name) {
        final PlayerMock player = online.remove(name);
        inside.remove(name);
        collision.set(player, false);
        clients.disconnect(player);
        player.disconnect();
        if (tab != null) {
            tab.quit(name);
        }
    }

    private void cross(final String name, final boolean enter) {
        if (enter) {
            inside.add(name);
        } else {
            inside.remove(name);
        }
        collision.set(online.get(name), enter);
    }

    private void drain() {
        if (tab != null) {
            tab.drain();
        }
        clients.drain();
    }

    private void ticks(final int ticks) {
        for (int i = 0; i < ticks; i++) {
            server.getScheduler().performTicks(1);
            drain();
        }
    }

    private FakeClients.Client client(final Player player) {
        return clients.connections.get(player.getUniqueId()).client;
    }

    /**
     * On every client, everybody inside has no collision and nobody else, and everybody TAB draws is in
     * their TAB team.
     */
    private void check(final String what) {
        for (final PlayerMock viewer : online.values()) {
            final FakeClients.Client client = client(viewer);
            final String who = what + ", viewer " + viewer.getName();
            assertEquals(List.of(), client.fatal, who + " disconnected");
            assertEquals(0, client.duplicates, who + " was sent a team twice");
            boolean anyOurs = false;
            for (final String name : online.keySet()) {
                assertEquals(inside.contains(name), client.noCollision(name), who + " on " + name);
                final FakePlayer drawn = tab == null || tab.manager == null || !tab.manager.active ? null : tab.players.get(name);
                if (drawn != null && !drawn.teamData.isDisabled()) {
                    assertEquals(teamOf(name), client.teamOf.get(name), who + " lost the nametag of " + name);
                } else {
                    anyOurs |= inside.contains(name);
                }
            }
            if (!anyOurs) {
                assertEquals(Set.of(), client.ours(), who + " was left with a team of ours");
            }
        }
    }

    @Test
    void enteringAndLeavingKeepsTheNametagAndSendsNoTeamOfOurs() {
        enableTab(true);
        join("a");
        join("b");
        ticks(2);
        cross("a", true);
        ticks(2);
        check("inside");
        cross("a", false);
        ticks(2);
        check("left");
        assertNull(tab.players.get("a").forced, "the decision goes back to TAB");
    }

    @Test
    void withoutTabNothingIsAsked() {
        TabAPI.instance = null;
        join("a");
        cross("a", true);
        ticks(2);
        check("no TAB");
        assertEquals(1, client(online.get("a")).ours().size());
    }

    @Test
    void enteringAndLeavingInOneTickLeavesARuleSetByOthersAlone() {
        enableTab(true);
        join("a");
        ticks(2);
        tab.players.get("a").forced = true;
        cross("a", true);
        cross("a", false);
        ticks(2);
        assertEquals(true, tab.players.get("a").forced);
    }

    @Test
    void leavingAndEnteringBeforeTabWorksKeepsCollisionOff() {
        enableTab(true);
        join("a");
        ticks(2);
        cross("a", true);
        ticks(2);
        cross("a", false);
        server.getScheduler().performTicks(1);
        cross("a", true);
        server.getScheduler().performTicks(1);
        drain();
        check("in again");
    }

    @Test
    void aReloadKeepsCollisionOffWithinTwoTicks() {
        join("a");
        join("b");
        enableTab(true);
        cross("a", true);
        ticks(2);
        reloadTab(true);
        ticks(2);
        check("reloaded");
    }

    @Test
    void nametagsSwitchedOffAndOnMoveThePlayerToOurTeamAndBack() {
        join("a");
        join("b");
        enableTab(true);
        cross("a", true);
        ticks(2);
        reloadTab(false);
        ticks(2);
        check("nametags off");
        cross("b", true);
        ticks(2);
        check("entered with nametags off");
        reloadTab(true);
        ticks(2);
        check("nametags on");
        cross("a", false);
        cross("b", false);
        ticks(2);
        check("left");
    }

    @Test
    void tabComingLateAndGoingAwayIsFollowed() {
        join("a");
        join("b");
        cross("a", true);
        ticks(2);
        check("before TAB");
        enableTab(true);
        ticks(2);
        check("TAB came");
        disableTab();
        ticks(2);
        check("TAB went");
        enableTab(true);
        ticks(2);
        check("TAB came back");
        cross("a", false);
        ticks(2);
        check("left");
    }

    @Test
    void aTabThatCouldNotReadItsConfigIsGivenUpOn() {
        join("a");
        join("b");
        enableTab(true);
        cross("a", true);
        ticks(2);
        tab.unload();
        cross("b", true);
        ticks(SETTLE);
        check("broken config");
        tab.load(true);
        ticks(2);
        check("config repaired");
    }

    @Test
    void theDisableConditionIsNoticedByThePass() {
        enableTab(true);
        join("a");
        join("b");
        ticks(2);
        cross("a", true);
        ticks(2);
        tab.condition("a", true);
        ticks(PASS);
        check("condition met");
        tab.condition("a", false);
        ticks(PASS);
        check("condition no longer met");
    }

    /**
     * Without LuckPerms, listing the fields of TAB's player class fails.
     */
    @Test
    void withoutLuckPermsTabStillKeepsTheNametagAndItsConditionIsNoticed() throws ReflectiveOperationException {
        withoutLuckPerms = playerWithAMissingFieldType();
        assertThrows(NoClassDefFoundError.class, () -> withoutLuckPerms.type().returnType().getField("teamData"));
        theDisableConditionIsNoticedByThePass();
        cross("a", false);
        ticks(2);
        check("left");
        assertNull(tab.players.get("a").forced, "the decision goes back to TAB");
    }

    /**
     * TAB took the player out of our team and dropped them again before anyone looked.
     */
    @Test
    void aConditionThatFlipsBetweenTwoPassesDoesNotLoseOurTeam() {
        enableTab(true);
        join("a");
        join("b");
        ticks(2);
        tab.condition("a", true);
        ticks(1);
        cross("a", true);
        ticks(5);
        check("condition met");
        tab.condition("a", false);
        tab.condition("a", true);
        ticks(PASS);
        check("condition flipped twice");
        tab.condition("a", false);
        tab.condition("a", true);
        tab.drain();
        tab.unload();
        ticks(PASS);
        check("condition flipped twice before a broken config");
    }

    @Test
    void rejoiningInsideSetsTheRuleOnTheNewPlayer() {
        enableTab(true);
        join("a");
        join("b");
        ticks(2);
        cross("a", true);
        ticks(2);
        quit("a");
        join("a");
        cross("a", true);
        ticks(3);
        check("rejoined");
        assertEquals(false, tab.players.get("a").forced);
    }

    @Test
    void aTeamOfOursThatArrivesAfterTabsIsRepaired() {
        join("a");
        join("b");
        enableTab(false);
        ownsViewers = false;
        cross("a", true);
        server.getScheduler().performTicks(1);
        reloadTab(true);
        clients.drain();
        ticks(PASS);
        check("our team arrived last");
    }

    @Test
    void disablingWithPlayersInsideGivesThemBackAtOnce() {
        enableTab(true);
        join("a");
        join("b");
        ticks(2);
        cross("a", true);
        ticks(2);
        disableOurs();
        inside.clear();
        drain();
        check("disabled");
        assertEquals(List.of(), tab.handlers, "TAB still calls a disabled plugin");
        enableOurs();
        cross("a", true);
        ticks(2);
        check("hot swapped");
    }

    /**
     * An upgrade or crash on Paper leaves players in the saved main scoreboard's team.
     */
    @Test
    void playersLeftInTheSavedTeamAreFreedWhenTabHoldsEveryone() {
        packetsOnly(false);
        final Team saved = server.getScoreboardManager().getMainScoreboard().registerNewTeam("uwg_nocollision");
        saved.addEntry("ghost");
        enableTab(true);
        join("a");
        ticks(2);
        cross("a", true);
        ticks(2);
        assertEquals(Set.of(), saved.getEntries());
    }

    @Test
    void onPaperAPlayerTabDrawsIsNotInTheServersTeam() {
        packetsOnly(false);
        enableTab(true);
        join("a");
        ticks(2);
        cross("a", true);
        ticks(PASS);
        assertNull(server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nocollision"));
        tab.condition("a", true);
        ticks(PASS);
        assertTrue(server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nocollision").hasEntry("a"));
        tab.condition("a", false);
        ticks(PASS);
        assertFalse(server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nocollision").hasEntry("a"));
    }

    private Set<String> serverTeam(final String name) {
        final Team team = server.getScoreboardManager().getMainScoreboard().getTeam(name);
        if (team == null) {
            return Set.of();
        }
        assertEquals(Team.OptionStatus.NEVER, team.getOption(Team.Option.COLLISION_RULE));
        return team.getEntries();
    }

    /**
     * The server asks its own scoreboard whether a player pushes mobs, minecarts and boats.
     */
    @Test
    void onPaperTheServerKnowsWhoTabHolds() {
        packetsOnly(false);
        enableTab(true);
        join("a");
        ticks(2);
        cross("a", true);
        ticks(2);
        assertEquals(Set.of("a"), serverTeam("uwg_nopush"));
        reloadTab(true);
        ticks(PASS);
        assertEquals(Set.of("a"), serverTeam("uwg_nopush"));
        disableTab();
        ticks(PASS);
        assertEquals(Set.of(), serverTeam("uwg_nopush"));
        assertEquals(Set.of("a"), serverTeam("uwg_nocollision"));
        enableTab(true);
        ticks(PASS);
        assertEquals(Set.of("a"), serverTeam("uwg_nopush"));
        cross("a", false);
        ticks(2);
        assertEquals(Set.of(), serverTeam("uwg_nopush"));
        cross("a", true);
        ticks(2);
        disableOurs();
        assertNull(server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nopush"));
        enableOurs();
    }

    @Test
    void aPlayerInAnotherPluginsMainTeamStaysThere() {
        packetsOnly(false);
        enableTab(true);
        join("a");
        ticks(2);
        final Team red = server.getScoreboardManager().getMainScoreboard().registerNewTeam("red");
        red.addEntry("a");
        cross("a", true);
        ticks(PASS);
        assertTrue(red.hasEntry("a"));
        assertEquals(Set.of(), serverTeam("uwg_nopush"));
    }

    @Test
    void membersACrashLeftInTheHiddenTeamAreDropped() {
        packetsOnly(false);
        server.getScoreboardManager().getMainScoreboard().registerNewTeam("uwg_nopush").addEntry("ghost");
        enableTab(true);
        join("a");
        ticks(2);
        cross("a", true);
        ticks(2);
        assertEquals(Set.of("a"), serverTeam("uwg_nopush"));
    }

    /**
     * A player who was inside at the crash joins before anybody enters a region.
     */
    private void crashLeftoversGoBeforeAnyoneEnters(final boolean withTab) {
        packetsOnly(false);
        for (final String name : List.of("uwg_nopush", "uwg_nocollision")) {
            final Team saved = server.getScoreboardManager().getMainScoreboard().registerNewTeam(name);
            saved.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
            saved.addEntry(name.equals("uwg_nopush") ? "a" : "b");
        }
        if (withTab) {
            enableTab(true);
        }
        join("a");
        join("b");
        ticks(1);
        assertNull(server.getScoreboardManager().getMainScoreboard().getTeam("uwg_nopush"));
        assertEquals(Set.of(), serverTeam("uwg_nocollision"));
        cross("a", true);
        ticks(2);
        assertEquals(Set.of("a"), serverTeam(withTab ? "uwg_nopush" : "uwg_nocollision"));
        assertEquals(Set.of(), serverTeam(withTab ? "uwg_nocollision" : "uwg_nopush"));
    }

    @Test
    void crashLeftoversGoBeforeAnyoneEntersWithTab() {
        crashLeftoversGoBeforeAnyoneEnters(true);
    }

    @Test
    void crashLeftoversGoBeforeAnyoneEntersWithoutTab() {
        crashLeftoversGoBeforeAnyoneEnters(false);
    }

    @Test
    void aCleanStartMakesNoTeam() {
        packetsOnly(false);
        join("a");
        ticks(PASS);
        assertEquals(Set.of(), server.getScoreboardManager().getMainScoreboard().getTeams());
    }

    @Test
    void nothingAboutTheHiddenTeamReachesAClient() {
        packetsOnly(false);
        enableTab(true);
        join("a");
        join("b");
        ticks(2);
        cross("a", true);
        ticks(2);
        final FakeClients.Client client = client(online.get("b"));
        final int before = client.packets;
        final FakeClients.Connection connection = clients.connections.get(online.get("b").getUniqueId());
        final ScoreBoardTeamInfo info = info(tab.players.get("a"));
        connection.server("uwg_nopush", TeamMode.CREATE, info, List.of("a"));
        connection.server("uwg_nopush", TeamMode.REMOVE_ENTITIES, null, List.of("a"));
        connection.server("uwg_nopush", TeamMode.REMOVE, null, List.of());
        drain();
        assertEquals(before, client.packets);
        connection.server("other", TeamMode.CREATE, info, List.of());
        drain();
        assertEquals(before + 1, client.packets);
    }

    /**
     * After any order of events the server holds exactly the players inside, each in one team.
     */
    @Test
    void randomSequencesKeepTheServerRight() {
        for (int seed = 0; seed < 300; seed++) {
            end();
            begin();
            packetsOnly(false);
            final Random random = new Random(seed);
            for (int i = 0; i < 5; i++) {
                join("p" + i);
            }
            for (int step = 0; step < 60; step++) {
                final String name = "p" + random.nextInt(5);
                final int choice = random.nextInt(100);
                if (!online.containsKey(name)) {
                    join(name);
                } else if (choice < 45) {
                    cross(name, random.nextBoolean());
                } else if (choice < 65) {
                    ticks(1 + random.nextInt(3));
                } else if (choice < 70) {
                    quit(name);
                } else if (choice < 73) {
                    disableOurs();
                    assertEquals(Set.of(), serverTeam("uwg_nopush"), "seed " + seed);
                    enableOurs();
                    packetsOnly(false);
                    List.copyOf(inside).forEach(player -> cross(player, true));
                } else if (tab == null) {
                    enableTab(random.nextInt(4) > 0);
                } else if (choice < 80) {
                    reloadTab(random.nextInt(4) > 0);
                } else if (choice < 83) {
                    disableTab();
                } else {
                    tab.condition(name, random.nextBoolean());
                }
            }
            ticks(SETTLE);
            final Set<String> held = new HashSet<>(serverTeam("uwg_nopush"));
            assertTrue(Collections.disjoint(held, serverTeam("uwg_nocollision")), "seed " + seed);
            held.addAll(serverTeam("uwg_nocollision"));
            assertEquals(inside, held, "seed " + seed);
        }
    }

    @Test
    void aCrowdTabDrawsCostsNoPacketOfOurs() {
        enableTab(true);
        for (int i = 0; i < 30; i++) {
            join("p" + i);
        }
        ticks(2);
        final List<Integer> before = clients.connections.values().stream().map(c -> c.client.packets).toList();
        for (int i = 0; i < 30; i++) {
            cross("p" + i, true);
        }
        ticks(2);
        check("crowd");
        final List<Integer> after = clients.connections.values().stream().map(c -> c.client.packets).toList();
        for (int i = 0; i < before.size(); i++) {
            assertEquals(before.get(i) + 30, after.get(i), "one change per player, all TAB's");
        }
    }

    /**
     * Crossings, joins, quits, TAB reloads with its nametags on, off or broken, TAB going and coming,
     * its condition, other plugins setting a rule or pausing a player, and hot swaps, with TAB's thread
     * and every connection lagging by a random amount.
     */
    @Test
    void randomSequencesNeverDisconnectAClientAndEndInTheRightState() {
        final int seeds = Integer.getInteger("uwg.tab.seeds", 500);
        final int first = Integer.getInteger("uwg.tab.first", 0);
        for (int seed = first; seed < first + seeds; seed++) {
            end();
            begin();
            sequence(seed);
        }
    }

    private void sequence(final int seed) {
        final Random random = new Random(seed);
        ownsViewers = random.nextBoolean();
        for (int i = 0; i < 5; i++) {
            join("p" + i);
        }
        if (random.nextBoolean()) {
            enableTab(random.nextBoolean());
        }
        for (int step = 0; step < 80; step++) {
            final String name = "p" + random.nextInt(5);
            final int choice = random.nextInt(100);
            if (!online.containsKey(name)) {
                join(name);
            } else if (choice < 40) {
                cross(name, random.nextBoolean());
            } else if (choice < 65) {
                server.getScheduler().performTicks(1 + random.nextInt(3));
            } else if (choice < 70) {
                quit(name);
            } else if (choice < 73) {
                server.getScheduler().performTicks(PASS);
            } else if (choice < 76) {
                disableOurs();
                enableOurs();
                List.copyOf(inside).forEach(player -> cross(player, true));
            } else if (tab == null) {
                enableTab(random.nextInt(4) > 0);
            } else if (choice < 82) {
                reloadTab(random.nextInt(4) > 0);
            } else if (choice < 84) {
                tab.unload();
            } else if (choice < 86) {
                disableTab();
            } else if (choice < 96) {
                tab.condition(name, random.nextBoolean());
            } else if (tab.manager != null && tab.manager.active && tab.players.get(name) != null
                && tab.players.get(name).loaded) {
                tab.manager.setCollisionRule(tab.players.get(name), false);
                tab.manager.setCollisionRule(tab.players.get(name), null);
            }
            if (tab != null && random.nextInt(3) == 0) {
                tab.drain();
            }
            clients.connections.values().forEach(connection -> {
                if (random.nextInt(3) == 0) {
                    connection.drain();
                }
            });
        }
        ticks(SETTLE);
        check("seed " + seed);
        List.copyOf(inside).forEach(player -> cross(player, false));
        ticks(SETTLE);
        check("seed " + seed + " after leaving");
        if (tab != null) {
            tab.players.values().forEach(player -> assertNull(player.forced, "seed " + seed + " holds " + player.name));
        }
        online.keySet().forEach(player -> cross(player, true));
        ticks(SETTLE);
        disableOurs();
        inside.clear();
        drain();
        drain();
        check("seed " + seed + " after disabling");
        enableOurs();
    }
}

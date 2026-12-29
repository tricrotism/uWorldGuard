package com.tricrotism.uworldguard;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.listeners.LockdownListener;
import com.tricrotism.uworldguard.region.EditResult;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionContainer;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionEditor;
import com.tricrotism.uworldguard.region.RegionQuery;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.PermissionAttachment;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginManagerMock;
import org.mockbukkit.mockbukkit.services.ServicesManagerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;
import xyz.xenondevs.invui.InvUI;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The whole plugin on a mock server, with enabling made to fail at every point where it calls the
 * server, one at a time. Each step has an expected outcome: either every world refuses harm and nothing
 * is written, or the step protects nothing and the plugin works as if it had not failed.
 */
class EnableFailureTest {

    private static final String REGIONS = """
        regions:
          claim:
            type: cuboid
            min: [0, 0, 0]
            max: [9, 255, 9]
        """;

    private enum Outcome {
        LOCKED,
        CARRIED_ON,
        /** The start carries on, and the one world concerned stays locked until {@code /uwg reload}. */
        WORLD_LOCKED,
        /** The start carries on, and the console says what does not work, see {@link #MISSING}. */
        PART_MISSING
    }

    /**
     * What the console has to say after a failure of a part that only costs itself.
     */
    private static final Map<String, String> MISSING = Map.of(
        "InvUI.setPlugin", "its menus do not open until a restart",
        "BlacklistLog.start", "the blacklist writes nothing into its log files",
        "TabNametags.start", "the region flag disable-collision does NOT work until a restart",
        "CollisionService.start", "the region flag disable-collision does NOT work until a restart",
        "LoginMountChunks.register", "the server can stop for a moment when a player logs in riding",
        "SettingNotice.register", "staff are not told in game about unclear settings");

    /**
     * What a failure in each part of the start leads to, by the method that calls the server.
     */
    private static final Map<String, Outcome> EXPECTED = Map.ofEntries(
        Map.entry("InvUI.setPlugin", Outcome.PART_MISSING),
        Map.entry("UWorldGuard.enable", Outcome.LOCKED),
        Map.entry("UWorldGuard.prepareWorldGuardCompat", Outcome.LOCKED),
        Map.entry("RegionContainerImpl.loadAll", Outcome.LOCKED),
        Map.entry("SelectionService.<init>", Outcome.LOCKED),
        Map.entry("MessageService.<init>", Outcome.LOCKED),
        Map.entry("BlacklistLog.start", Outcome.PART_MISSING),
        Map.entry("TabNametags.start", Outcome.PART_MISSING),
        Map.entry("CollisionService.start", Outcome.PART_MISSING),
        Map.entry("PlayerTickService.start", Outcome.LOCKED),
        Map.entry("MovementListener.replayOnlineRestores", Outcome.LOCKED),
        Map.entry("ChunkUnloadService.start", Outcome.LOCKED),
        Map.entry("WorldListener.start", Outcome.LOCKED),
        Map.entry("UWorldGuard.guardWorldEdit", Outcome.LOCKED),
        Map.entry("UWorldGuard.scheduleAutoSave", Outcome.LOCKED),
        Map.entry("RegionContainerImpl.watchLoad", Outcome.WORLD_LOCKED),
        Map.entry("RegionContainerImpl.announce", Outcome.CARRIED_ON),
        Map.entry("LoginMountChunks.register", Outcome.PART_MISSING),
        Map.entry("SettingNotice.register", Outcome.PART_MISSING),
        Map.entry("UWorldGuard.expireMessages", Outcome.CARRIED_ON),
        Map.entry("UpdateChecker.start", Outcome.CARRIED_ON),
        Map.entry("HotSwap.reloadDependents", Outcome.CARRIED_ON));

    /**
     * Notes who calls the server during {@code onEnable} and fails one of the calls.
     */
    private static final class Server extends ServerMock {
        final List<String> steps = new ArrayList<>();
        int failAt = -1;

        private void step() {
            final List<String> callers = StackWalker.getInstance().walk(frames -> frames
                .filter(frame -> !frame.getClassName().startsWith(EnableFailureTest.class.getName()))
                .filter(frame -> frame.getClassName().contains("tricrotism") || frame.getClassName().contains("invui"))
                .map(frame -> frame.getClassName().replaceAll(".*\\.", "") + "." + frame.getMethodName())
                .toList());
            if (!callers.contains("UWorldGuard.onEnable") || callers.contains("UWorldGuard.lockEveryWorld")) {
                return;
            }
            steps.add(callers.getFirst());
            if (steps.size() != failAt) {
                return;
            }
            if (failAt % 2 == 0) {
                throw new NoClassDefFoundError("injected/At" + failAt);
            }
            throw new IllegalStateException("injected at " + failAt);
        }

        @Override
        public boolean isStopping() {
            return false;
        }

        @Override
        public PluginManagerMock getPluginManager() {
            step();
            return super.getPluginManager();
        }

        @Override
        public ServicesManagerMock getServicesManager() {
            step();
            return super.getServicesManager();
        }

        @Override
        public AsyncScheduler getAsyncScheduler() {
            step();
            return super.getAsyncScheduler();
        }

        @Override
        public GlobalRegionScheduler getGlobalRegionScheduler() {
            step();
            return super.getGlobalRegionScheduler();
        }

        @Override
        public Collection<? extends PlayerMock> getOnlinePlayers() {
            step();
            return super.getOnlinePlayers();
        }
    }

    private static ProxySelector network;
    private Server server;
    private UWorldGuard plugin;
    private WorldMock world;
    private Path file;
    private int healthyListeners;
    private String config;
    private final Map<String, String> otherFiles = new HashMap<>();
    /**
     * A name nothing can be moved to.
     */
    private String blockedName;
    /**
     * Made before the plugin, which then takes this one, so nothing said during the start is missed.
     */
    private static final Logger PLUGIN_LOG = Logger.getLogger("uWorldGuard");
    private final List<String> said = Collections.synchronizedList(new ArrayList<>());
    private final Handler listener = new Handler() {
        @Override
        public void publish(final LogRecord entry) {
            said.add(entry.getMessage());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    };

    /**
     * The update check must not reach the internet from a test.
     */
    @BeforeAll
    static void cutTheNetwork() {
        network = ProxySelector.getDefault();
        ProxySelector.setDefault(ProxySelector.of(new InetSocketAddress("127.0.0.1", 9)));
    }

    @AfterAll
    static void restoreTheNetwork() {
        ProxySelector.setDefault(network);
        System.clearProperty("bstats.relocatecheck");
        System.clearProperty("uworldguard.hotswap.reload");
    }

    @AfterEach
    void tearDown() {
        PLUGIN_LOG.removeHandler(listener);
        MockBukkit.unmock();
    }

    private void start(final int failAt) throws Exception {
        start(failAt, false);
    }

    private void start(final int failAt, final boolean breakStatistics) throws Exception {
        System.setProperty("bstats.relocatecheck", String.valueOf(breakStatistics));
        System.setProperty("uworldguard.hotswap.reload", "SomeDependent");
        final Field menuOwner = InvUI.class.getDeclaredField("plugin");
        menuOwner.setAccessible(true);
        menuOwner.set(InvUI.getInstance(), null);
        server = MockBukkit.mock(new Server());
        RefusedLikeAServer.install();
        said.clear();
        PLUGIN_LOG.removeHandler(listener);
        PLUGIN_LOG.addHandler(listener);
        world = server.addSimpleWorld("world");
        server.addSimpleWorld("world_nether");
        server.failAt = failAt;
        file = server.getPluginsFolder().toPath().resolve("uWorldGuard-1.2.3").resolve("regions").resolve("world.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, REGIONS);
        if (config != null) {
            writeConfig(config);
        }
        if (blockedName != null) {
            Files.createDirectories(file.getParent().resolveSibling(blockedName).resolve("not empty"));
        }
        for (final Map.Entry<String, String> other : otherFiles.entrySet()) {
            Files.writeString(file.getParent().resolveSibling(other.getKey()), other.getValue());
        }
        plugin = MockBukkit.loadWith(UWorldGuard.class, new org.bukkit.plugin.PluginDescriptionFile(
            "uWorldGuard", "1.2.3", UWorldGuard.class.getName()));
    }

    private boolean refused(final Event event) {
        server.getPluginManager().callEvent(event);
        return event instanceof final PlayerInteractEvent click
            ? click.useInteractedBlock() == Event.Result.DENY : ((org.bukkit.event.Cancellable) event).isCancelled();
    }

    private void assertEveryWorldIsLocked() {
        final PlayerMock player = server.addPlayer();
        final PlayerMock victim = server.addPlayer();
        for (final World each : server.getWorlds()) {
            player.setLocation(new Location(each, 500, 64, 500));
            victim.setLocation(new Location(each, 501, 64, 500));
            final Block block = each.getBlockAt(500, 64, 502);
            block.setType(Material.CHEST);
            assertTrue(refused(new BlockBreakEvent(block, player)), "break");
            assertTrue(refused(new BlockPlaceEvent(block, block.getState(), block.getRelative(BlockFace.DOWN),
                new ItemStack(Material.STONE), player, true, EquipmentSlot.HAND)), "place");
            assertTrue(refused(chestClick(player, block)), "container");
            assertTrue(refused(new EntityDamageByEntityEvent(player, victim, EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                DamageSource.builder(DamageType.GENERIC).build(), 2.0)), "pvp");
            assertFalse(refused(new PlayerMoveEvent(player, player.getLocation(), player.getLocation().add(1, 0, 0))), "move");
        }
    }

    private static PlayerInteractEvent chestClick(final PlayerMock player, final Block block) {
        return new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, block, BlockFace.UP, EquipmentSlot.HAND);
    }

    private List<String> healthySteps() throws Exception {
        start(-1);
        final List<String> steps = List.copyOf(server.steps);
        healthyListeners = countNeededListeners();
        MockBukkit.unmock();
        return steps;
    }

    /**
     * Without those of the parts that may be missing, and the one that is there only while a world is locked.
     */
    private int countNeededListeners() {
        return (int) HandlerList.getRegisteredListeners(plugin).stream().map(registered -> registered.getListener().getClass())
            .filter(type -> type.getName().contains("tricrotism")
                && !Set.of("LockedWorldListener", "TabNametags", "LoginMountChunks", "SettingNotice").contains(type.getSimpleName()))
            .count();
    }

    private void assertTheConsoleSays(final String text) {
        assertTrue(said.stream().anyMatch(line -> line.contains(text)), "'" + text + "' in " + said);
    }

    @Test
    void aHealthyStartDoesNotRegisterTheLockdown() throws Exception {
        start(-1);

        assertTrue(plugin.isEnabled());
        assertFalse(plugin.lockedUntilRestart());
        assertTrue(HandlerList.getRegisteredListeners(plugin).stream()
            .noneMatch(registered -> registered.getListener() instanceof LockdownListener));
        assertProtectionLoadingAndSavingWork();
    }

    @TestFactory
    Stream<DynamicTest> aFailureInAnyStepHasTheExpectedOutcome() throws Exception {
        final List<String> steps = healthySteps();
        assertTrue(steps.size() > 40, steps.size() + " steps");
        assertTrue(steps.containsAll(EXPECTED.keySet()), "a step that is expected no longer runs: " + steps);
        return IntStream.rangeClosed(1, steps.size()).mapToObj(step -> {
            final String name = steps.get(step - 1);
            return DynamicTest.dynamicTest(step + " " + name, () -> {
                final Outcome expected = EXPECTED.get(name);
                assertNotNull(expected, "decide whether the server is safe without " + name);
                try {
                    start(step);
                    assertTrue(plugin.isEnabled(), "a disabled plugin protects nothing");
                    assertEquals(expected == Outcome.LOCKED, plugin.lockedUntilRestart());
                    if (expected == Outcome.LOCKED) {
                        assertItStaysLockedAndWritesNothing();
                    } else {
                        assertTheRestOfTheStartRan(steps);
                        if (expected == Outcome.WORLD_LOCKED) {
                            assertOneWorldIsLockedUntilAReload();
                        }
                        if (expected == Outcome.PART_MISSING) {
                            assertTheConsoleSays(MISSING.get(name));
                        }
                        assertProtectionLoadingAndSavingWork();
                    }
                } finally {
                    MockBukkit.unmock();
                }
            });
        });
    }

    /**
     * bStats calls the server only later, so it is broken from inside: it refuses to run in a jar that
     * has not moved its classes, as the ones in this test have not been.
     */
    @Test
    void brokenStatisticsCostOnlyThemselves() throws Exception {
        final List<String> steps = healthySteps();
        start(-1, true);

        assertFalse(plugin.lockedUntilRestart());
        assertTheRestOfTheStartRan(steps);
        assertProtectionLoadingAndSavingWork();
    }

    private void assertItStaysLockedAndWritesNothing() throws Exception {
        assertEveryWorldIsLocked();
        assertTheApiRefuses();

        plugin.reloadSettings();
        plugin.refreshState(server.addPlayer());
        server.getScheduler().performTicks(20 * 700);
        assertEveryWorldIsLocked();

        final WorldMock late = server.addSimpleWorld("late");
        server.getPluginManager().callEvent(new org.bukkit.event.world.WorldLoadEvent(late));
        assertEveryWorldIsLocked();

        server.getPluginManager().disablePlugin(plugin);
        plugin.onDisable();
        assertEquals(REGIONS, Files.readString(file));
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(1, files.count(), "nothing was written for any world");
        }
    }

    /**
     * Every handler that protects something is there, and every step was reached.
     */
    private void assertTheRestOfTheStartRan(final List<String> healthy) {
        assertEquals(healthyListeners, countNeededListeners());
        assertEquals(outsideTheContainer(healthy), outsideTheContainer(server.steps));
    }

    /**
     * The container itself calls the server less for a world that did not load, and once more to
     * register what guards it. A part that may be missing stops where it failed.
     */
    private static List<String> outsideTheContainer(final List<String> steps) {
        return steps.stream().filter(step -> !step.startsWith("RegionContainerImpl.") && !MISSING.containsKey(step)).toList();
    }

    private void assertOneWorldIsLockedUntilAReload() throws Exception {
        final RegionContainerImpl container = (RegionContainerImpl) UWorldGuardApi.regionContainer();
        assertEquals(1, server.getWorlds().stream().filter(each -> container.get(each).isLocked()).count());
        assertEquals(1, container.retryLocked((name, reason) -> assertNull(reason, name)).size());
        for (int i = 0; i < 200 && server.getWorlds().stream().anyMatch(each -> container.get(each).isLocked()); i++) {
            server.getScheduler().performTicks(1);
            Thread.sleep(5);
        }
        assertTrue(server.getWorlds().stream().noneMatch(each -> container.get(each).isLocked()));
    }

    private void assertProtectionLoadingAndSavingWork() throws Exception {
        final PlayerMock player = server.addPlayer();
        player.setLocation(new Location(world, 500, 64, 500));
        final Block claimed = world.getBlockAt(5, 64, 5);
        claimed.setType(Material.CHEST);
        assertTrue(refused(new BlockBreakEvent(claimed, player)), "the stored claim is protected");
        assertTrue(refused(chestClick(player, claimed)), "its containers too");
        assertFalse(refused(new BlockBreakEvent(world.getBlockAt(500, 64, 500), player)), "open land is open");

        final RegionEditor editor = UWorldGuardApi.regionContainer().editor(world);
        assertNotNull(editor);
        final ProtectedRegion claim = editor.manager().getRegion("claim");
        assertNotNull(claim);
        assertEquals(EditResult.APPLIED, editor.setFlag(claim, Flags.PVP, State.DENY, null));
        server.getPluginManager().disablePlugin(plugin);
        plugin.onDisable();
        assertTrue(Files.readString(file).contains("pvp: deny"), "the edit was saved");
    }

    private void assertTheApiRefuses() {
        assertTrue(UWorldGuardApi.isAvailable());
        final RegionContainer container = UWorldGuardApi.regionContainer();
        assertNotNull(container.get(world));
        assertTrue(container.get(world).isLocked());
        assertNull(container.editor(world));
        final RegionQuery query = container.createQuery();
        assertFalse(query.testBuild(new Location(world, 500, 64, 500), null));
        assertFalse(query.getApplicableRegions(world, 500, 64, 500).testState(Flags.PVP));
        assertSame(container, server.getServicesManager().load(RegionContainer.class));
    }

    private void startWithConfig(final String config) throws Exception {
        this.config = config;
        start(-1);
    }

    private void writeConfig(final String text) throws Exception {
        Files.writeString(file.getParent().resolveSibling("config.yml"), text);
    }

    /**
     * Such a config counts as empty for Bukkit, which would select the files and open every world.
     */
    @ParameterizedTest
    @ValueSource(strings = {"regions: [\n", "password: !oops\n", "\t- x\n"})
    void aTypoWithTheRegionsInADatabaseLocksEveryWorldUntilItIsRepaired(final String typo) throws Exception {
        final String sql = "storage:\n  type: sql\n  sql:\n    enabled: true\n    url: jdbc:nobody:here\n";
        startWithConfig(sql + typo);

        assertTrue(plugin.isEnabled());
        assertFalse(plugin.lockedUntilRestart(), "a restart is not needed to repair it");
        assertTrue(plugin.runsOnDefaults());
        assertEveryWorldIsLocked();
        assertEquals(sql + typo, Files.readString(file.getParent().resolveSibling("config.yml")), "the file is left alone");
        assertNotNull(plugin.reloadSettings(), "it is still broken");

        writeConfig("storage:\n  type: yaml\n");
        assertNull(plugin.reloadSettings());
        assertFalse(plugin.runsOnDefaults());
        final RegionContainerImpl container = (RegionContainerImpl) UWorldGuardApi.regionContainer();
        container.retryLocked((name, reason) -> assertNull(reason, name));
        for (int i = 0; i < 400 && container.get(world).isLocked(); i++) {
            server.getScheduler().performTicks(1);
            Thread.sleep(5);
        }
        assertProtectionLoadingAndSavingWork();
    }

    @Test
    void aTypoWithTheRegionsInFilesLocksNothing() throws Exception {
        startWithConfig("storage:\n  type: yaml\nregions: [\n");

        assertTrue(plugin.runsOnDefaults());
        assertProtectionLoadingAndSavingWork();
    }

    @Test
    void aTypoFoundAtAReloadChangesNoSetting() throws Exception {
        startWithConfig("storage:\n  type: yaml\nregions:\n  infinite-effects: true\n");
        assertTrue(plugin.getConfig().getBoolean("regions.infinite-effects"));

        writeConfig("storage:\n  type: yaml\nregions: [\n");
        assertNotNull(plugin.reloadSettings());
        assertTrue(plugin.getConfig().getBoolean("regions.infinite-effects"));
        assertFalse(plugin.runsOnDefaults());
        assertProtectionLoadingAndSavingWork();
    }

    /**
     * Every setting at once with a value of another kind. The storage settings keep their own rules.
     */
    @ParameterizedTest
    @ValueSource(strings = {"'some text'", "-1", "99999999999999999999", "1.5", "[a, 1, [b]]", "{a: b, 3: [c]}", "''", "true", "2026-01-01"})
    void settingsOfTheWrongKindDoNotLockTheServer(final String value) throws Exception {
        startWithConfig("""
            storage:
              type: yaml
              auto-save-minutes: V
              unload-save-wait-seconds: 5
              shutdown-save-limit-seconds: 30
              sql: {enabled: false, url: V, user: V, password: V, connect-timeout-seconds: V, read-timeout-seconds: V}
            selection: {wand-item: V}
            interaction: {whitelist: V}
            blacklist: {use-as-whitelist: V, logging: {console: V, file: V}, entries: V}
            movement: {mode: V, task-interval-ticks: V}
            updates: {check: V}
            logging: {verbose: V}
            regions: {membership-grants-trust: V, safezone-isolation: V, stop-ghost-climb: V, infinite-effects: V, bypass-join-location: V}
            compatibility: {report-version: V}
            worlds:
              one: V
              two: {events: V, interaction: V, blacklist: V}
              three: {events: {whitelist-mode: V, disabled: V}, interaction: {whitelist: V}, blacklist: {use-as-whitelist: V, entries: V}}
              4: {events: {disabled: V}}
            """.replace("V", value));

        assertFalse(plugin.lockedUntilRestart());
        assertProtectionLoadingAndSavingWork();
    }

    @ParameterizedTest
    @ValueSource(strings = {"'some text'", "-1", "[a]", "{a: b}", "''"})
    void sectionsOfTheWrongKindDoNotLockTheServer(final String value) throws Exception {
        startWithConfig("""
            storage: {type: yaml}
            selection: V
            interaction: V
            blacklist: V
            movement: V
            updates: V
            logging: V
            regions: V
            compatibility: V
            worlds: V
            """.replace("V", value));

        assertFalse(plugin.lockedUntilRestart());
        assertProtectionLoadingAndSavingWork();
    }

    /**
     * Players still have to be told why they are refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "messages:\n    no-permission: !important\n", "messages: [\n", "\t- x\n", "messages:\n    no-permission: *red\n", "just text\n",
        "cooldown-seconds: 0\nmessages:\n    no-permission: \"<red>No\n"
    })
    void aTypoInTheMessagesLocksNothingAndTheBuiltInOnesAreShown(final String messages) throws Exception {
        otherFiles.put("messages.yml", messages);
        start(-1);

        assertFalse(plugin.lockedUntilRestart());
        assertTheConsoleSays("messages.yml cannot be read");
        final PlayerMock player = server.addPlayer();
        player.setLocation(new Location(world, 500, 64, 500));
        assertTrue(refused(new BlockBreakEvent(world.getBlockAt(5, 64, 5), player)));
        assertNotNull(lastMessage(player));
        assertTrue(lastRead.contains("You don't have permission to do that here"), lastRead);
        assertProtectionLoadingAndSavingWork();
        assertEquals(messages, Files.readString(file.getParent().resolveSibling("messages.yml")), "the file is left alone");
    }

    private String lastRead = "";

    private String lastMessage(final PlayerMock player) {
        for (Component line = player.nextComponentMessage(); line != null; line = player.nextComponentMessage()) {
            lastRead = PlainTextComponentSerializer.plainText().serialize(line);
        }
        return lastRead;
    }

    @ParameterizedTest
    @ValueSource(strings = {"51460127-e567-461a-8379-1e3ad4c403f1: !broken\n", "[\n", "text\n"})
    void aDamagedListOfOwedPlayerStatesLocksNothingAndIsReported(final String damaged) throws Exception {
        otherFiles.put("pending-restores.yml", damaged);
        otherFiles.put("pending-restores.yml.damaged", "an older one");
        start(-1);

        assertFalse(plugin.lockedUntilRestart());
        assertTheConsoleSays("pending-restores.yml cannot be read");
        assertTheConsoleSays("kept as pending-restores.yml.damaged");
        assertProtectionLoadingAndSavingWork();
        assertEquals(damaged, Files.readString(file.getParent().resolveSibling("pending-restores.yml.damaged")));
        assertFalse(Files.exists(file.getParent().resolveSibling("pending-restores.yml")), "or it would be reported at every start");
    }

    @Test
    void aDamagedListThatCannotBeMovedIsStillReported() throws Exception {
        otherFiles.put("pending-restores.yml", "[\n");
        blockedName = "pending-restores.yml.damaged";
        start(-1);

        assertFalse(plugin.lockedUntilRestart());
        assertTheConsoleSays("pending-restores.yml cannot be read");
        assertTrue(said.stream().noneMatch(line -> line.contains("kept as")), said.toString());
        assertProtectionLoadingAndSavingWork();
    }

    private boolean command(final PlayerMock player, final String line) {
        final PlayerCommandPreprocessEvent event = new PlayerCommandPreprocessEvent(player, line);
        server.getPluginManager().callEvent(event);
        return event.isCancelled();
    }

    /**
     * The first step that locks, long before the commands are there.
     */
    private void failTheStart() throws Exception {
        start(healthySteps().indexOf("RegionContainerImpl.loadAll") + 1);
        assertTrue(plugin.lockedUntilRestart());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/uwg bypass", "/worldguard bypass", "/WG Bypass ", "/rg  bypass", "/uworldguard:region bypass"})
    void staffCanTurnBypassOnAfterAFailedStart(final String line) throws Exception {
        failTheStart();
        final PlayerMock staff = server.addPlayer();
        staff.addAttachment(plugin, Bypass.NODE, true);
        final BlockBreakEvent before = new BlockBreakEvent(world.getBlockAt(500, 64, 500), staff);
        assertTrue(refused(before), "off until asked for");

        assertTrue(command(staff, line));
        assertFalse(refused(new BlockBreakEvent(world.getBlockAt(500, 64, 500), staff)));
        assertTrue(command(staff, line));
        assertTrue(refused(new BlockBreakEvent(world.getBlockAt(500, 64, 500), staff)));
    }

    @Test
    void nobodyGetsBypassWithoutThePermissionOrBeforeItIsAnswered() throws Exception {
        failTheStart();
        final PlayerMock player = server.addPlayer();
        assertTrue(command(player, "/uwg bypass"));
        assertFalse(Bypass.has(player));

        final PermissionAttachment answer = player.addAttachment(plugin, Bypass.NODE, true);
        assertFalse(Bypass.has(player), "asking before the answer has not armed anything");
        assertTrue(refused(new BlockBreakEvent(world.getBlockAt(500, 64, 500), player)));
        command(player, "/uwg bypass");
        assertTrue(Bypass.has(player));
        player.removeAttachment(answer);
        assertTrue(refused(new BlockBreakEvent(world.getBlockAt(500, 64, 500), player)), "taken away again");
    }

    @Test
    void aCommandAnotherPluginHoldsBackDoesNothing() throws Exception {
        failTheStart();
        final PlayerMock player = server.addPlayer();
        player.addAttachment(plugin, Bypass.NODE, true);
        final PlayerCommandPreprocessEvent event = new PlayerCommandPreprocessEvent(player, "/uwg bypass");
        event.setCancelled(true);
        server.getPluginManager().callEvent(event);
        assertFalse(Bypass.has(player));
    }

    @Test
    void otherCommandsAreLeftAlone() throws Exception {
        failTheStart();
        final PlayerMock player = server.addPlayer();
        player.addAttachment(plugin, Bypass.NODE, true);
        for (final String line : new String[]{"/uwg", "/uwg info", "/uwg bypassed", "/msg uwg bypass", "/uwg bypass on", "/uwg reload"}) {
            assertFalse(command(player, line), line);
        }
        assertFalse(Bypass.has(player));
    }

    @Test
    void onlyStaffAreToldThatARestartIsNeeded() throws Exception {
        failTheStart();
        final PlayerMock guest = server.addPlayer();
        assertFalse(command(guest, "/uwg reload"));
        assertFalse(lastMessage(guest).contains("could not start"));

        final PlayerMock staff = server.addPlayer();
        staff.addAttachment(plugin, "uworldguard.reload", true);
        assertTrue(command(staff, "/uwg reload"));
        assertTrue(lastMessage(staff).contains("until the server is restarted"));
    }

    @Test
    void staffWithBypassCanWorkAndLoseItOnLeaving() throws Exception {
        start(20);
        assertTrue(plugin.lockedUntilRestart());
        final PlayerMock staff = server.addPlayer();
        staff.addAttachment(plugin, Bypass.NODE, true);
        assertTrue(Bypass.toggle(staff));
        assertFalse(refused(new BlockBreakEvent(world.getBlockAt(500, 64, 500), staff)));
        staff.disconnect();
        assertFalse(Bypass.has(staff));
    }
}

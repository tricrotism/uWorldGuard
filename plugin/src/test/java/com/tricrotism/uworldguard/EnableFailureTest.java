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
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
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
import java.util.List;
import java.util.Map;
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
        WORLD_LOCKED
    }

    /**
     * What a failure in each part of the start leads to, by the method that calls the server.
     */
    private static final Map<String, Outcome> EXPECTED = Map.ofEntries(
        Map.entry("InvUI.setPlugin", Outcome.LOCKED),
        Map.entry("UWorldGuard.enable", Outcome.LOCKED),
        Map.entry("UWorldGuard.prepareWorldGuardCompat", Outcome.LOCKED),
        Map.entry("RegionContainerImpl.loadAll", Outcome.LOCKED),
        Map.entry("SelectionService.<init>", Outcome.LOCKED),
        Map.entry("MessageService.<init>", Outcome.LOCKED),
        Map.entry("BlacklistLog.start", Outcome.LOCKED),
        Map.entry("TabNametags.start", Outcome.LOCKED),
        Map.entry("CollisionService.start", Outcome.LOCKED),
        Map.entry("PlayerTickService.start", Outcome.LOCKED),
        Map.entry("MovementListener.replayOnlineRestores", Outcome.LOCKED),
        Map.entry("ChunkUnloadService.start", Outcome.LOCKED),
        Map.entry("WorldListener.start", Outcome.LOCKED),
        Map.entry("UWorldGuard.guardWorldEdit", Outcome.LOCKED),
        Map.entry("UWorldGuard.scheduleAutoSave", Outcome.LOCKED),
        Map.entry("RegionContainerImpl.watchLoad", Outcome.WORLD_LOCKED),
        Map.entry("RegionContainerImpl.announce", Outcome.CARRIED_ON),
        Map.entry("LoginMountChunks.register", Outcome.CARRIED_ON),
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
        world = server.addSimpleWorld("world");
        server.addSimpleWorld("world_nether");
        server.failAt = failAt;
        file = server.getPluginsFolder().toPath().resolve("uWorldGuard-1.2.3").resolve("regions").resolve("world.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, REGIONS);
        if (config != null) {
            writeConfig(config);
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
     * Without the one that guards a locked world, and the one the server is safe without.
     */
    private int countNeededListeners() {
        return (int) HandlerList.getRegisteredListeners(plugin).stream()
            .map(registered -> registered.getListener().getClass().getSimpleName())
            .filter(name -> !name.equals("LockedWorldListener") && !name.equals("LoginMountChunks"))
            .count();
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
     * register what guards it.
     */
    private static List<String> outsideTheContainer(final List<String> steps) {
        return steps.stream().filter(step -> !step.startsWith("RegionContainerImpl.")).toList();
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

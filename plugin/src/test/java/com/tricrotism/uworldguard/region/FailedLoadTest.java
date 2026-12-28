package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.listeners.BuildProtectionListener;
import com.tricrotism.uworldguard.storage.RegionSerializer;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.storage.YamlRegionStore;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.Location;
import org.bukkit.event.block.BlockBreakEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A world whose regions are not there must not read as wilderness, and nothing may be saved over
 * the regions that could not be read.
 */
class FailedLoadTest {

    private static final int RETRY_TICKS = 20 * 60;

    /**
     * Reads files like the real store until told to fail or wait.
     */
    private static final class Store implements RegionStore {
        final YamlRegionStore files;
        volatile Throwable failure;
        volatile RuntimeException indexFailure;
        volatile CountDownLatch gate;
        volatile CountDownLatch stuckSave;

        Store(final Path folder) {
            files = new YamlRegionStore(folder.toFile());
        }

        @Override
        public void load(final String worldName, final RegionManager manager) throws Exception {
            final CountDownLatch latch = gate;
            if (latch != null) {
                latch.await();
            }
            if (failure != null) {
                manager.addRegion(new ProtectedCuboidRegion("half", BlockVector3.at(500, 0, 500), BlockVector3.at(510, 9, 510)));
                if (failure instanceof Error error) {
                    throw error;
                }
                throw (Exception) failure;
            }
            files.load(worldName, manager);
        }

        @Override
        public SpatialIndex index(final String worldName, final RegionManager manager) {
            if (indexFailure != null) {
                throw indexFailure;
            }
            return null;
        }

        @Override
        public void save(final String worldName, final RegionManager manager) throws Exception {
            if (stuckSave != null) {
                stuckSave.await();
            }
            files.save(worldName, manager);
        }
    }

    private ServerMock server;
    private WorldMock world;
    private PluginMock plugin;
    private Path folder;
    private Path file;
    private Store store;
    private RegionContainerImpl container;
    private PlayerMock player;
    private String good;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("world");
        player = server.addPlayer();
        folder = Files.createTempDirectory("uwg-failed-load");
        file = Files.createDirectories(folder.resolve("regions")).resolve("world.yml");
        store = new Store(folder);

        final RegionManager stored = new RegionManager();
        stored.addRegion(new GlobalProtectedRegion());
        for (int i = 0; i < 20; i++) {
            final ProtectedCuboidRegion region = new ProtectedCuboidRegion("claim" + i,
                BlockVector3.at(i * 20, 0, 0), BlockVector3.at(i * 20 + 9, 255, 9));
            region.getOwners().addPlayer(new UUID(1, i));
            region.setFlag(Flags.PVP, State.DENY);
            stored.addRegion(region);
        }
        good = new RegionSerializer().toYaml(stored);
        Files.createDirectories(plugin.getDataFolder().toPath());
        Files.writeString(plugin.getDataFolder().toPath().resolve("messages.yml"),
            "cooldown-seconds: 0\nmessages:\n  no-permission: \"region denial\"\n  world-locked: \"the world is locked\"\n");
    }

    @AfterEach
    void tearDown() {
        if (store.gate != null) {
            store.gate.countDown();
        }
        MockBukkit.unmock();
    }

    private void boot() {
        container = new RegionContainerImpl(plugin, store);
        container.loadAll();
        server.getPluginManager().registerEvents(
            new BuildProtectionListener(container.createQuery(), new MessageService(plugin), false), plugin);
        server.getScheduler().performOneTick();
    }

    private boolean mayBreak(final int x) {
        final BlockBreakEvent event = new BlockBreakEvent(world.getBlockAt(x, 60, 5), player);
        server.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    private void assertLocked() {
        assertFalse(mayBreak(5), "a claim whose file could not be read");
        assertFalse(mayBreak(-100), "nobody knows whether this was wilderness");
        assertFalse(container.createQuery().testBuild(new Location(world, 5, 60, 5), player));
        assertFalse(container.createQuery().getApplicableRegions(world, 5, 60, 5).testState(Flags.PVP));
    }

    /**
     * MockBukkit can come back from waiting for async tasks while the last one still runs.
     */
    private void assertUnlocked() throws InterruptedException {
        for (int i = 0; i < 400 && container.get(world).isLocked(); i++) {
            Thread.sleep(5);
        }
        assertFalse(mayBreak(5), "the claim is back");
        assertTrue(mayBreak(-100), "wilderness is wilderness again");
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        assertTrue(manager.hasRegion("claim19"));
        assertFalse(manager.hasRegion("half"));
    }

    private void waitForRetries() {
        for (int i = 0; i < RETRY_TICKS; i += 20) {
            server.getScheduler().performTicks(20);
            server.getScheduler().waitAsyncTasksFinished();
        }
    }

    /**
     * Every way the plugin itself writes regions, then the shutdown.
     */
    private void saveEverywhere() {
        final RegionManager manager = container.get(world);
        if (manager != null) {
            manager.uwgMarkUnsaved();
        }
        container.saveAll();
        server.getScheduler().waitAsyncTasksFinished();
        container.saveAllBlocking(1, 10);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "\n",
        "regions:\n",
        "regions:\n  spawn:\n",
        "regions:\n  spawn:\n    type: cuboid\n    min:\n    - 1\n",
        "regions: [broken",
        "something: else\n"
    })
    void aDamagedFileLocksTheWorldAndIsLeftAlone(final String damaged) throws Exception {
        Files.writeString(file, damaged);
        boot();

        assertLocked();
        saveEverywhere();
        assertEquals(damaged, Files.readString(file));
    }

    @Test
    void aFileOfRandomBytesLocksTheWorldAndIsLeftAlone() throws Exception {
        final byte[] bytes = new byte[4096];
        new java.util.Random(7).nextBytes(bytes);
        Files.write(file, bytes);
        boot();

        assertLocked();
        saveEverywhere();
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    /**
     * Cut at every byte, as a full disk or a broken upload leaves it. The file is one this plugin
     * wrote, and no cut may be taken for the whole of it.
     */
    @Test
    void aFileCutOffAnywhereIsNeverTakenForComplete() throws Exception {
        final RegionManager stored = new RegionManager();
        new RegionSerializer().fromYaml(good, stored);
        for (int i = 3; i < 20; i++) {
            stored.removeRegion("claim" + i);
        }
        store.save("world", stored);
        final byte[] whole = Files.readAllBytes(file);

        int accepted = 0;
        for (int length = 0; length < whole.length - 1; length++) {
            Files.write(file, java.util.Arrays.copyOf(whole, length));
            final RegionManager read = new RegionManager();
            try {
                store.load("world", read);
                accepted++;
            } catch (final Exception e) {
                assertNotNull(e.getMessage());
            }
        }
        assertEquals(0, accepted, "cuts of " + whole.length + " read as a complete file");
    }

    @Test
    void aFileCutInHalfLocksTheWorldAndIsLeftAlone() throws Exception {
        final RegionManager stored = new RegionManager();
        new RegionSerializer().fromYaml(good, stored);
        store.save("world", stored);
        final String whole = Files.readString(file);
        final String half = whole.substring(0, whole.indexOf("\n  claim1", whole.length() / 2) + 1);
        Files.writeString(file, half);
        boot();

        assertLocked();
        saveEverywhere();
        assertEquals(half, Files.readString(file));
    }

    @Test
    void runningOutOfMemoryAtBootLocksTheWorld() throws Exception {
        Files.writeString(file, good);
        store.failure = new OutOfMemoryError("Java heap space");
        assertDoesNotThrow(this::boot);

        assertLocked();
        saveEverywhere();
        assertEquals(good, Files.readString(file));
    }

    @Test
    void runningOutOfMemoryWhileTheServerRunsLocksTheWorld() throws Exception {
        boot();
        world = server.addSimpleWorld("late");
        Files.writeString(file.resolveSibling("late.yml"), good);
        store.failure = new OutOfMemoryError("Java heap space");
        container.load(world);
        server.getScheduler().performTicks(2);
        server.getScheduler().waitAsyncTasksFinished();

        assertLocked();
        saveEverywhere();
        assertEquals(good, Files.readString(file.resolveSibling("late.yml")));
    }

    /**
     * The MySQL driver can hang in a save until the server restarts. Every other world still has to
     * load, whatever its name, and the hanging one has to stay locked when it is loaded again.
     */
    @Test
    void aSaveThatNeverEndsHoldsUpOnlyItsOwnWorld() throws Exception {
        Files.writeString(file, good);
        boot();
        store.stuckSave = new CountDownLatch(1);
        container.get(world).uwgMarkUnsaved();
        container.saveAll();
        server.getScheduler().performTicks(2);
        try {
            for (int i = 0; i < 64; i++) {
                final WorldMock other = server.addSimpleWorld("other" + i);
                container.load(other);
                server.getScheduler().performTicks(1);
                for (int wait = 0; wait < 500 && container.get(other).isLocked(); wait++) {
                    Thread.sleep(10);
                }
                assertFalse(container.get(other).isLocked(), other.getName());
            }
            container.unload(world);
            container.load(world);
            server.getScheduler().performTicks(3);
            Thread.sleep(100);
            assertLocked();
        } finally {
            store.stuckSave.countDown();
        }
    }

    @Test
    void repairingTheFileAndReloadingUnlocksTheWorld() throws Exception {
        Files.writeString(file, "regions: [broken");
        boot();
        final BlockingQueue<String> answers = new LinkedBlockingQueue<>();
        final BiConsumer<String, String> answer = (name, reason) -> answers.add(name + " " + reason);
        container.retryLocked(answer);
        server.getScheduler().performTicks(2);
        final String damaged = answers.poll(10, TimeUnit.SECONDS);
        assertTrue(damaged != null && damaged.startsWith("world ") && damaged.contains("line 1"), damaged);
        assertLocked();

        Files.writeString(file, good);
        container.retryLocked(answer);
        server.getScheduler().performTicks(2);
        assertEquals("world null", answers.poll(10, TimeUnit.SECONDS));
        assertUnlocked();
        saveEverywhere();
        assertTrue(Files.readString(file).contains("claim19"));
    }

    @Test
    void anyOtherErrorAtBootLocksTheWorld() throws Exception {
        Files.writeString(file, good);
        store.failure = new NoClassDefFoundError("org/yaml/snakeyaml/Yaml");
        assertDoesNotThrow(this::boot);

        assertLocked();
        saveEverywhere();
        assertEquals(good, Files.readString(file));
    }

    @Test
    void aFailingIndexLocksTheWorldInsteadOfTheServerStartingWithoutThePlugin() throws Exception {
        Files.writeString(file, good);
        store.indexFailure = new IllegalStateException("index");
        assertDoesNotThrow(this::boot);

        assertLocked();
        saveEverywhere();
        assertEquals(good, Files.readString(file));
    }

    @Test
    void aDatabaseThatComesBackUnlocksTheWorldByItself() throws Exception {
        Files.writeString(file, good);
        store.failure = new IOException("connection refused");
        boot();
        assertLocked();
        waitForRetries();
        assertLocked();

        store.failure = null;
        waitForRetries();
        waitForRetries();
        waitForRetries();
        waitForRetries();
        waitForRetries();
        assertUnlocked();
    }

    @Test
    void aSlowLoadKeepsTheWorldLockedUntilItEnds() throws Exception {
        boot();
        final WorldMock late = server.addSimpleWorld("late");
        Files.writeString(file.resolveSibling("late.yml"), good);
        store.gate = new CountDownLatch(1);
        container.load(late);
        world = late;

        assertLocked();
        store.gate.countDown();
        server.getScheduler().waitAsyncTasksFinished();
        assertUnlocked();
    }

    @Test
    void aWorldNobodyAnnouncedIsLockedAndThenPickedUp() throws Exception {
        boot();
        final WorldMock quiet = server.addSimpleWorld("quiet");
        Files.writeString(file.resolveSibling("quiet.yml"), good);
        world = quiet;

        assertLocked();
        waitForRetries();
        assertUnlocked();
    }

    @Test
    void unloadingALockedWorldWritesNothing() throws Exception {
        Files.writeString(file, "regions: [broken");
        boot();
        container.unload(world);
        server.getScheduler().waitAsyncTasksFinished();
        container.saveAllBlocking(1, 10);

        assertEquals("regions: [broken", Files.readString(file));
    }

    @Test
    void anEditThroughTheApiOnALockedWorldIsRefusedAndNotSaved() throws Exception {
        Files.writeString(file, "regions: [broken");
        boot();
        final RegionManager manager = container.get(world);
        assertNotNull(manager);

        assertNull(container.editor(world));
        final ProtectedCuboidRegion fresh =
            new ProtectedCuboidRegion("fresh", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9));
        assertThrows(IllegalStateException.class, () -> manager.addRegion(fresh));
        assertThrows(IllegalStateException.class, () -> manager.addRegionIfAbsent(fresh));
        assertThrows(IllegalStateException.class, () -> manager.redefineRegion(fresh));
        for (final ProtectedRegion region : manager.getRegions()) {
            assertThrows(IllegalStateException.class, () -> manager.removeRegion(region.getId()));
            assertThrows(IllegalStateException.class, () -> region.setFlag(Flags.BUILD, State.ALLOW));
            assertThrows(IllegalStateException.class, () -> region.setFlagGroup(Flags.BUILD, RegionGroupHolder.OWNERS));
            assertThrows(IllegalStateException.class, () -> region.setPriority(-5));
            assertThrows(IllegalStateException.class, () -> region.setParent(fresh));
            assertThrows(IllegalStateException.class, () -> region.getOwners().addPlayer(player.getUniqueId()));
            assertThrows(IllegalStateException.class, () -> region.getOwners().addPlayers(List.of(player.getUniqueId())));
            assertThrows(IllegalStateException.class, () -> region.getMembers().addGroup("staff"));
        }
        assertLocked();
        saveEverywhere();
        assertEquals("regions: [broken", Files.readString(file));
    }

    private static final class RegionGroupHolder {
        static final com.tricrotism.uworldguard.flags.RegionGroup OWNERS =
            com.tricrotism.uworldguard.flags.RegionGroup.OWNERS;
    }

    @Test
    void aNewWorldWithoutAFileIsOpen() {
        boot();
        assertTrue(mayBreak(-100));
    }
}

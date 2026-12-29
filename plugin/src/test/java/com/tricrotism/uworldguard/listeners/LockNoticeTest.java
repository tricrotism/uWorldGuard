package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.InlineAsync;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.storage.YamlRegionStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Staff who may reload are told in game which world is locked, why and what to do. Nobody else is, since
 * the reason names files of the server.
 */
class LockNoticeTest {

    @TempDir
    private Path folder;
    private Path file;
    private ServerMock server;
    private PluginMock plugin;
    private RegionContainerImpl container;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        InlineAsync.install(server);
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        server.addSimpleWorld("world");
        file = Files.createDirectories(folder.resolve("regions")).resolve("world.yml");
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private void boot(final RegionStore store) {
        container = new RegionContainerImpl(plugin, store);
        container.loadAll();
        final LockNotice notice = new LockNotice(plugin, container);
        server.getPluginManager().registerEvents(notice, plugin);
        container.watchLocks(notice::changed);
    }

    private void seconds(final int count) {
        server.getScheduler().performTicks(20L * count);
    }

    private PlayerMock staff() {
        final PlayerMock player = server.addPlayer();
        player.addAttachment(plugin, "uworldguard.reload", true);
        return player;
    }

    private static List<String> told(final PlayerMock player) {
        final List<String> lines = new ArrayList<>();
        for (Component line = player.nextComponentMessage(); line != null; line = player.nextComponentMessage()) {
            lines.add(PlainTextComponentSerializer.plainText().serialize(line));
        }
        lines.removeIf(line -> line.contains("joined the game"));
        return lines;
    }

    @Test
    void staffWhoJoinAreToldWhatIsLockedAndOthersAreNot() throws Exception {
        Files.writeString(file, "regions:\n  spawn:\n    type: cuboid\n    type: cuboid\n");
        boot(new YamlRegionStore(folder.toFile()));
        final PlayerMock admin = staff();
        final PlayerMock guest = server.addPlayer();
        seconds(3);

        final List<String> lines = told(admin);
        assertEquals(1, lines.size(), lines.toString());
        final String line = lines.getFirst();
        assertTrue(line.contains("Locked: world.") && line.contains("'type' is there twice in region 'spawn'")
            && line.contains("world.yml") && line.contains("/uwg reload"), line);
        assertEquals(List.of(), told(guest));
    }

    @Test
    void staffOnlineAreToldOnceWhenAWorldLocksWhenAReloadFailsAndWhenItOpens() throws Exception {
        boot(new YamlRegionStore(folder.toFile()));
        final PlayerMock admin = staff();
        final PlayerMock guest = server.addPlayer();
        seconds(3);
        assertEquals(List.of(), told(admin));

        Files.writeString(file.resolveSibling("late.yml"), "regions: [broken");
        container.load(server.addSimpleWorld("late"));
        seconds(3);
        List<String> lines = told(admin);
        assertTrue(lines.size() == 1 && lines.getFirst().contains("Locked: late."), lines.toString());

        seconds(900);
        assertEquals(List.of(), told(admin), "nothing has changed");

        Files.writeString(file.resolveSibling("late.yml"), "something: else\n");
        container.retryLocked((_, _) -> {});
        seconds(3);
        lines = told(admin);
        assertTrue(lines.size() == 1 && lines.getFirst().contains("holds nothing under"), lines.toString());

        Files.writeString(file.resolveSibling("late.yml"), "regions: {}\n");
        container.retryLocked((_, _) -> {});
        seconds(3);
        lines = told(admin);
        assertTrue(lines.size() == 1 && lines.getFirst().contains("regions of late are loaded"), lines.toString());
        assertEquals(List.of(), told(guest));
    }

    @Test
    void staffToldOnJoinAreToldWhenTheWorldOpens() throws Exception {
        Files.writeString(file, "regions: [broken");
        boot(new YamlRegionStore(folder.toFile()));
        final PlayerMock admin = staff();
        seconds(3);
        assertEquals(1, told(admin).size());

        Files.writeString(file, "regions: {}\n");
        container.retryLocked((_, _) -> {});
        seconds(3);
        final List<String> lines = told(admin);
        assertTrue(lines.size() == 1 && lines.getFirst().contains("regions of world are loaded"), lines.toString());
    }

    @Test
    void worldsWithTheSameReasonShareAMessage() {
        server.addSimpleWorld("world_nether");
        boot(new RegionStore() {
            @Override
            public void load(final String worldName, final RegionManager manager) throws Exception {
                throw new IOException("the database does not answer");
            }

            @Override
            public boolean isDown() {
                return true;
            }

            @Override
            public void save(final String worldName, final RegionManager manager) {}
        });
        final PlayerMock admin = staff();
        seconds(3);

        final List<String> lines = told(admin);
        assertTrue(lines.size() == 1 && lines.getFirst().contains("Locked: world, world_nether."), lines.toString());
    }

    /**
     * Database drivers say how long ago the last answer was.
     */
    @Test
    void aReasonWithChangingNumbersIsToldOnceAndAgainAfterAFailedReload() {
        final int[] tries = {0};
        boot(new RegionStore() {
            @Override
            public void load(final String worldName, final RegionManager manager) throws Exception {
                if (!worldName.equals("world")) {
                    throw new IOException("the last answer was " + ++tries[0] + ",012 milliseconds ago");
                }
            }

            @Override
            public void save(final String worldName, final RegionManager manager) {}
        });
        final PlayerMock admin = staff();
        container.load(server.addSimpleWorld("late"));
        seconds(3);
        assertEquals(1, told(admin).size());

        seconds(1200);
        assertTrue(tries[0] > 5, tries[0] + " tries");
        assertEquals(List.of(), told(admin));

        container.retryLocked((_, _) -> {});
        seconds(3);
        final List<String> lines = told(admin);
        assertTrue(lines.size() == 1 && lines.getFirst().contains(tries[0] + ",012 milliseconds"), lines.toString());
        seconds(1200);
        assertEquals(List.of(), told(admin));
    }

    @Test
    void aLockedWorldThatIsUnloadedIsNotCalledOpen() throws Exception {
        boot(new YamlRegionStore(folder.toFile()));
        final PlayerMock admin = staff();
        Files.writeString(file.resolveSibling("late.yml"), "regions: [broken");
        final org.bukkit.World late = server.addSimpleWorld("late");
        container.load(late);
        seconds(3);
        told(admin);
        container.unload(late);
        server.addSimpleWorld("other");
        container.load(server.getWorld("other"));
        seconds(30);

        assertEquals(List.of(), told(admin));
    }
}

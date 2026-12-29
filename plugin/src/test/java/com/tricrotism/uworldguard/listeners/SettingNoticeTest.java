package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.InlineAsync;
import com.tricrotism.uworldguard.config.SettingReader;
import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.storage.YamlRegionStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What is unclear is named with its value and what is used instead, for staff only, and never a value that
 * can hold the password of the database.
 */
class SettingNoticeTest {

    private static final String SECRET = "hunter2";

    @TempDir
    private Path folder;
    private ServerMock server;
    private PluginMock plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        InlineAsync.install(server);
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        server.addSimpleWorld("world");
    }

    @AfterEach
    void tearDown() {
        new Settings().load(new YamlConfiguration());
        MockBukkit.unmock();
    }

    private static void load(final String text) throws Exception {
        final YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(text);
        new Settings().load(config);
    }

    private static List<String> told(final PlayerMock player) {
        final List<String> lines = new ArrayList<>();
        for (Component line = player.nextComponentMessage(); line != null; line = player.nextComponentMessage()) {
            lines.add(PlainTextComponentSerializer.plainText().serialize(line));
        }
        lines.removeIf(line -> !line.contains("Unclear") && !line.contains("more are in"));
        return lines;
    }

    private List<String> toldOnJoin(final boolean staff) {
        final PlayerMock player = server.addPlayer();
        if (staff) {
            player.addAttachment(plugin, "uworldguard.reload", true);
        }
        server.getScheduler().performTicks(60);
        return told(player);
    }

    @Test
    void staffReadOnJoinWhatIsUnclearInTheSettingsAndTheRegions() throws Exception {
        load("regions:\n  membership-grants-trust: maybe\n");
        Files.createDirectories(folder.resolve("regions"));
        Files.writeString(folder.resolve("regions").resolve("world.yml"),
            "regions:\n  shop:\n    type: cuboid\n    min: [0, 0, 0]\n    max: [9, 9, 9]\n    flags:\n      pvp: dney\n");
        final RegionContainerImpl container = new RegionContainerImpl(plugin, new YamlRegionStore(folder.toFile()));
        container.loadAll();
        SettingNotice.register(plugin, container);

        final List<String> lines = toldOnJoin(true);
        assertEquals(2, lines.size(), lines.toString());
        assertEquals("Unclear in config.yml: regions.membership-grants-trust is 'maybe', false is used.", lines.getFirst());
        assertEquals("Unclear in world 'world': flag pvp of region 'shop' is 'dney', deny is used.", lines.getLast());
        assertEquals(List.of(), toldOnJoin(false));
    }

    @Test
    void nothingIsSaidWhenAllIsClear() throws Exception {
        load("regions:\n  membership-grants-trust: false\n  safezone-isolation: \"true\"\nworlds: {}\nselection:\n");
        assertEquals(List.of(), SettingReader.allUnclear());
        assertEquals(List.of(), SettingReader.allHeeded(), "true is what applied before too");
        SettingNotice.register(plugin, new RegionContainerImpl(plugin, new YamlRegionStore(folder.toFile())));
        assertEquals(List.of(), toldOnJoin(true));
    }

    @Test
    void aValueThatWasIgnoredBeforeIsNamedOnceItCounts() throws Exception {
        load("regions:\n  membership-grants-trust: \"false\"\nstorage:\n  auto-save-minutes: '20'\n");
        assertEquals(List.of("storage.auto-save-minutes is '20' (was 5)", "regions.membership-grants-trust is 'false' (was true)"),
            SettingReader.allHeeded());
    }

    @Test
    void noValueOfTheDatabaseIsEverShown() throws Exception {
        load("storage:\n  sql:\n    connect-timeout-seconds: " + SECRET + "\n    read-timeout-seconds: '77'\n");
        assertEquals(1, SettingReader.allUnclear().size());
        assertTrue(SettingReader.allUnclear().getFirst().contains("connect-timeout-seconds is not shown here"));
        assertFalse(SettingReader.allHeeded().toString().contains("77"));

        for (final String text : new String[]{"storage:\n  sql: " + SECRET + "\n", "storage: " + SECRET + "\n",
            "regions: jdbc:mysql://root:" + SECRET + "@h/db\n", "updates:\n  check: root:" + SECRET + "\n",
            "logging:\n  verbose: password=" + SECRET + "\n", "worlds: {}\nmovement: [" + SECRET + "]\n"}) {
            load(text);
            assertEquals(1, SettingReader.allUnclear().size(), text);
            assertFalse(SettingReader.allUnclear().toString().contains(SECRET), text);
        }
    }

    @Test
    void manyUnclearSettingsDoNotFloodTheChat() throws Exception {
        load("regions:\n  membership-grants-trust: a\n  safezone-isolation: a\n  stop-ghost-climb: a\n  infinite-effects: a\n"
            + "  bypass-join-location: a\nupdates:\n  check: a\nlogging:\n  verbose: a\n");
        SettingNotice.register(plugin, new RegionContainerImpl(plugin, new YamlRegionStore(folder.toFile())));
        final List<String> lines = toldOnJoin(true);
        assertEquals(6, lines.size(), lines.toString());
        assertEquals("2 more are in the console.", lines.getLast());
    }
}

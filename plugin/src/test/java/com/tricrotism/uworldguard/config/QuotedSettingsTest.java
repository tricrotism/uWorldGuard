package com.tricrotism.uworldguard.config;

import com.tricrotism.uworldguard.blacklist.Blacklist;
import com.tricrotism.uworldguard.blacklist.BlacklistService;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCylinderRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.storage.RegionSerializer;
import com.tricrotism.uworldguard.text.MessageService;
import org.bukkit.Material;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What an admin has written counts, whether or not it is in quotes. Where nobody can tell what it means,
 * nothing gets less protected than it may have been meant to be.
 */
class QuotedSettingsTest {

    private static final UUID OWNER = UUID.fromString("51460127-e567-461a-8379-1e3ad4c403f1");

    private ServerMock server;
    private PluginMock plugin;
    private WorldMock world;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("arena");
    }

    @AfterEach
    void tearDown() {
        final YamlConfiguration nothing = new YamlConfiguration();
        new Settings().load(nothing);
        EventGate.load(nothing, plugin.getLogger());
        InteractionWhitelist.load(nothing, plugin.getLogger());
        MockBukkit.unmock();
    }

    private static YamlConfiguration config(final String text) {
        final YamlConfiguration config = new YamlConfiguration();
        assertDoesNotThrow(() -> config.loadFromString(text));
        return config;
    }

    private static Settings settings(final String text) {
        final Settings settings = new Settings();
        settings.load(config(text));
        return settings;
    }

    @ParameterizedTest
    @CsvSource({"'\"false\"',false", "'''false''',false", "'\"off\"',false", "'\"No\"',false", "0,false", "'\" false \"',false",
        "'\"true\"',true", "'\"on\"',true", "1,true", "true,true", "false,false"})
    void aYesOrNoCountsAsWhatItSays(final String written, final boolean meant) {
        final Settings settings = settings("regions:\n  membership-grants-trust: " + written + "\n  safezone-isolation: " + written
            + "\n  stop-ghost-climb: " + written + "\n  infinite-effects: " + written + "\n  bypass-join-location: " + written
            + "\nupdates:\n  check: " + written + "\nlogging:\n  verbose: " + written + "\n");

        assertEquals(meant, settings.membershipGrantsTrust());
        assertEquals(meant, settings.safezoneIsolation());
        assertEquals(meant, settings.stopGhostClimb());
        assertEquals(meant, settings.infiniteEffects());
        assertEquals(meant, settings.bypassJoinLocation());
        assertEquals(meant, settings.updateCheck());
        assertEquals(meant, settings.verboseLogging());
    }

    @ParameterizedTest
    @ValueSource(strings = {"maybe", "[true]", "{a: b}", "2"})
    void anUnclearYesOrNoProtectsMore(final String written) {
        final Settings settings = settings("regions:\n  membership-grants-trust: " + written + "\n  safezone-isolation: " + written
            + "\n  stop-ghost-climb: " + written + "\n  infinite-effects: " + written + "\n  bypass-join-location: " + written + "\n");

        assertFalse(settings.membershipGrantsTrust());
        assertTrue(settings.safezoneIsolation());
        assertTrue(settings.stopGhostClimb());
        assertFalse(settings.infiniteEffects());
        assertFalse(settings.bypassJoinLocation());
    }

    @Test
    void aNumberInQuotesCountsAndOneThatIsNoneDoesNot() {
        final Settings quoted = settings("storage:\n  auto-save-minutes: \"20\"\n  unload-save-wait-seconds: ' 7 '\n"
            + "  shutdown-save-limit-seconds: '0'\nmovement:\n  task-interval-ticks: '9'\n");
        assertEquals(20, quoted.autoSaveMinutes());
        assertEquals(7, quoted.unloadSaveWaitSeconds());
        assertEquals(0, quoted.shutdownSaveLimitSeconds());

        final Settings unclear = settings("storage:\n  auto-save-minutes: 99999999999\n  unload-save-wait-seconds: 5 minutes\n");
        assertEquals(5, unclear.autoSaveMinutes(), "cut to 32 bits this was a negative number, which saves never");
        assertEquals(10, unclear.unloadSaveWaitSeconds());
    }

    private boolean skips(final String events, final String name) {
        EventGate.load(config("worlds:\n  arena:\n    events:\n" + events), plugin.getLogger());
        return EventGate.disabled(world, name);
    }

    @Test
    void theEventsOfAWorldCountInQuotesAndWithoutAList() {
        assertTrue(skips("      disabled: BlockBreakEvent\n", "BlockBreakEvent"));
        assertTrue(skips("      disabled: BlockBreakEvent, BlockPlaceEvent\n", "BlockPlaceEvent"));
        assertTrue(skips("      whitelist-mode: \"true\"\n      disabled: [BlockBreakEvent]\n", "BlockPlaceEvent"));
        assertFalse(skips("      whitelist-mode: \"true\"\n      disabled: [BlockBreakEvent]\n", "BlockBreakEvent"));
        assertTrue(skips("      whitelist-mode: 'false'\n      disabled: [BlockBreakEvent]\n", "BlockBreakEvent"));
    }

    @Test
    void aWorldWhoseEventsAreUnclearIsProtectedAsAnyOther() {
        for (final String unclear : new String[]{"      whitelist-mode: maybe\n      disabled: [BlockBreakEvent]\n",
            "      whitelist-mode: true\n      disabled: {a: b}\n", "      whitelist-mode: true\n      disabled: [[a]]\n"}) {
            assertFalse(skips(unclear, "BlockBreakEvent"), unclear);
            assertFalse(skips(unclear, "BlockPlaceEvent"), unclear);
        }
    }

    @Test
    void oneExemptBlockNeedsNoList() {
        InteractionWhitelist.load(config("interaction:\n  whitelist: note_block\nworlds:\n  arena:\n    interaction:\n"
            + "      whitelist: anvil, lectern\n"), plugin.getLogger());

        assertTrue(InteractionWhitelist.allows(world, Material.NOTE_BLOCK));
        assertTrue(InteractionWhitelist.allows(world, Material.LECTERN));
        assertFalse(InteractionWhitelist.allows(world, Material.CHEST));
    }

    private Blacklist blacklist(final String text) {
        final BlacklistService service = new BlacklistService(plugin, new MessageService(plugin));
        service.load(config(text), plugin.getLogger());
        return service.forWorld(world);
    }

    @ParameterizedTest
    @CsvSource({"'\"true\"',true", "'\"false\"',false", "maybe,true", "[a],true", "true,true", "false,false"})
    void theBlacklistModeCountsInQuotesAndRefusesWhenUnclear(final String written, final boolean whitelist) {
        final String entries = "  entries:\n  - items: [tnt]\n";
        assertEquals(whitelist, blacklist("blacklist:\n  use-as-whitelist: " + written + "\n" + entries).whitelist());
        assertEquals(whitelist, blacklist("blacklist:\n" + entries + "worlds:\n  arena:\n    blacklist:\n      use-as-whitelist: "
            + written + "\n").whitelist());
    }

    @Test
    void oneBlacklistEntryNeedsNoList() {
        final Blacklist list = blacklist("blacklist:\n  entries:\n    items: tnt\n    on-place: deny\n");
        assertNotNull(list);
        assertNotNull(list.entriesFor(Material.TNT));
    }

    @Test
    void theCooldownOfMessagesCountsInQuotes() throws Exception {
        final Path file = plugin.getDataFolder().toPath().resolve("messages.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "cooldown-seconds: \"0\"\nmessages:\n  no-permission: no\n");
        assertEquals(0, new MessageService(plugin).cooldownSeconds());
    }

    /**
     * Adding what is new under it replaced the value, and with it the only trace of the mistake.
     */
    @Test
    void aValueWhereASectionBelongsIsLeftForTheAdminToSee() throws Exception {
        final Path file = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "regions: strict\nstorage:\n  type: yaml\n");
        ConfigUpdater.merge(plugin, file.toFile(), "config.yml");
        assertTrue(Files.readString(file).contains("regions: strict"), Files.readString(file));
    }

    private static ProtectedRegion region(final String text) throws Exception {
        final RegionManager manager = new RegionManager();
        new RegionSerializer().fromYaml("regions:\n  shop:\n    type: cuboid\n    min: [0, 0, 0]\n    max: [9, 9, 9]\n" + text, manager);
        final ProtectedRegion region = manager.getRegion("shop");
        assertNotNull(region);
        return region;
    }

    @Test
    void theValuesOfARegionCountInQuotesAndWithoutAList() throws Exception {
        assertEquals(20, region("    priority: \"20\"\n").getPriority());
        assertTrue(region("    owners:\n      players: " + OWNER + "\n").getOwners().containsPlayer(OWNER));
        assertTrue(region("    owners: [" + OWNER + "]\n").getOwners().containsPlayer(OWNER));
        assertTrue(region("    members:\n      groups: staff\n").getMembers().getGroups().contains("staff"));
        final ProtectedRegion flags = region("    flags:\n      pvp: \"off\"\n      godmode: \"on\"\n      feed-delay: \"3\"\n");
        assertEquals(State.DENY, flags.getFlag(Flags.PVP));
        assertEquals(true, flags.getFlag(Flags.GODMODE));
        assertEquals(3, flags.getFlag(Flags.FEED_DELAY));
    }

    @Test
    void anUnclearFlagProtectsMore() throws Exception {
        final ProtectedRegion region = region("    flags:\n      pvp: dney\n      tnt: [deny]\n      chest-access: allow\n"
            + "      chest-access-group: membrs\n      build: deny\n      build-group: membrs\n      disable-throw: maybe\n      godmode: maybe\n");

        assertEquals(State.DENY, region.getFlag(Flags.PVP));
        assertEquals(State.DENY, region.getFlag(Flags.TNT));
        assertEquals(RegionGroup.NONE, region.getFlagGroups().get(Flags.CHEST_ACCESS));
        assertNull(region.getFlagGroups().get(Flags.BUILD));
        assertEquals(true, region.getFlag(Flags.DISABLE_THROW));
        assertNull(region.getFlag(Flags.GODMODE));
    }

    @Test
    void theHeightsOfARegionCountInQuotesAndRefuseTheFileWhenUnclear() throws Exception {
        final String tower = "regions:\n  tower:\n    type: cylinder\n    center-x: 0\n    center-z: 0\n    radius-x: '5'\n"
            + "    radius-z: 5\n    min-y: -64\n    max-y: ";
        final RegionManager manager = new RegionManager();
        new RegionSerializer().fromYaml(tower + "\"320\"\n", manager);
        final ProtectedRegion region = manager.getRegion("tower");
        assertInstanceOf(ProtectedCylinderRegion.class, region);
        assertTrue(region.contains(4, 300, 0));

        for (final String unclear : new String[]{"high", "[320]", "99999999999"}) {
            assertThrows(InvalidConfigurationException.class,
                () -> new RegionSerializer().fromYaml(tower + unclear + "\n", new RegionManager()), unclear);
        }
        assertThrows(InvalidConfigurationException.class, () -> region("    flags: deny everything\n"));
        assertDoesNotThrow(() -> region("    flags: []\n"));
    }

    @Test
    void noPointOfAPolygonIsLeftOut() throws Exception {
        final RegionManager manager = new RegionManager();
        new RegionSerializer().fromYaml("regions:\n  yard:\n    type: polygon\n    points: [[0, 0], \"20,0\", [20, 20], \"0,20\"]\n"
            + "    min-y: '0'\n    max-y: '99'\n", manager);
        final ProtectedRegion region = manager.getRegion("yard");
        assertNotNull(region);
        assertTrue(region.contains(2, 50, 15) && region.contains(18, 50, 5));
    }
}

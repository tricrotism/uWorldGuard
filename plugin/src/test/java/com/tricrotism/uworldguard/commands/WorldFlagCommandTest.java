package com.tricrotism.uworldguard.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.tricrotism.uworldguard.commands.framework.CommandTree;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.region.RegionEdits;
import com.tricrotism.uworldguard.selection.Selection;
import com.tricrotism.uworldguard.selection.SelectionService;
import net.kyori.adventure.text.event.ClickEvent;
import org.mockbukkit.mockbukkit.world.WorldMock;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The {@code -w <world>} flag, run through the real command tree in a Brigadier dispatcher as the
 * server would: what the console can reach with it, and that it does not swallow or get swallowed
 * by the arguments around it.
 */
class WorldFlagCommandTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    /**
     * The command nodes these tests run as a player. {@code uworldguard.region.flag.console} is left
     * out on purpose.
     */
    private static final List<String> PLAYER_NODES = List.of(
        "uworldguard.region.define", "uworldguard.region.list", "uworldguard.region.info",
        "uworldguard.region.flag", "uworldguard.region.priority", "uworldguard.region.members");

    /**
     * Only the sender, which is all the command tree reads.
     */
    private record SenderStack(CommandSender sender) implements CommandSourceStack {

        @Override
        public CommandSender getSender() {
            return sender;
        }

        @Override
        public @Nullable Entity getExecutor() {
            return sender instanceof Entity entity ? entity : null;
        }

        @Override
        public Location getLocation() {
            return sender instanceof Entity entity ? entity.getLocation()
                : Bukkit.getWorlds().getFirst().getSpawnLocation();
        }

        @Override
        public CommandSourceStack withLocation(final Location location) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CommandSourceStack withExecutor(final Entity executor) {
            throw new UnsupportedOperationException();
        }
    }

    private ServerMock server;
    private CommandDispatcher<CommandSourceStack> commands;
    private ProtectedCuboidRegion spawn;
    private RegionContainerImpl container;
    private PluginMock plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        final WorldMock arena = server.addSimpleWorld("arena");
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        final RegionManager manager = container.get(arena);
        assertNotNull(manager);
        spawn = new ProtectedCuboidRegion("spawn", BlockVector3.at(0, 0, 0), BlockVector3.at(32, 255, 32));
        manager.addRegion(spawn);

        commands = dispatcher(new RegionCommands(null, container, null, null, null));
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private static CommandDispatcher<CommandSourceStack> dispatcher(final RegionCommands handler) {
        final CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(CommandTree.of(Logger.getLogger("WorldFlagCommandTest"), handler).node("rg"));
        return dispatcher;
    }

    private void run(final CommandSender sender, final String line) {
        run(commands, sender, line);
    }

    /**
     * Runs {@code line} and fails unless it reached the handler. A line the library refuses itself, or
     * that Brigadier cannot parse, never gets that far.
     */
    private static void run(
        final CommandDispatcher<CommandSourceStack> dispatcher, final CommandSender sender, final String line
    ) {
        try {
            assertEquals(com.mojang.brigadier.Command.SINGLE_SUCCESS, dispatcher.execute(line, new SenderStack(sender)),
                line + " did not reach its handler");
        } catch (final CommandSyntaxException e) {
            throw new AssertionError(line + ": " + e.getMessage(), e);
        }
    }

    private List<String> suggest(final CommandSender sender, final String line) {
        final List<String> texts = new ArrayList<>();
        for (final Suggestion suggestion : commands.getCompletionSuggestions(
            commands.parse(line, new SenderStack(sender))).join().getList()) {
            texts.add(suggestion.getRange().getStart() + ":" + suggestion.getText());
        }
        return texts;
    }

    @Test
    void aListFlagEntryCompletesAfterACommaAndASpace() {
        final List<String> offered = suggest(server.getConsoleSender(), "rg flag spawn deny-spawn zombie, ske");

        assertTrue(offered.containsAll(List.of("33:skeleton", "33:skeleton_horse")), offered.toString());
    }

    private PlayerMock addPlayer() {
        final PlayerMock player = server.addPlayer();
        for (final String node : PLAYER_NODES) {
            player.addAttachment(plugin, node, true);
        }
        return player;
    }

    @ParameterizedTest
    @ValueSource(strings = {"addmember spawn g:staff", "addmember spawn Notch", "addowner spawn g:staff",
        "removemember spawn g:staff", "removeowner spawn Notch"})
    void everyMemberCommandRefusesInALockedWorld(final String command) {
        final RegionContainerImpl locked = new RegionContainerImpl(plugin, new RegionStore() {
            @Override
            public void load(final String worldName, final RegionManager manager) throws IOException {
                throw new IOException("the file is damaged");
            }

            @Override
            public void save(final String worldName, final RegionManager manager) {}
        });
        locked.loadAll();
        final PlayerMock player = addPlayer();

        run(dispatcher(new RegionCommands(null, locked, null, null, null)), player, "rg " + command + " -w arena");

        final Component answer = player.nextComponentMessage();
        assertNotNull(answer);
        final String text = PlainTextComponentSerializer.plainText().serialize(answer);
        assertTrue(text.startsWith("arena is locked, because its regions are not loaded."), text);
    }

    @Test
    void theConsoleSetsAFlagInANamedWorld() {
        run(server.getConsoleSender(), "rg flag spawn pvp deny -w arena");

        assertEquals(State.DENY, spawn.getFlag(Flags.PVP));
    }

    @Test
    void aValueWithSpacesKeepsItsWordsAndLosesTheWorldFlag() {
        run(server.getConsoleSender(), "rg flag spawn deny-message Keep out -w arena");

        assertEquals("Keep out", spawn.getFlag(Flags.DENY_MESSAGE));
    }

    @Test
    void anEscapedNewlineBecomesALineBreak() {
        run(server.getConsoleSender(), "rg flag spawn deny-message First\\nSecond \\\\n kept -w arena");

        assertEquals("First\nSecond \\n kept", spawn.getFlag(Flags.DENY_MESSAGE));
    }

    @Test
    void aNegativeValueIsNotReadAsAFlag() {
        run(server.getConsoleSender(), "rg flag spawn walk-speed -0.5 -w arena");

        assertEquals(-0.5, spawn.getFlag(Flags.WALK_SPEED));
    }

    @Test
    void aGroupAfterTheValueStillQualifiesTheFlag() {
        run(server.getConsoleSender(), "rg flag spawn pvp deny -g members -w arena");

        assertEquals(State.DENY, spawn.getFlag(Flags.PVP));
        assertEquals(com.tricrotism.uworldguard.flags.RegionGroup.MEMBERS, spawn.getFlagGroup(Flags.PVP));
    }

    @Test
    void aNegativePriorityIsNotReadAsAFlag() {
        run(server.getConsoleSender(), "rg priority spawn -5 -w arena");

        assertEquals(-5, spawn.getPriority());
    }

    @Test
    void theConsoleIsToldToNameAWorld() {
        run(server.getConsoleSender(), "rg priority spawn 7");

        assertEquals(0, spawn.getPriority());
    }

    @Test
    void aPlayerReachesAnotherWorld() {
        final PlayerMock player = addPlayer();

        run(player, "rg priority spawn 7 -w arena");

        assertEquals(7, spawn.getPriority());
    }

    @Test
    void listTakesTheWorldFlagWithoutAPage() {
        final PlayerMock player = addPlayer();

        run(player, "rg list -w arena");

        final net.kyori.adventure.text.Component listing = player.nextComponentMessage();
        assertNotNull(listing);
        assertTrue(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
            .serialize(listing).contains("in arena"));
    }

    @Test
    void listStillTakesAPageBeforeTheWorldFlag() {
        final PlayerMock player = addPlayer();

        run(player, "rg list 1 -w arena");

        final net.kyori.adventure.text.Component listing = player.nextComponentMessage();
        assertNotNull(listing);
        assertTrue(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
            .serialize(listing).contains("page 1/1"));
    }

    @Test
    void anUnknownWorldChangesNothing() {
        run(server.getConsoleSender(), "rg priority spawn 7 -w nowhere");

        assertEquals(0, spawn.getPriority());
    }

    @Test
    void anOrderRanksTheFirstRegionAbove() {
        final ProtectedCuboidRegion zone =
            new ProtectedCuboidRegion("zone", BlockVector3.at(0, 0, 0), BlockVector3.at(64, 255, 64));
        zone.setPriority(50);
        spawn.setPriority(25);
        final RegionManager manager = container.get(server.getWorld("arena"));
        assertNotNull(manager);
        manager.addRegion(zone);

        run(server.getConsoleSender(), "rg priority spawn>zone -w arena");

        assertTrue(spawn.getPriority() > zone.getPriority(), spawn.getPriority() + " vs " + zone.getPriority());
    }

    @Test
    void aGroupMemberKeepsItsColon() {
        run(server.getConsoleSender(), "rg addmember spawn g:staff -w arena");

        assertTrue(spawn.getMembers().getGroups().contains("staff"), spawn.getMembers().getGroups().toString());
    }

    @Test
    void hereReportsBuildingAPassthroughRegionAllows() {
        final ProtectedCuboidRegion warzone =
            new ProtectedCuboidRegion("warzone", BlockVector3.at(0, 0, 0), BlockVector3.at(64, 255, 64));
        warzone.setPriority(50);
        warzone.setFlag(Flags.BUILD, State.DENY);
        warzone.setFlag(Flags.BLOCK_PLACE, State.DENY);
        warzone.setFlag(Flags.BLOCK_BREAK, State.DENY);
        spawn.setPriority(60);
        spawn.setFlag(Flags.PASSTHROUGH, State.ALLOW);
        spawn.setFlag(Flags.BUILD, State.ALLOW);
        spawn.setFlag(Flags.BLOCK_PLACE, State.ALLOW);
        spawn.setFlag(Flags.BLOCK_BREAK, State.ALLOW);
        final RegionManager manager = container.get(server.getWorld("arena"));
        assertNotNull(manager);
        manager.addRegion(warzone);
        final PlayerMock player = addPlayer();
        player.teleport(new Location(server.getWorld("arena"), 10, 64, 10));

        run(player, "rg here");

        final Component shown = player.nextComponentMessage();
        assertNotNull(shown);
        final String text = PlainTextComponentSerializer.plainText().serialize(shown);
        assertTrue(text.contains("place blocks here: yes, break: yes"), text);
    }

    @Test
    void flagsWithNoIdListsTheRegionYouStandIn() {
        spawn.setFlag(Flags.PVP, State.DENY);
        final PlayerMock player = addPlayer();
        player.teleport(new Location(server.getWorld("arena"), 10, 64, 10));

        run(player, "rg flags");

        final Component shown = player.nextComponentMessage();
        assertNotNull(shown);
        final String text = PlainTextComponentSerializer.plainText().serialize(shown).toLowerCase(Locale.ROOT);
        assertTrue(text.contains("flags on spawn") && text.contains("pvp: deny"), text);
    }

    private static String plain(final Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void priorityWithOnlyAWorldAsksForARegion() {
        final PlayerMock player = addPlayer();

        assertDoesNotThrow(() -> run(player, "rg priority -w arena"));

        final Component shown = player.nextComponentMessage();
        assertNotNull(shown);
        assertTrue(plain(shown).contains("Name a region"), plain(shown));
    }

    @Test
    void priorityCompletesTheWorldAfterTheFlag() {
        final List<String> suggested = new RegionCommands(null, container, null, null, null)
            .suggestPriorityArgs(null, "spawn 5 -w ar");

        assertEquals(List.of("spawn 5 -w arena"), suggested);
    }

    @Test
    void flagsInAnotherWorldNeverShowsARegionFromYourOwn() {
        final RegionManager home = container.get(server.getWorld("world"));
        assertNotNull(home);
        home.addRegion(new ProtectedCuboidRegion("home", BlockVector3.at(0, 0, 0), BlockVector3.at(32, 255, 32)));
        final PlayerMock player = addPlayer();
        player.teleport(new Location(server.getWorld("world"), 10, 64, 10));

        run(player, "rg flags -w arena");

        final Component shown = player.nextComponentMessage();
        assertNotNull(shown);
        assertTrue(plain(shown).contains("Flags on __global__"), plain(shown));
    }

    private static void collectSuggestions(final Component component, final List<String> into) {
        final ClickEvent click = component.clickEvent();
        if (click != null && click.action() == ClickEvent.Action.SUGGEST_COMMAND) {
            into.add(click.value());
        }
        for (final Component child : component.children()) {
            collectSuggestions(child, into);
        }
    }

    @Test
    void aFlagTooLongForChatGetsNoClickToEdit() {
        spawn.setFlag(Flags.DENY_MESSAGE, "x".repeat(300));
        spawn.setFlag(Flags.PVP, State.DENY);
        final PlayerMock player = addPlayer();

        run(player, "rg flags spawn -w arena");

        final Component shown = player.nextComponentMessage();
        assertNotNull(shown);
        final List<String> suggestions = new ArrayList<>();
        collectSuggestions(shown, suggestions);
        assertTrue(suggestions.stream().anyMatch(s -> s.startsWith("/uwg flag spawn pvp")), suggestions.toString());
        assertTrue(suggestions.stream().allMatch(s -> s.length() <= RegionCommands.CHAT_INPUT_LIMIT),
            suggestions.toString());
    }

    @Test
    void commandOnEntryNeedsTheCommandFlagNode() {
        final PlayerMock helper = addPlayer();

        run(helper, "rg flag spawn command-on-entry lp user Helper permission set * -w arena");

        assertNull(spawn.getFlag(Flags.COMMAND_ON_ENTRY));
    }

    @Test
    void commandOnEntryIsSetWithTheNode() {
        final PlayerMock admin = addPlayer();
        admin.addAttachment(plugin, RegionEdits.CONSOLE_FLAG_NODE, true);

        run(admin, "rg flag spawn command-on-entry spawn -w arena");

        assertEquals("spawn", spawn.getFlag(Flags.COMMAND_ON_ENTRY));
    }

    @Test
    void aSelectionInAnotherWorldDefinesNothing() {
        final SelectionService selection = new SelectionService(plugin, new Settings());
        final CommandDispatcher<CommandSourceStack> withSelection =
            dispatcher(new RegionCommands(null, container, selection, null, null));
        final PlayerMock player = addPlayer();
        player.teleport(new Location(server.getWorld("world"), 10, 64, 10));
        selection.setSelection(player, new Selection(server.getWorld("arena"),
            BlockVector3.at(100, 0, 100), BlockVector3.at(110, 10, 110)));

        run(withSelection, player, "rg define box");

        final RegionManager home = container.get(server.getWorld("world"));
        assertNotNull(home);
        assertNull(home.getRegion("box"));
    }
}

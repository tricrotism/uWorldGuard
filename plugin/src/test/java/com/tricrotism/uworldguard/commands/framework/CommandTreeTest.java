package com.tricrotism.uworldguard.commands.framework;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The command tree against a real Brigadier dispatcher: how a typed line binds, how flags and
 * greedy arguments share the end of a line, what each sender sees, what is suggested where, and
 * which annotation mistakes stop the plugin from enabling.
 */
class CommandTreeTest {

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

    public static final class Handler {

        final List<String> calls = new ArrayList<>();

        @Command("t|tt")
        @CommandDescription("The bare root")
        public void root(final CommandSender sender) {
            calls.add("root");
        }

        @Command("t|tt get|g <id> [extra]")
        @CommandDescription("Get one")
        @Permission("test.get")
        public void get(
            final CommandSender sender,
            @Argument(value = "id", suggestions = "ids") final String id,
            @Argument(value = "extra", suggestions = "ids") final @Nullable String extra,
            @CommandFlag(value = "world", aliases = "w", suggestions = "worlds") final @Nullable String world
        ) {
            calls.add("get " + id + " " + extra + " " + world);
        }

        @Command("t|tt set <id> <count> <on>")
        public void set(
            final CommandSender sender,
            @Argument("id") final String id,
            @Argument("count") final int count,
            @Argument("on") final boolean on
        ) {
            calls.add("set " + id + " " + count + " " + on);
        }

        @Command("t|tt say <text>")
        public void say(
            final CommandSender sender,
            @Argument(value = "text", suggestions = "phrases") @FlagYielding final String text,
            @CommandFlag(value = "loud", aliases = "l") final boolean loud,
            @CommandFlag(value = "world", aliases = "w", suggestions = "worlds") final @Nullable String world
        ) {
            calls.add("say [" + text + "] " + loud + " " + world);
        }

        @Command("t|tt raw <rest>")
        public void raw(final CommandSender sender, @Argument("rest") @Greedy final String rest) {
            calls.add("raw [" + rest + "]");
        }

        @Command("t|tt pick <id> [other]")
        public void pick(
            final CommandSender sender,
            @Argument("id") final String id,
            @Argument(value = "other", suggestions = "broken") final @Nullable String other,
            @CommandFlag(value = "world", aliases = "w", suggestions = "worlds") final @Nullable String world
        ) {
            calls.add("pick " + id + " " + other + " " + world);
        }

        @Command("t|tt note <id> <text>")
        public void note(
            final CommandSender sender,
            @Argument("id") final String id,
            @Argument(value = "text", suggestions = "notes") @Greedy final String text
        ) {
            calls.add("note " + id + " [" + text + "]");
        }

        @Suggestions("ids")
        public List<String> ids(final SuggestionContext context, final String input) {
            return List.of("alpha", "Alpine", "beta");
        }

        @Suggestions("worlds")
        public List<String> worlds(final SuggestionContext context, final String input) {
            return List.of("arena", "world");
        }

        @Suggestions("phrases")
        public List<String> phrases(final SuggestionContext context, final String input) {
            return List.of("hello world", "help me");
        }

        @Suggestions("notes")
        public List<String> notes(final SuggestionContext context, final String input) {
            return List.of(context.getOrDefault("id", "none") + "-note");
        }

        @Suggestions("broken")
        public List<String> broken(final SuggestionContext context, final String input) {
            throw new IllegalStateException("a provider that always fails");
        }
    }

    private static final Logger LOG = Logger.getLogger(CommandTreeTest.class.getName());

    private ServerMock server;
    private PluginMock plugin;
    private Handler handler;
    private CommandTree tree;
    private CommandDispatcher<CommandSourceStack> dispatcher;
    private PlayerMock player;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        handler = new Handler();
        tree = CommandTree.of(LOG, handler);
        dispatcher = new CommandDispatcher<>();
        final LiteralCommandNode<CommandSourceStack> root = tree.node("t");
        dispatcher.getRoot().addChild(root);
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("tt").redirect(root).executes(root.getCommand()));
        player = server.addPlayer();
        player.addAttachment(plugin, "test.get", true);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private void run(final CommandSender sender, final String line) {
        try {
            dispatcher.execute(line, new SenderStack(sender));
        } catch (final CommandSyntaxException e) {
            throw new AssertionError(line + ": " + e.getMessage(), e);
        }
    }

    private String lastCall() {
        assertFalse(handler.calls.isEmpty(), "a command ran");
        return handler.calls.getLast();
    }

    private String reply() {
        final Component message = player.nextComponentMessage();
        assertNotNull(message, "the sender was told something");
        return PlainTextComponentSerializer.plainText().serialize(message);
    }

    private List<String> suggest(final CommandSender sender, final String line) {
        final List<String> texts = new ArrayList<>();
        for (final Suggestion suggestion : dispatcher.getCompletionSuggestions(
            dispatcher.parse(line, new SenderStack(sender))).join().getList()) {
            texts.add(suggestion.getRange().getStart() + ":" + suggestion.getText());
        }
        return texts;
    }

    @Test
    void theBareRootRuns() {
        run(player, "t");

        assertEquals("root", lastCall());
    }

    @Test
    void anAliasedLiteralRunsTheSameCommand() {
        run(player, "t g one");

        assertEquals("get one null null", lastCall());
    }

    @Test
    void anOptionalArgumentCanBeLeftOutOrGiven() {
        run(player, "t get one");
        assertEquals("get one null null", lastCall());

        run(player, "t get one two");
        assertEquals("get one two null", lastCall());
    }

    @Test
    void aFlagWhereAnOptionalArgumentCouldGoIsReadAsTheFlag() {
        run(player, "t get one -w arena");
        assertEquals("get one null arena", lastCall());

        run(player, "t get one two --world arena");
        assertEquals("get one two arena", lastCall());
    }

    @Test
    void numbersAndTruthValuesArriveTyped() {
        run(player, "t set one -12 true");

        assertEquals("set one -12 true", lastCall());
    }

    @Test
    void aFlagYieldingValueStopsAtTheCommandsOwnFlags() {
        run(player, "t say Keep out -5 -x -l -w arena");

        assertEquals("say [Keep out -5 -x] true arena", lastCall());
    }

    @Test
    void aFlagYieldingValueMayBeEmpty() {
        run(player, "t say -w arena");

        assertEquals("say [] false arena", lastCall());
    }

    @Test
    void aGreedyArgumentKeepsEverything() {
        run(player, "t raw a  b -w arena");

        assertEquals("raw [a  b -w arena]", lastCall());
    }

    @Test
    void anUnknownFlagIsRefusedAndNothingRuns() {
        run(player, "t get one two -q arena");

        assertTrue(handler.calls.isEmpty(), handler.calls.toString());
        assertTrue(reply().contains("Unknown flag -q"));
    }

    @Test
    void aFlagGivenTwiceIsRefused() {
        run(player, "t get one --world a -w b");

        assertTrue(handler.calls.isEmpty(), handler.calls.toString());
        assertTrue(reply().contains("Duplicate flag -w"));
    }

    @Test
    void aValueFlagWithoutItsValueIsRefused() {
        run(player, "t get one -w");

        assertTrue(handler.calls.isEmpty(), handler.calls.toString());
        assertTrue(reply().contains("after -w"));
    }

    @Test
    void aRootAliasThatRedirectsBindsTheSameWay() {
        run(player, "tt get one two -w arena");
        assertEquals("get one two arena", lastCall());

        run(player, "tt");
        assertEquals("root", lastCall());
    }

    /**
     * Paper registers its own copies of a plugin's nodes, so no node the tree built is ever the one
     * that runs. Every node here is a fresh copy, as there.
     */
    @Test
    void aTreeCopiedNodeByNodeBindsTheSameWay() {
        final CommandDispatcher<CommandSourceStack> copied = new CommandDispatcher<>();
        final CommandNode<CommandSourceStack> root = deepCopy(tree.node("t"));
        copied.getRoot().addChild(root);
        copied.register(LiteralArgumentBuilder.<CommandSourceStack>literal("tt").redirect(root));
        copied.register(LiteralArgumentBuilder.<CommandSourceStack>literal("run").redirect(copied.getRoot()));
        dispatcher = copied;

        run(player, "t say hi there -l");
        assertEquals("say [hi there] true null", lastCall());

        run(player, "tt get one -w arena");
        assertEquals("get one null arena", lastCall());

        run(player, "run tt set one 3 false");
        assertEquals("set one 3 false", lastCall());

        assertEquals(List.of("6:alpha", "6:Alpine"), suggest(player, "t get al"));
    }

    private static CommandNode<CommandSourceStack> deepCopy(final CommandNode<CommandSourceStack> node) {
        final ArgumentBuilder<CommandSourceStack, ?> copy = node.createBuilder();
        for (final CommandNode<CommandSourceStack> child : node.getChildren()) {
            copy.then(deepCopy(child));
        }
        return copy.build();
    }

    @Test
    void aCommandReachedThroughAnotherCommandsRedirectFindsItsArguments() {
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("run").redirect(dispatcher.getRoot()));

        run(player, "run tt get one -w arena");

        assertEquals("get one null arena", lastCall());
    }

    @Test
    void aSenderWithoutThePermissionNeitherSeesNorRunsTheCommand() {
        final PlayerMock stranger = server.addPlayer();
        final CommandNode<CommandSourceStack> get = dispatcher.getRoot().getChild("t").getChild("get");

        assertFalse(get.canUse(new SenderStack(stranger)));
        assertTrue(get.canUse(new SenderStack(player)));
        assertThrows(CommandSyntaxException.class,
            () -> dispatcher.execute("t get one", new SenderStack(stranger)));
        assertTrue(handler.calls.isEmpty(), handler.calls.toString());
    }

    @Test
    void suggestionsMatchWhatIsTypedIgnoringCase() {
        assertEquals(List.of("6:alpha", "6:Alpine"), suggest(player, "t get al"));
    }

    @Test
    void afterTheArgumentsTheFlagsAreSuggested() {
        final List<String> offered = suggest(player, "t get one two ");

        assertTrue(offered.containsAll(List.of("14:--world", "14:-w")), offered.toString());
    }

    @Test
    void afterAValueFlagItsValuesAreSuggested() {
        assertEquals(List.of("17:arena"), suggest(player, "t get one two -w ar"));
        assertEquals(List.of("13:arena", "13:world"), suggest(player, "t get one -w "));
    }

    @Test
    void aGreedyValueIsCompletedOneWordAtATime() {
        assertEquals(List.of("6:hello world", "6:help me"), suggest(player, "t say hel"));
        assertEquals(List.of("12:world"), suggest(player, "t say hello w"));
    }

    @Test
    void aFlagInsideAFlagYieldingValueGetsItsOwnSuggestions() {
        assertEquals(List.of("15:arena"), suggest(player, "t say hello -w a"));
        final List<String> flags = suggest(player, "t say hello -");
        assertTrue(flags.containsAll(List.of("12:--loud", "12:-l", "12:--world", "12:-w")), flags.toString());
    }

    /**
     * The vanilla client cancels all but its last request to the server, so two argument children
     * with suggestions of their own under one node would show the player nothing.
     */
    @Test
    void noNodeHasTwoArgumentChildrenThatAskTheServer() {
        final List<String> crowded = new ArrayList<>();
        walk(tree.node("t"), "t", crowded);

        assertEquals(List.of(), crowded);
    }

    private static void walk(final CommandNode<CommandSourceStack> node, final String path, final List<String> crowded) {
        int asking = 0;
        for (final CommandNode<CommandSourceStack> child : node.getChildren()) {
            if (child instanceof ArgumentCommandNode<CommandSourceStack, ?> argument && argument.getCustomSuggestions() != null) {
                asking++;
            }
            walk(child, path + " " + child.getName(), crowded);
        }
        if (asking > 1) crowded.add(path);
    }

    @Test
    void oneChildAnswersForItsSiblings() {
        final List<String> offered = suggest(player, "t get one ");

        assertTrue(offered.containsAll(List.of("10:alpha", "10:Alpine", "10:beta", "10:--world", "10:-w")),
            offered.toString());
    }

    @Test
    void aProviderThatThrowsLeavesTheOthersAnswering() {
        final List<String> offered = assertDoesNotThrow(() -> suggest(player, "t pick one "));

        assertTrue(offered.containsAll(List.of("11:--world", "11:-w")), offered.toString());
    }

    @Test
    void suggestionsSeeEarlierArgumentsThroughARedirect() {
        assertEquals(List.of("12:abc-note"), suggest(player, "tt note abc a"));
    }

    @Test
    void theCommandListDescribesEachRoute() {
        final List<CommandTree.Entry> entries = tree.commands();
        final CommandTree.Entry get = entries.stream().filter(e -> e.name().equals("get")).findFirst().orElseThrow();

        assertEquals("get <id> [extra] [--world [world]]", get.syntax());
        assertEquals("say <text> [--loud | --world [world]]",
            entries.stream().filter(e -> e.name().equals("say")).findFirst().orElseThrow().syntax());
        assertEquals("Get one", get.description());
        assertTrue(get.permitted(player));
        assertFalse(get.permitted(server.addPlayer()));
        assertTrue(entries.stream().anyMatch(e -> e.name().isEmpty() && e.syntax().isEmpty()));
    }

    public static final class TwoAtOnePlace {
        @Command("x a")
        public void one(final CommandSender sender) {}

        @Command("x a")
        public void two(final CommandSender sender) {}
    }

    public static final class UnboundArgument {
        @Command("x a <id>")
        public void one(final CommandSender sender) {}
    }

    public static final class MissingSuggestions {
        @Command("x a <id>")
        public void one(final CommandSender sender, @Argument(value = "id", suggestions = "nope") final String id) {}
    }

    public static final class OptionalPrimitive {
        @Command("x a [count]")
        public void one(final CommandSender sender, @Argument("count") final int count) {}
    }

    public static final class GreedyNotLast {
        @Command("x a <rest> <id>")
        public void one(
            final CommandSender sender, @Argument("rest") @Greedy final String rest, @Argument("id") final String id
        ) {}
    }

    public static final class AmbiguousArguments {
        @Command("x a <id>")
        public void one(final CommandSender sender, @Argument("id") final String id) {}

        @Command("x a <count>")
        public void two(final CommandSender sender, @Argument("count") final int count) {}
    }

    public static final class TwoRoots {
        @Command("x a")
        public void one(final CommandSender sender) {}

        @Command("y a")
        public void two(final CommandSender sender) {}
    }

    public static final class GreedyWithFlags {
        @Command("x a <rest>")
        public void one(
            final CommandSender sender, @Argument("rest") @Greedy final String rest,
            @CommandFlag(value = "world", aliases = "w") final @Nullable String world
        ) {}
    }

    public static final class FlagSpelledTwice {
        @Command("x a")
        public void one(
            final CommandSender sender,
            @CommandFlag(value = "world", aliases = "w") final @Nullable String world,
            @CommandFlag(value = "wide", aliases = "w") final boolean wide
        ) {}
    }

    @Test
    void annotationMistakesStopTheTreeFromBuilding() {
        for (final Object broken : List.of(new TwoAtOnePlace(), new UnboundArgument(), new MissingSuggestions(),
            new OptionalPrimitive(), new GreedyNotLast(), new AmbiguousArguments(), new TwoRoots(),
            new GreedyWithFlags(), new FlagSpelledTwice())) {
            assertThrows(IllegalStateException.class, () -> CommandTree.of(LOG, broken), broken.getClass().getSimpleName());
        }
    }
}

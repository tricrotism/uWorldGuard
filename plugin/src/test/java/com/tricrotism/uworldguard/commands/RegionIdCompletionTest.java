package com.tricrotism.uworldguard.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.Suggestion;
import com.tricrotism.uworldguard.commands.framework.Argument;
import com.tricrotism.uworldguard.commands.framework.Command;
import com.tricrotism.uworldguard.commands.framework.CommandFlag;
import com.tricrotism.uworldguard.commands.framework.CommandTree;
import com.tricrotism.uworldguard.commands.framework.FlagYielding;
import com.tricrotism.uworldguard.commands.framework.Greedy;
import com.tricrotism.uworldguard.commands.framework.Permission;
import com.tricrotism.uworldguard.commands.framework.SuggestionContext;
import com.tricrotism.uworldguard.commands.framework.Suggestions;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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

import java.io.IOException;
import java.util.*;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Region id completion and {@code /rg list} in a world with more regions than the server sends,
 * against the plain scan and sort they replaced.
 */
class RegionIdCompletionTest {

    /**
     * What the server keeps of a completion before sending it.
     */
    private static final int SENT = 1000;

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    private record SenderStack(CommandSender sender) implements CommandSourceStack {

        @Override
        public CommandSender getSender() {
            return sender;
        }

        @Override
        public Entity getExecutor() {
            return (Entity) sender;
        }

        @Override
        public Location getLocation() {
            return ((Entity) sender).getLocation();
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

    /**
     * Hands Brigadier every match, as completion did before it stopped at what the server sends.
     */
    public final class EveryMatch {

        @Command("rg info [id]")
        @Permission("uworldguard.region.info")
        public void info(
            final CommandSender sender,
            @Argument(value = "id", suggestions = "ids") @FlagYielding final @Nullable String id,
            @CommandFlag(value = "world", aliases = "w") final @Nullable String world
        ) {}

        @Command("rg priority <args>")
        @Permission("uworldguard.region.priority")
        public void priority(
            final CommandSender sender, @Argument(value = "args", suggestions = "args") @Greedy final String args
        ) {}

        @Suggestions("ids")
        public List<String> ids(final SuggestionContext context, final String input) {
            final String prefix = input.toLowerCase(Locale.ROOT);
            final List<String> ids = new ArrayList<>();
            for (final ProtectedRegion region : manager.getRegions()) {
                if (region.getId().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    ids.add(region.getId());
                }
            }
            return ids;
        }

        @Suggestions("args")
        public List<String> args(final SuggestionContext context, final String input) {
            if (input.indexOf(' ') >= 0) return List.of();
            final int split = input.lastIndexOf('>') + 1;
            return ids(context, input.substring(split)).stream().map(id -> input.substring(0, split) + id).toList();
        }
    }

    private RegionManager manager;
    private PlayerMock player;
    private CommandDispatcher<CommandSourceStack> now;
    private CommandDispatcher<CommandSourceStack> before;

    @BeforeEach
    void setUp() {
        final ServerMock server = MockBukkit.mock();
        final RegionContainerImpl container =
            new RegionContainerImpl(MockBukkit.createMockPlugin("uWorldGuard"), NO_STORE);
        server.addSimpleWorld("world");
        container.loadAll();
        player = server.addPlayer();
        player.setOp(true);
        manager = Objects.requireNonNull(container.get(player.getWorld()));
        now = dispatcher(new RegionCommands(null, container, null, null, null));
        before = dispatcher(new EveryMatch());
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private static CommandDispatcher<CommandSourceStack> dispatcher(final Object handler) {
        final CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(CommandTree.of(Logger.getLogger("RegionIdCompletionTest"), handler).node("rg"));
        return dispatcher;
    }

    private List<Suggestion> sent(final CommandDispatcher<CommandSourceStack> dispatcher, final String line) {
        final List<Suggestion> all = dispatcher.getCompletionSuggestions(
            dispatcher.parse(line, new SenderStack(player))).join().getList();
        return all.subList(0, Math.min(SENT, all.size()));
    }

    private void add(final String id) {
        manager.addRegion(new ProtectedCuboidRegion(id, BlockVector3.at(0, 0, 0), BlockVector3.at(5, 5, 5)));
    }

    private void assertSameAnswer(final String line) {
        assertEquals(sent(before, line), sent(now, line), line);
    }

    @Test
    void thePlayerGetsTheSameSuggestionsInTheSameOrder() {
        final String[] stems = {"claim-", "Claim-", "CLAIM_", "shop", "Shop_", "0", "-x", "_", "é", "É-", "ß", "ж", "Ж-", "Ü"};
        final Random random = new Random(7);
        for (int i = 0; i < 6_000; i++) {
            add(stems[random.nextInt(stems.length)] + random.nextInt(3_000));
        }
        final List<String> ids = manager.getRegions().stream().map(ProtectedRegion::getId).toList();
        for (int i = 0; i < 1_000; i++) {
            if (i % 5 == 0) {
                manager.removeRegion(ids.get(random.nextInt(ids.size())));
                add(stems[random.nextInt(stems.length)] + "n" + i);
            }
            final String id = ids.get(random.nextInt(ids.size()));
            final String typed = id.substring(0, random.nextInt(id.length() + 1));
            final String text = switch (random.nextInt(3)) {
                case 0 -> typed;
                case 1 -> typed.toUpperCase(Locale.ROOT);
                default -> typed.toLowerCase(Locale.ROOT);
            };
            assertSameAnswer("rg info " + text);
            assertSameAnswer("rg priority " + text);
            assertSameAnswer("rg priority shop1>" + text);
        }
        for (final String odd : List.of("zzz", "claim-1 ", "claim-1 -", "İ", "ı", "claim-99999", "-", "--", "~")) {
            assertSameAnswer("rg info " + odd);
        }
    }

    @Test
    void anIdTypedInFullStillLeavesAThousandOthers() {
        add("plot");
        for (int i = 0; i < 1_500; i++) {
            add("plot" + i);
        }

        assertEquals(SENT, sent(now, "rg info plot").size());
        assertSameAnswer("rg info plot");
        assertSameAnswer("rg priority plot>plot");
    }

    @Test
    void lettersThatFoldTogetherAreAllOffered() {
        add("ı1");
        add("i1");
        add("ſ1");
        add("s1");

        for (final String typed : List.of("", "i", "ı", "s", "ſ", "S", "I")) {
            assertEquals(new HashSet<>(sent(before, "rg info " + typed)), new HashSet<>(sent(now, "rg info " + typed)), typed);
        }
    }

    @Test
    void theListPagesThroughEveryRegionInOrder() {
        final Random random = new Random(3);
        for (int i = 0; i < 100; i++) {
            add((random.nextBoolean() ? "Town-" : "town_") + random.nextInt(1_000));
        }
        final List<String> expected = new ArrayList<>(manager.getRegions().stream().map(ProtectedRegion::getId).toList());
        expected.sort(String.CASE_INSENSITIVE_ORDER);
        final int pages = (expected.size() + 7) / 8;

        final List<String> shown = new ArrayList<>();
        for (int page = 1; page <= pages; page++) {
            assertDoesNotThrow(() -> now.execute("rg list " + (shown.size() / 8 + 1), new SenderStack(player)));
            final Component message = player.nextComponentMessage();
            assertNotNull(message);
            final String text = PlainTextComponentSerializer.plainText().serialize(message);
            assertTrue(text.contains(expected.size() + " regions in ") && text.contains("page " + page + "/" + pages), text);
            text.lines().filter(line -> line.startsWith("  • ")).forEach(line -> shown.add(line.substring(4).split(" ")[0]));
        }

        assertEquals(expected, shown);
    }

    @Test
    void theRegionsStandingInForALockedWorldAreNeverShown() {
        final RegionContainerImpl container = new RegionContainerImpl(MockBukkit.createMockPlugin("locked"), new RegionStore() {
            @Override
            public void load(final String worldName, final RegionManager manager) throws IOException {
                throw new IOException("damaged");
            }

            @Override
            public void save(final String worldName, final RegionManager manager) {}
        });
        container.loadAll();
        final RegionManager locked = Objects.requireNonNull(container.get(player.getWorld()));
        assertTrue(locked.isLocked());
        assertFalse(locked.uwgRegionsById().isEmpty());
        now = dispatcher(new RegionCommands(null, container, null, null, null));

        for (final String line : List.of("rg info ", "rg info _", "rg info __locked__", "rg priority ", "rg priority a>_")) {
            assertEquals(List.of(), sent(now, line), line);
        }
        for (final String line : List.of("rg list", "rg list 2", "rg menu", "rg menu __locked__", "rg info __locked__")) {
            assertDoesNotThrow(() -> now.execute(line, new SenderStack(player)), line);
            final Component message = player.nextComponentMessage();
            assertNotNull(message, line);
            final String text = PlainTextComponentSerializer.plainText().serialize(message);
            assertTrue(text.contains("is locked"), text);
            assertFalse(text.contains("__"), text);
        }
    }
}

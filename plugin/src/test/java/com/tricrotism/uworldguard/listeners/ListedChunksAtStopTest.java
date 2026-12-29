package com.tricrotism.uworldguard.listeners;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tricrotism.uworldguard.InlineAsync;
import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.storage.RegionStore;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What WorldEdit still finds on its list at the next start, for worlds that were locked, unloaded, loaded
 * again or listed by staff before the server stopped.
 */
class ListedChunksAtStopTest {

    private static final class Store implements RegionStore {
        private final Set<String> damaged = new HashSet<>();

        @Override
        public void load(final String worldName, final RegionManager manager) throws Exception {
            if (damaged.contains(worldName)) {
                throw new IOException("damaged");
            }
        }

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    }

    @TempDir
    private Path folder;
    private Path file;
    private final Store store = new Store();
    private ServerMock server;
    private RegionContainerImpl container;
    private ListedChunks chunks;
    private WorldMock lobby;
    private WorldMock arena;
    private PlayerMock player;
    private PlayerMock staff;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        InlineAsync.install(server);
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        file = folder.resolve("delete_chunks.json");
        lobby = server.addSimpleWorld("lobby");
        arena = server.addSimpleWorld("arena");
        container = new RegionContainerImpl(plugin, store);
        container.loadAll();
        chunks = new ListedChunks(plugin, container, _ -> {}, new ListedChunks.Deletions() {
            @Override
            public World editedBy(final Player who) {
                return who.getWorld();
            }

            @Override
            public String pathOf(final World world) {
                return "/srv/" + world.getName();
            }

            @Override
            public Path list() {
                return file;
            }
        });
        chunks.register();
        player = server.addPlayer("Ann");
        staff = server.addPlayer("Boss");
        staff.addAttachment(plugin, Bypass.NODE, true);
        assertTrue(Bypass.toggle(staff));
        player.teleport(arena.getSpawnLocation());
        staff.teleport(arena.getSpawnLocation());
    }

    @AfterEach
    void tearDown() {
        Bypass.clear(staff.getUniqueId());
        MockBukkit.unmock();
    }

    /**
     * Types the command. WorldEdit adds {@code chunk} to its list when nobody refuses it.
     */
    private void lists(final PlayerMock who, final int chunk) throws IOException {
        if (types(who)) {
            addToTheList(who.getWorld(), chunk);
        }
    }

    private boolean types(final PlayerMock who) {
        final PlayerCommandPreprocessEvent event = new PlayerCommandPreprocessEvent(who, "/delchunks");
        server.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    private void addToTheList(final World world, final int chunk) throws IOException {
        final JsonObject content = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject() : new JsonObject();
        final JsonArray batches = content.has("batches") ? content.getAsJsonArray("batches") : new JsonArray();
        batches.add(JsonParser.parseString("{\"worldPath\": \"/srv/" + world.getName() + "\", \"backup\": true, \"minChunk\": ["
            + chunk + ", 0], \"maxChunk\": [" + chunk + ", 0]}"));
        content.add("batches", batches);
        Files.writeString(file, content.toString());
    }

    private void loadAgain(final World world, final boolean damaged) {
        container.unload(world);
        if (damaged) {
            store.damaged.add(world.getName());
        } else {
            store.damaged.remove(world.getName());
        }
        container.load(world);
        server.getScheduler().performTicks(2);
        assertEquals(damaged, container.get(world).isLocked());
    }

    /**
     * Stops the server and answers what WorldEdit will delete at the next start.
     */
    private Set<String> left() throws IOException {
        chunks.stop();
        final Set<String> left = new TreeSet<>();
        if (Files.exists(file)) {
            for (final JsonElement batch : JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonArray("batches")) {
                left.add(batch.getAsJsonObject().get("worldPath").getAsString().substring("/srv/".length()) + " "
                    + batch.getAsJsonObject().getAsJsonArray("minChunk").get(0).getAsInt());
            }
        }
        return left;
    }

    @Test
    void aLockedWorldThatIsUnloadedBeforeTheStopKeepsItsChunks() throws Exception {
        lists(player, 1);
        addToTheList(lobby, 7);
        loadAgain(arena, true);
        container.unload(arena);
        server.removeWorld(arena);

        assertEquals(Set.of("lobby 7"), left());
    }

    @Test
    void anOpenWorldThatIsUnloadedKeepsItsList() throws Exception {
        lists(player, 1);
        container.unload(arena);
        server.removeWorld(arena);

        assertEquals(Set.of("arena 1"), left());
    }

    @Test
    void aWorldThatIsBackAndOpenKeepsItsList() throws Exception {
        lists(player, 1);
        loadAgain(arena, true);
        loadAgain(arena, false);

        assertEquals(Set.of("arena 1"), left());
    }

    @Test
    void aWorldThatWasOpenWhenItWasLastUnloadedKeepsItsList() throws Exception {
        lists(player, 1);
        loadAgain(arena, true);
        loadAgain(arena, false);
        container.unload(arena);
        server.removeWorld(arena);

        assertEquals(Set.of("arena 1"), left());
    }

    @Test
    void whatStaffListedInALockedWorldStaysAlsoWhenItIsUnloaded() throws Exception {
        loadAgain(arena, true);
        lists(staff, 3);
        container.unload(arena);
        server.removeWorld(arena);

        assertEquals(Set.of("arena 3"), left());
    }

    @Test
    void aStaffCommandThatListsNothingDoesNotKeepWhatAPlayerListed() throws Exception {
        lists(player, 1);
        loadAgain(arena, true);
        assertTrue(types(staff), "WorldEdit answers that nothing is selected");

        assertEquals(Set.of(), left());
    }

    @Test
    void onlyWhatStaffListedInALockedWorldStays() throws Exception {
        lists(player, 1);
        addToTheList(lobby, 7);
        loadAgain(arena, true);
        lists(player, 2);
        lists(staff, 3);
        lists(staff, 4);

        assertEquals(Set.of("arena 3", "arena 4", "lobby 7"), left());
    }

    @Test
    void whatAPlayerListsWhileTheWorldIsOpenAgainDoesNotCountAsStaff() throws Exception {
        loadAgain(arena, true);
        lists(staff, 3);
        loadAgain(arena, false);
        lists(player, 1);
        loadAgain(arena, true);

        assertEquals(Set.of(), left());
    }

    /**
     * Then every world is locked, those included that are not loaded or were never known.
     */
    @Test
    void afterAFailedStartOnlyWhatStaffListedStays() throws Exception {
        final WorldMock elsewhere = server.addSimpleWorld("elsewhere");
        addToTheList(elsewhere, 5);
        server.removeWorld(elsewhere);
        lists(player, 1);
        container.lockUntilRestart();
        lists(staff, 3);

        assertEquals(Set.of("arena 3"), left());
    }

    @Test
    void aListNobodyCanReadIsLeftForTheAdmin() throws Exception {
        loadAgain(arena, true);
        Files.writeString(file, "{\"batches\": [");
        assertTrue(types(staff));
        chunks.stop();

        assertEquals("{\"batches\": [", Files.readString(file));
        assertEquals(List.of(file), List.of(folder.toFile().listFiles()).stream().map(java.io.File::toPath).toList());
    }
}

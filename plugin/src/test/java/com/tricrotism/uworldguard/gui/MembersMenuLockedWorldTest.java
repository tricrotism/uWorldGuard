package com.tricrotism.uworldguard.gui;

import com.tricrotism.uworldguard.UWorldGuardApi;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The members menu asks for a name in chat and waits two minutes for it. The world can be unloaded and
 * loaded again in that time, and the answer must not go into regions that nobody saves any more.
 */
class MembersMenuLockedWorldTest {

    private static final class Store implements RegionStore {
        private volatile boolean broken;

        @Override
        public void load(final String worldName, final RegionManager manager) throws IOException {
            if (broken) {
                throw new IOException("the file is damaged");
            }
        }

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    }

    private final Store store = new Store();
    private final ChatInputService chat = new ChatInputService();
    private ServerMock server;
    private RegionContainerImpl container;
    private WorldMock arena;
    private ProtectedCuboidRegion spawn;
    private MembersMenu menu;
    private PlayerMock player;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        arena = server.addSimpleWorld("arena");
        final PluginMock plugin = MockBukkit.createMockPlugin("uWorldGuard");
        container = new RegionContainerImpl(plugin, store);
        container.loadAll();
        UWorldGuardApi.bind(container);
        spawn = new ProtectedCuboidRegion("spawn", BlockVector3.at(0, 0, 0), BlockVector3.at(9, 9, 9));
        final RegionManager manager = container.get(arena);
        manager.addRegion(spawn);
        menu = new MembersMenu(plugin, arena, manager, spawn, chat, _ -> {});
        player = server.addPlayer();
        player.addAttachment(plugin, MenuItems.MEMBERS, true);
    }

    @AfterEach
    void tearDown() {
        UWorldGuardApi.bind(null);
        MockBukkit.unmock();
    }

    private void loadAgain() throws Exception {
        final RegionManager before = container.get(arena);
        container.unload(arena);
        container.load(arena);
        final long deadline = System.nanoTime() + 20_000_000_000L;
        while (!store.broken && (container.get(arena).isLocked() || container.get(arena) == before)) {
            assertTrue(System.nanoTime() < deadline, "the world did not load again");
            server.getScheduler().performTicks(1);
            Thread.sleep(1);
        }
    }

    private String lastMessage() {
        String last = "";
        for (Component next = player.nextComponentMessage(); next != null; next = player.nextComponentMessage()) {
            last = PlainTextComponentSerializer.plainText().serialize(next);
        }
        return last;
    }

    @ParameterizedTest
    @ValueSource(strings = {"g:staff", "Notch"})
    void anAnswerForAWorldThatIsLockedNowIsRefusedWithTheUsualMessage(final String answer) throws Exception {
        menu.promptAdd(player, false);
        store.broken = true;
        loadAgain();
        assertTrue(container.get(arena).isLocked());

        Objects.requireNonNull(chat.take(player.getUniqueId())).onValue().accept(answer);

        final String message = lastMessage();
        assertTrue(message.startsWith("arena is locked, because its regions are not loaded."), message);
        assertEquals(0, spawn.getMembers().size());
    }

    @Test
    void anAnswerForAWorldThatWasLoadedAgainIsNotLostWithoutAWord() throws Exception {
        menu.promptAdd(player, true);
        loadAgain();

        Objects.requireNonNull(chat.take(player.getUniqueId())).onValue().accept("g:staff");

        final String message = lastMessage();
        assertTrue(message.startsWith("The regions of arena have been loaded again since this menu was opened"), message);
        assertEquals(0, spawn.getOwners().size());
    }

    @Test
    void theMenuAsksNothingWhileItsWorldIsLocked() throws Exception {
        store.broken = true;
        loadAgain();

        menu.promptAdd(player, false);

        assertTrue(lastMessage().startsWith("arena is locked"));
        assertNull(chat.take(player.getUniqueId()));
    }
}

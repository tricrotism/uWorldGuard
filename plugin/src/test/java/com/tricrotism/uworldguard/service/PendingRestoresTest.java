package com.tricrotism.uworldguard.service;

import com.tricrotism.uworldguard.InlineAsync;
import org.bukkit.GameMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The owed-state file is written by hand and read back as YAML, so a write must load as the same states.
 */
class PendingRestoresTest {

    private ServerMock server;
    private PluginMock plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        assertTrue(plugin.getDataFolder().exists() || plugin.getDataFolder().mkdirs());
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void writtenStatesLoadBackUnchanged() {
        final UUID full = UUID.fromString("081e0aef-1d8b-3f1c-ba14-893c5ec534a3");
        final UUID partial = UUID.fromString("12345678-0000-4000-8000-000000000001");
        final PendingRestores written = new PendingRestores(plugin);
        written.record(full, GameMode.CREATIVE, 0.25F, 0.1F, Boolean.TRUE);
        written.record(partial, null, null, null, Boolean.FALSE);
        written.flushNow();

        final Map<UUID, PendingRestores.State> loaded = new PendingRestores(plugin).outstanding();

        assertEquals(2, loaded.size());
        assertEquals(new PendingRestores.State(GameMode.CREATIVE, 0.25F, 0.1F, Boolean.TRUE), loaded.get(full));
        assertEquals(new PendingRestores.State(null, null, null, Boolean.FALSE), loaded.get(partial));
    }

    /**
     * A folder in the place of the temporary file fails every write, as a full or read-only disk does.
     */
    @Test
    void aDiskThatTakesNothingIsNamedRarelyAndUsedAgainOnceItWorks() throws Exception {
        InlineAsync.install(server);
        final List<LogRecord> log = new ArrayList<>();
        plugin.getLogger().addHandler(new Handler() {
            @Override
            public void publish(final LogRecord entry) {
                log.add(entry);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        final Path folder = plugin.getDataFolder().toPath();
        final Path blocked = Files.createDirectory(folder.resolve("pending-restores.yml.tmp"));
        final UUID player = UUID.fromString("081e0aef-1d8b-3f1c-ba14-893c5ec534a3");
        final PendingRestores restores = new PendingRestores(plugin);
        restores.record(player, GameMode.CREATIVE, null, null, null);
        minutes(1);
        assertEquals(1, log.size());
        assertNotNull(log.getFirst().getThrown());
        minutes(29);
        assertTrue(log.size() >= 2 && log.size() <= 4, log.size() + " lines in half an hour");
        assertTrue(log.stream().skip(1).allMatch(entry -> entry.getThrown() == null), "one stack trace is enough");

        Files.delete(blocked);
        minutes(1);
        assertEquals(GameMode.CREATIVE, Objects.requireNonNull(new PendingRestores(plugin).outstanding().get(player)).gameMode());
        final int said = log.size();
        Files.createDirectory(blocked);
        restores.record(player, GameMode.ADVENTURE, null, null, null);
        server.getScheduler().performTicks(40);
        assertEquals(said + 1, log.size(), "a new fault is named at once");
        restores.flushNow();
        assertEquals(said + 2, log.size(), "and so is a last write that fails");
    }

    private void minutes(final int count) {
        server.getScheduler().performTicks(20L * 60 * count);
    }
}

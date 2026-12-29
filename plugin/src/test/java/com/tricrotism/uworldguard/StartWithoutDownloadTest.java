package com.tricrotism.uworldguard;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Paper runs a plugin's loader before the plugin itself. When a library it asks for cannot be downloaded,
 * Paper skips the plugin and opens the server without any protection, and no code of ours gets to lock it.
 */
class StartWithoutDownloadTest {

    @Test
    void theServerIsNotAskedToDownloadAnything() throws Exception {
        try (Reader file = new InputStreamReader(Objects.requireNonNull(
            UWorldGuard.class.getResourceAsStream("/paper-plugin.yml")), StandardCharsets.UTF_8)) {
            final YamlConfiguration plugin = YamlConfiguration.loadConfiguration(file);
            assertEquals(UWorldGuard.class.getName(), plugin.getString("main"));
            assertNull(plugin.getString("loader"));
        }
    }
}

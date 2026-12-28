package com.tricrotism.uworldguard.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A config.yml with a typo: what is wrong with it, and whether its regions are certainly in YAML files.
 */
class ConfigFileTest {

    private static final String SQL = "storage:\n  type: sql\n  sql:\n    enabled: true\n    password: hunter2\n";

    private static String packaged() throws Exception {
        try (InputStream in = ConfigFileTest.class.getResourceAsStream("/config.yml")) {
            return new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String problem(final Path folder, final String text) throws Exception {
        final Path file = folder.resolve("config.yml");
        Files.writeString(file, text);
        return ConfigFile.problem(file);
    }

    @Test
    void aFileThatCanBeReadOrIsNotThereHasNoProblem(@TempDir final Path folder) throws Exception {
        assertNull(ConfigFile.problem(folder.resolve("config.yml")));
        assertNull(problem(folder, packaged()));
        assertNull(problem(folder, ""));
        assertNull(problem(folder, SQL));
    }

    @Test
    void theProblemNamesTheLineAndNeverTheContent(@TempDir final Path folder) throws Exception {
        final String bracket = problem(folder, SQL + "regions: [\n");
        assertNotNull(bracket);
        assertTrue(bracket.startsWith("near line 7, column 1: "), bracket);
        for (final String broken : new String[]{"password: *hunter2\n", "password: !hunter2 a\n", "password: \"hunter2\n",
            "password: hunter2: x\n", "\tpassword: hunter2\n", "password: @hunter2\n", "hunter2\n"}) {
            final String told = problem(folder, broken);
            assertNotNull(told, broken);
            assertFalse(told.contains("hunter2"), told);
        }
    }

    @Test
    void theDefaultFileIsClearlyYamlWhateverIsBrokenElsewhere() throws Exception {
        assertTrue(ConfigFile.selectsYaml(packaged() + "\nregions: [\n"));
        assertTrue(ConfigFile.selectsYaml(packaged().replace("type: yaml", "type yaml")), "sql.enabled is still false");
        assertTrue(ConfigFile.selectsYaml(packaged().replace("enabled: false", "enabled false")));
        assertTrue(ConfigFile.selectsYaml(packaged().replace("\n", "\r\n")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "# storage:\n#   type: sql\n", "movement: [\n", "storage:\n  type: yaml # not sql\n  sql: [\n",
        "storage:\n  type: \"YAML\"\n  sql:\n    enabled: true\n", "storage:\n\ttype: yaml\n",
        "storage:\n  type: sql\n  sql:\n    enabled: false\n", "'storage' :\n  'type' : 'yaml'\n"})
    void aFileThatCannotMeanADatabaseIsYaml(final String text) {
        assertTrue(ConfigFile.selectsYaml(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {SQL, "storage:\n  type sql\n  sql:\n    enabled: true\n", "storage:\n  type: sql\n  sql:\n    enabled true\n",
        "storage:\n  #type: yaml\n  type: sql\n", "storage: {type: yaml, sql: {enabled: true}}\n", "storage:\n",
        "storage\n  type: yaml\n", "storage:\n  type: yaml\n  type: sql\n", "storage:\n  type: yaml\nstorage:\n  type: sql\n",
        "storage:\n  sql:\n    enabled: true\n", "storage:\ntype: yaml\n", "other:\n  type: yaml\n  enabled: false\nstorage:\n",
        "strage:\n  url: jdbc:mysql://db/regions\n", "storage:\n  type:\n", "\ufeffstorage:\n  type: yaml\n"})
    void aFileThatMayMeanADatabaseIsNotClear(final String text) {
        assertFalse(ConfigFile.selectsYaml(text));
    }
}

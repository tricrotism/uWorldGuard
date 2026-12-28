package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.config.ConfigFile;
import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.GlobalProtectedRegion;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Which storage a config selects when it has a typo, and the warning about regions that were left in the
 * storage that is not in use.
 */
class ConfiguredStorageTest {

    @TempDir
    private Path data;
    private FakeDatabase db;
    private ConfiguredStorage storage;
    private final List<String> logged = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        MockBukkit.mock();
        db = new FakeDatabase();
        final Logger log = Logger.getAnonymousLogger();
        log.setUseParentHandlers(false);
        log.addHandler(new Handler() {
            @Override
            public void publish(final LogRecord entry) {
                logged.add(entry.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
        storage = new ConfiguredStorage(data.toFile(), log);
    }

    @AfterEach
    void tearDown() throws Exception {
        db.close();
        MockBukkit.unmock();
    }

    private String sqlConfig() {
        return "storage:\n  type: sql\n  sql:\n    enabled: true\n    url: \"" + db.url + "\"\n    password: hunter2\n";
    }

    private Settings write(final String config) throws IOException {
        final Path file = data.resolve("config.yml");
        Files.writeString(file, config);
        final Settings settings = new Settings();
        if (ConfigFile.problem(file) == null) {
            settings.load(YamlConfiguration.loadConfiguration(file.toFile()));
        }
        return settings;
    }

    private RegionStore open(final String config) throws IOException {
        final Settings settings = write(config);
        final String problem = ConfigFile.problem(data.resolve("config.yml"));
        final RegionStore opened = storage.open(settings, problem);
        return problem == null ? storage.watchingTheOther(opened, settings) : opened;
    }

    private static RegionManager claims(final int count) {
        final RegionManager manager = new RegionManager();
        manager.addRegion(new GlobalProtectedRegion());
        for (int i = 0; i < count; i++) {
            manager.addRegion(new ProtectedCuboidRegion("claim-" + i, BlockVector3.at(i, 0, 0), BlockVector3.at(i + 9, 9, 9)));
        }
        return manager;
    }

    private static int loaded(final RegionStore store, final String world) throws Exception {
        final RegionManager manager = new RegionManager();
        store.load(world, manager);
        return manager.size();
    }

    private List<String> warnings() {
        return logged.stream().filter(line -> line.contains("NOT in force")).toList();
    }

    @Test
    void aTypoWithTheRegionsInADatabaseLocksUntilItIsRepaired() throws Exception {
        db.rows.put("world", new RegionSerializer().toYaml(claims(3)));
        final RegionStore store = open(sqlConfig() + "regions: [\n");

        final IOException refused = assertThrows(IOException.class, () -> loaded(store, "world"));
        assertTrue(refused.getMessage().startsWith("config.yml cannot be read: near line 8"), refused.getMessage());
        assertTrue(store.isDown());
        assertEquals(1, logged.size(), logged.toString());
        assertTrue(logged.getFirst().contains("Every world is LOCKED") && logged.getFirst().contains("/uwg reload"), logged.getFirst());
        assertFalse(logged.toString().contains("hunter2") || logged.toString().contains(db.url), logged.toString());

        write(sqlConfig());
        store.retryNow();
        assertEquals(4, loaded(store, "world"));
    }

    @Test
    void aTypoInADatabaseConfigThatMeantFilesAllAlongOpensThem() throws Exception {
        new YamlRegionStore(data.toFile()).save("world", claims(2));
        final RegionStore store = open("storage: [\n");
        assertThrows(IOException.class, () -> loaded(store, "world"));

        write("storage:\n  type: yaml\n");
        store.retryNow();
        assertEquals(3, loaded(store, "world"));
    }

    @Test
    void aTypoWithTheRegionsInFilesDoesNotLock() throws Exception {
        new YamlRegionStore(data.toFile()).save("world", claims(2));
        final RegionStore store = open("storage:\n  type: yaml\nregions: [\n");

        assertEquals(3, loaded(store, "world"));
        assertFalse(store.isDown());
        assertEquals(1, logged.size(), logged.toString());
        assertTrue(logged.getFirst().contains("near line 4") && logged.getFirst().contains("default"), logged.getFirst());
    }

    @Test
    void aSwitchToADatabaseNamesTheRegionsLeftInFiles() throws Exception {
        final YamlRegionStore files = new YamlRegionStore(data.toFile());
        files.save("world", claims(2));
        files.save("untouched", claims(0));
        final RegionManager quiet = claims(0);
        quiet.getRegion(GlobalProtectedRegion.ID).setFlag(Flags.PVP, State.DENY);
        files.save("quiet", quiet);
        final RegionStore store = open(sqlConfig());

        for (int i = 0; i < 2; i++) {
            assertEquals(0, loaded(store, "world"));
            loaded(store, "untouched");
            loaded(store, "quiet");
            loaded(store, "new");
        }
        assertEquals(2, warnings().size(), logged.toString());
        assertTrue(warnings().getFirst().contains("World 'world' has no regions, but 2 regions"), warnings().getFirst());
        assertTrue(warnings().getFirst().contains("world.yml"), warnings().getFirst());
        assertTrue(warnings().getLast().contains("'quiet'") && warnings().getLast().contains("settings for the whole world"));
    }

    /**
     * The first stop writes a row with nothing in it, which must not end the warning.
     */
    @Test
    void theWarningComesBackAtTheNextStartUntilTheWorldHasRegions() throws Exception {
        new YamlRegionStore(data.toFile()).save("world", claims(2));
        open(sqlConfig()).save("world", claims(0));
        loaded(open(sqlConfig()), "world");
        assertEquals(1, warnings().size());

        open(sqlConfig()).save("world", claims(1));
        assertEquals(2, loaded(open(sqlConfig()), "world"));
        assertEquals(1, warnings().size());
    }

    @Test
    void aDamagedFileInTheUnusedStorageChangesNothing() throws Exception {
        Files.writeString(Files.createDirectories(data.resolve("regions")).resolve("world.yml"), "regions:\n  a: [\n");

        assertEquals(0, loaded(open(sqlConfig()), "world"));
        assertEquals(List.of(), warnings());
    }

    @Test
    void filesInUseAskNoDatabaseThatIsNotThere() throws Exception {
        final RegionStore store = open("storage:\n  type: yaml\n  sql:\n    url: \"" + db.url + "\"\n");
        db.rows.put("world", new RegionSerializer().toYaml(claims(3)));

        assertEquals(0, loaded(store, "world"));
        assertEquals(0, db.connects.size());
        assertEquals(List.of(), warnings());
    }

    @Test
    void everyCallReachesTheStorageInUse() throws Exception {
        final List<String> calls = new ArrayList<>();
        final RegionStore inner = (RegionStore) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{RegionStore.class},
            (_, method, _) -> {
                calls.add(method.getName());
                return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
            });
        final OtherStorageNotice notice = new OtherStorageNotice(inner, Logger.getAnonymousLogger(), () -> null);
        final List<String> expected = new ArrayList<>();
        for (final Method method : RegionStore.class.getMethods()) {
            final Object[] arguments = new Object[method.getParameterCount()];
            for (int i = 0; i < arguments.length; i++) {
                arguments[i] = method.getParameterTypes()[i] == String.class ? "world" : new RegionManager();
            }
            expected.add(method.getName());
            try {
                method.invoke(notice, arguments);
            } catch (final InvocationTargetException e) {
                fail(method + " failed", e.getCause());
            }
        }
        assertEquals(expected, calls);
    }
}

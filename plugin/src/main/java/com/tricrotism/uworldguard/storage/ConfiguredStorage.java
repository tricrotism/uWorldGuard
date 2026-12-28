package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.config.ConfigFile;
import com.tricrotism.uworldguard.config.Settings;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.logging.Logger;

/**
 * The storage {@code config.yml} selects.
 */
@NullMarked
public final class ConfiguredStorage {

    private static final String SQLITE = "jdbc:sqlite:";

    private final File dataFolder;
    private final Path config;
    private final Logger log;

    public ConfiguredStorage(final File dataFolder, final Logger log) {
        this.dataFolder = dataFolder;
        this.config = dataFolder.toPath().resolve("config.yml");
        this.log = log;
    }

    /**
     * An SQL database is opened when the first world loads, and while it cannot be opened every world
     * stays locked. Falling back to YAML there would enforce an empty or stale copy of the regions and
     * split every later edit between two stores, and disabling the plugin would leave every world open.
     *
     * <p>The same goes for a config that cannot be read, unless it says clearly that the regions are in
     * YAML files. It is read again at every try, so repairing it is enough to unlock the worlds.
     *
     * @param problem why {@code config.yml} cannot be read, or {@code null} when {@code settings} hold it
     */
    public RegionStore open(final Settings settings, final @Nullable String problem) {
        if (problem == null) {
            return open(settings);
        }
        if (saysYaml()) {
            log.severe("config.yml cannot be read: " + problem + ". Every setting is at its default until the file is"
                + " repaired. The regions are loaded from their files as usual. What to do: repair that line, then run"
                + " /uwg reload.");
            return new YamlRegionStore(dataFolder);
        }
        return new ReopeningRegionStore(() -> {
            final String still = ConfigFile.problem(config);
            if (still != null) {
                throw new UnreadableConfigException(still);
            }
            final Settings repaired = new Settings();
            repaired.load(YamlConfiguration.loadConfiguration(config.toFile()));
            return repaired.isSqlEnabled() ? sql(repaired) : new YamlRegionStore(dataFolder);
        }, log);
    }

    private boolean saysYaml() {
        try {
            return ConfigFile.selectsYaml(Files.readString(config));
        } catch (final IOException _) {
            return false;
        }
    }

    private RegionStore open(final Settings settings) {
        if (settings.storageSettingsDisagree()) {
            log.warning("storage.type is '" + settings.storageType() + "' but storage.sql.enabled"
                + " does not match it. SQL storage is only used when both select it, so regions are"
                + " stored in YAML.");
        }
        if (settings.isSqlEnabled()) {
            log.info("Using SQL storage backend.");
            return new ReopeningRegionStore(() -> sql(settings), log);
        }
        return new YamlRegionStore(dataFolder);
    }

    private static RegionStore sql(final Settings settings) throws SQLException {
        return new SqlRegionStore(settings.sqlUrl(), settings.sqlUser(), settings.sqlPassword(),
            settings.sqlConnectTimeoutSeconds(), settings.sqlReadTimeoutSeconds());
    }

    /**
     * {@code store} with a warning for each world that has no regions in it but has some in the storage
     * that is not in use. While files are in use that is only an SQLite file, as nothing says whether
     * another database is there at all. Not for UniverseSpigot, which reads the configured storage only
     * to move its regions once.
     */
    public RegionStore watchingTheOther(final RegionStore store, final Settings settings) {
        if (settings.isSqlEnabled()) {
            return new OtherStorageNotice(store, log, () -> new YamlRegionStore(dataFolder));
        }
        final String url = settings.sqlUrl();
        final File database = new File(url.startsWith(SQLITE) ? url.substring(SQLITE.length()).replaceFirst("\\?.*", "") : "");
        return new OtherStorageNotice(store, log, () -> database.isFile() ? sql(settings) : null);
    }
}

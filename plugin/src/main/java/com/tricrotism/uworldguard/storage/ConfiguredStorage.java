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
    /**
     * The settings that selected the storage, or {@code null} as long as nothing clear has.
     */
    private volatile @Nullable Settings selected;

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
     * YAML files, and for one with a {@link Settings#storageProblem}. It is read again at every try, so
     * repairing it is enough to unlock the worlds.
     *
     * @param problem why {@code config.yml} cannot be read, or {@code null} when {@code settings} hold it
     */
    public RegionStore open(final Settings settings, final @Nullable String problem) {
        if (problem == null && settings.storageProblem() == null) {
            return open(settings);
        }
        if (problem != null && saysYaml()) {
            log.severe("config.yml cannot be read: " + problem + ". Every setting is at its default until the file is"
                + " repaired. The regions are loaded from their files as usual. What to do: repair that line, then run"
                + " /uwg reload.");
            return new YamlRegionStore(dataFolder);
        }
        return new ReopeningRegionStore(() -> {
            final String still = ConfigFile.problem(config);
            if (still != null) {
                throw UnclearStorageException.unreadable(still);
            }
            final Settings repaired = new Settings();
            repaired.load(YamlConfiguration.loadConfiguration(config.toFile()));
            final String wrongWord = repaired.storageProblem();
            if (wrongWord != null) {
                throw UnclearStorageException.wrongWord(wrongWord);
            }
            final RegionStore store = repaired.isSqlEnabled() ? sql(repaired) : new YamlRegionStore(dataFolder);
            selected = repaired;
            return store;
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
        selected = settings;
        final String unknownType = settings.unknownStorageType();
        if (unknownType != null) {
            log.warning("storage.type is " + unknownType + ", but has to be yaml or sql. Regions are stored in YAML"
                + " until it is sql and storage.sql.enabled is true.");
        } else if (settings.storageSettingsDisagree()) {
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
     *
     * @param store what {@link #open} returned
     */
    public RegionStore watchingTheOther(final RegionStore store) {
        return new OtherStorageNotice(store, log, this::other);
    }

    private @Nullable RegionStore other() throws SQLException {
        final Settings settings = selected;
        if (settings == null) {
            return null;
        }
        if (settings.isSqlEnabled()) {
            return new YamlRegionStore(dataFolder);
        }
        final String url = settings.sqlUrl();
        return url.startsWith(SQLITE) && new File(url.substring(SQLITE.length()).replaceFirst("\\?.*", "")).isFile()
            ? sql(settings) : null;
    }
}

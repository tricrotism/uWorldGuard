package com.tricrotism.uworldguard.config;

import com.tricrotism.uworldguard.region.Membership;
import com.tricrotism.uworldguard.util.VerboseLogging;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Plugin configuration, loaded from {@code config.yml}.
 */
@NullMarked
public final class Settings {

    /**
     * How region entry/exit is detected for players.
     */
    public enum MovementMode {
        /**
         * Per-{@code PlayerMoveEvent}. Exact, and a denied crossing is cancelled before it happens.
         */
        EVENT,
        /**
         * Polled on a fixed interval. Cheaper at high player counts; a denied crossing is undone
         * after the fact by teleporting the player back, and can lag by up to one interval.
         */
        TASK
    }

    /**
     * What may be repeated to an admin. A misplaced line can put the address or password of the database here.
     */
    private static final Pattern HARMLESS = Pattern.compile("[^:/=@]{1,20}");
    private static final Pattern YES = Pattern.compile("true|True|TRUE|yes|Yes|YES|on|On|ON");

    private String storageType = "yaml";
    private @Nullable String storageProblem;
    private Material wandItem = Material.WOODEN_AXE;
    private int autoSaveMinutes = 5;
    private int unloadSaveWaitSeconds = 10;
    private int shutdownSaveLimitSeconds = 180;

    private MovementMode movementMode = MovementMode.EVENT;
    private int movementTaskTicks = 4;

    private boolean updateCheck = true;
    private boolean verboseLogging = false;
    private boolean membershipGrantsTrust = true;
    private boolean safezoneIsolation = true;
    private boolean stopGhostClimb = true;
    private boolean infiniteEffects = false;
    private boolean bypassJoinLocation = false;

    private boolean sqlEnabled = false;
    private String sqlUrl = "jdbc:sqlite:plugins/uWorldGuard/regions.db";
    private String sqlUser = "";
    private String sqlPassword = "";
    private int sqlConnectTimeoutSeconds = 10;
    private int sqlReadTimeoutSeconds = 120;

    private static final Pattern SHARED_GROUP = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private boolean sharedEnabled = false;
    private String sharedGroup = "";
    private String sharedUrl = "";
    private String sharedUser = "";
    private String sharedPassword = "";

    public void load(final FileConfiguration config) {
        storageType = config.getString("storage.type", storageType);
        storageProblem = storageProblem(config.get("storage.type", null), config.get("storage.sql.enabled", null));
        final SettingReader read = new SettingReader("config.yml", config);
        read.expectSections("storage", "storage.sql", "selection", "interaction", "blacklist", "blacklist.logging", "movement",
            "updates", "logging", "regions", "shared-regions", "compatibility", "worlds");
        autoSaveMinutes = read.number("storage.auto-save-minutes", autoSaveMinutes);
        unloadSaveWaitSeconds = Math.max(0, read.number("storage.unload-save-wait-seconds", unloadSaveWaitSeconds));
        shutdownSaveLimitSeconds = Math.max(0,
            read.number("storage.shutdown-save-limit-seconds", shutdownSaveLimitSeconds));

        final String mode = config.getString("movement.mode", movementMode.name());
        try {
            movementMode = MovementMode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
        } catch (final IllegalArgumentException e) {
            movementMode = MovementMode.EVENT;
            read.unclear("movement.mode", "EVENT is used");
        }
        movementTaskTicks = Math.max(1, read.number("movement.task-interval-ticks", movementTaskTicks));

        final String wand = config.getString("selection.wand-item", wandItem.name());
        final Material parsed = Material.matchMaterial(wand);
        if (parsed != null) {
            wandItem = parsed;
        } else {
            read.unclear("selection.wand-item", wandItem.name() + " is used");
        }

        updateCheck = read.yes("updates.check", updateCheck, updateCheck);

        verboseLogging = read.yes("logging.verbose", verboseLogging, verboseLogging);
        VerboseLogging.set(verboseLogging);

        membershipGrantsTrust = read.yes("regions.membership-grants-trust", membershipGrantsTrust, false);
        Membership.set(membershipGrantsTrust);
        safezoneIsolation = read.yes("regions.safezone-isolation", safezoneIsolation, true);
        stopGhostClimb = read.yes("regions.stop-ghost-climb", stopGhostClimb, true);
        infiniteEffects = read.yes("regions.infinite-effects", infiniteEffects, false);
        bypassJoinLocation = read.yes("regions.bypass-join-location", bypassJoinLocation, false);

        sqlEnabled = config.getBoolean("storage.sql.enabled", sqlEnabled);
        sqlUrl = config.getString("storage.sql.url", sqlUrl);
        sqlUser = config.getString("storage.sql.user", sqlUser);
        sqlPassword = config.getString("storage.sql.password", sqlPassword);
        sqlConnectTimeoutSeconds = Math.max(0,
            read.number("storage.sql.connect-timeout-seconds", sqlConnectTimeoutSeconds));
        sqlReadTimeoutSeconds = Math.max(0,
            read.number("storage.sql.read-timeout-seconds", sqlReadTimeoutSeconds));

        sharedEnabled = read.yes("shared-regions.enabled", sharedEnabled, false);
        sharedGroup = config.getString("shared-regions.group", sharedGroup).trim();
        sharedUrl = config.getString("shared-regions.url", sharedUrl).trim();
        sharedUser = config.getString("shared-regions.user", sharedUser);
        sharedPassword = config.getString("shared-regions.password", sharedPassword);
        read.publish("settings");
    }

    public boolean sharedEnabled() {
        return sharedEnabled;
    }

    public String sharedGroup() {
        return sharedGroup;
    }

    public String sharedUrl() {
        return sharedUrl;
    }

    public String sharedUser() {
        return sharedUser;
    }

    public String sharedPassword() {
        return sharedPassword;
    }

    /**
     * What keeps the {@code shared-regions} section from working, as the middle of a sentence, or
     * {@code null}. Never repeats a value.
     */
    public @Nullable String sharedProblem() {
        if (!SHARED_GROUP.matcher(sharedGroup).matches()) {
            return "group has to be a name of letters, digits, - and _";
        }
        return sharedUrl.startsWith("jdbc:mysql:") || sharedUrl.startsWith("jdbc:mariadb:") ? null
            : "url has to be a MySQL or MariaDB address that starts with jdbc:mysql: or jdbc:mariadb:";
    }

    public boolean verboseLogging() {
        return verboseLogging;
    }

    public boolean membershipGrantsTrust() {
        return membershipGrantsTrust;
    }

    public boolean safezoneIsolation() {
        return safezoneIsolation;
    }

    public boolean stopGhostClimb() {
        return stopGhostClimb;
    }

    public boolean infiniteEffects() {
        return infiniteEffects;
    }

    public boolean bypassJoinLocation() {
        return bypassJoinLocation;
    }

    public boolean updateCheck() {
        return updateCheck;
    }

    public boolean isSqlEnabled() {
        return sqlEnabled && "sql".equalsIgnoreCase(storageType);
    }

    /**
     * Whether {@code storage.type} and {@code storage.sql.enabled} disagree. SQL is only used when
     * both select it, so a half-switched config silently stays on YAML.
     */
    public boolean storageSettingsDisagree() {
        return sqlEnabled != "sql".equalsIgnoreCase(storageType);
    }

    /**
     * Why nobody can tell whether the regions are in a database, or {@code null} when it is clear. That is
     * the case when one of the two storage settings selects SQL and the other holds a word that means
     * nothing. A setting that is missing or selects YAML is clear.
     */
    public @Nullable String storageProblem() {
        return storageProblem;
    }

    private static @Nullable String storageProblem(final @Nullable Object type, final @Nullable Object enabled) {
        if (Boolean.TRUE.equals(enabled) && type != null && !isStorageType(String.valueOf(type))) {
            return "storage.type is " + quote(type) + ", but has to be yaml or sql";
        }
        if ("sql".equalsIgnoreCase(String.valueOf(type)) && enabled != null && !(enabled instanceof Boolean)
            && !"false".equalsIgnoreCase(String.valueOf(enabled).trim())) {
            return "storage.sql.enabled is " + quote(enabled) + (YES.matcher(String.valueOf(enabled)).matches()
                ? " in quotes" : "") + ", but has to be true or false";
        }
        return null;
    }

    private static boolean isStorageType(final String type) {
        return "sql".equalsIgnoreCase(type) || "yaml".equalsIgnoreCase(type.trim());
    }

    private static String quote(final Object value) {
        final String text = value instanceof String || value instanceof Number ? value.toString() : "";
        return HARMLESS.matcher(text).matches() ? "'" + text + "'" : "not a single word";
    }

    /**
     * What {@code storage.type} says when it names no storage, which counts as YAML unless there is a
     * {@link #storageProblem}, or {@code null} when it names one.
     */
    public @Nullable String unknownStorageType() {
        return isStorageType(storageType) ? null : quote(storageType);
    }

    public String storageType() {
        return storageType;
    }

    public Material wandItem() {
        return wandItem;
    }

    public int autoSaveMinutes() {
        return autoSaveMinutes;
    }

    public int unloadSaveWaitSeconds() {
        return unloadSaveWaitSeconds;
    }

    /**
     * Seconds the final saves may take in total before shutdown goes on without them, 0 for no limit.
     */
    public int shutdownSaveLimitSeconds() {
        return shutdownSaveLimitSeconds;
    }

    public MovementMode movementMode() {
        return movementMode;
    }

    public int movementTaskTicks() {
        return movementTaskTicks;
    }

    public String sqlUrl() {
        return sqlUrl;
    }

    public String sqlUser() {
        return sqlUser;
    }

    public String sqlPassword() {
        return sqlPassword;
    }

    public int sqlConnectTimeoutSeconds() {
        return sqlConnectTimeoutSeconds;
    }

    public int sqlReadTimeoutSeconds() {
        return sqlReadTimeoutSeconds;
    }
}

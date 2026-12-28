package com.tricrotism.uworldguard.config;

import com.tricrotism.uworldguard.region.Membership;
import com.tricrotism.uworldguard.util.VerboseLogging;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.jspecify.annotations.NullMarked;

import java.util.Locale;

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

    private String storageType = "yaml";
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

    public void load(final FileConfiguration config) {
        storageType = config.getString("storage.type", storageType);
        autoSaveMinutes = config.getInt("storage.auto-save-minutes", autoSaveMinutes);
        unloadSaveWaitSeconds = Math.max(0, config.getInt("storage.unload-save-wait-seconds", unloadSaveWaitSeconds));
        shutdownSaveLimitSeconds = Math.max(0,
            config.getInt("storage.shutdown-save-limit-seconds", shutdownSaveLimitSeconds));

        final String mode = config.getString("movement.mode", movementMode.name());
        try {
            movementMode = MovementMode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
        } catch (final IllegalArgumentException e) {
            movementMode = MovementMode.EVENT;
        }
        movementTaskTicks = Math.max(1, config.getInt("movement.task-interval-ticks", movementTaskTicks));

        final String wand = config.getString("selection.wand-item", wandItem.name());
        final Material parsed = Material.matchMaterial(wand);
        if (parsed != null) {
            wandItem = parsed;
        }

        updateCheck = config.getBoolean("updates.check", updateCheck);

        verboseLogging = config.getBoolean("logging.verbose", verboseLogging);
        VerboseLogging.set(verboseLogging);

        membershipGrantsTrust = config.getBoolean("regions.membership-grants-trust", membershipGrantsTrust);
        Membership.set(membershipGrantsTrust);
        safezoneIsolation = config.getBoolean("regions.safezone-isolation", safezoneIsolation);
        stopGhostClimb = config.getBoolean("regions.stop-ghost-climb", stopGhostClimb);
        infiniteEffects = config.getBoolean("regions.infinite-effects", infiniteEffects);
        bypassJoinLocation = config.getBoolean("regions.bypass-join-location", bypassJoinLocation);

        sqlEnabled = config.getBoolean("storage.sql.enabled", sqlEnabled);
        sqlUrl = config.getString("storage.sql.url", sqlUrl);
        sqlUser = config.getString("storage.sql.user", sqlUser);
        sqlPassword = config.getString("storage.sql.password", sqlPassword);
        sqlConnectTimeoutSeconds = Math.max(0,
            config.getInt("storage.sql.connect-timeout-seconds", sqlConnectTimeoutSeconds));
        sqlReadTimeoutSeconds = Math.max(0,
            config.getInt("storage.sql.read-timeout-seconds", sqlReadTimeoutSeconds));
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

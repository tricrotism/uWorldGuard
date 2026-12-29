package com.tricrotism.uworldguard.region;

import org.bukkit.World;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Entry point for other plugins. Obtain the instance via
 * {@code com.tricrotism.uworldguard.UWorldGuardApi.regionContainer()}, or from Bukkit's
 * services manager:
 *
 * <pre>{@code
 * RegionContainer container = Bukkit.getServicesManager().load(RegionContainer.class);
 * RegionQuery query = container.createQuery();
 * boolean canBuild = query.testBuild(location, player);
 * }</pre>
 */
@NullMarked
public interface RegionContainer {

    /**
     * The region manager for a world. A world whose regions are not loaded, or that is not loaded
     * itself, answers with a {@linkplain RegionManager#isLocked() locked} manager that refuses
     * everything harmful, so it never reads as wilderness. Check {@link RegionManager#isLocked()} before
     * caching anything from it.
     */
    @Nullable RegionManager get(World world);

    /**
     * An editor for a world's regions, or {@code null} while they are not loaded. Edit through
     * this rather than on the regions directly: see {@link RegionEditor} for what it does that a
     * direct edit does not.
     */
    @Nullable RegionEditor editor(World world);

    /**
     * A reusable query facade over this container.
     */
    RegionQuery createQuery();
}

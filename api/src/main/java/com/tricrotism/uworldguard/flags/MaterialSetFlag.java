package com.tricrotism.uworldguard.flags;

import org.bukkit.Material;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * A flag whose value is a set of {@link Material}s — used by item-list flags such as
 * {@code disable-completely}. Parsing accepts a comma-separated list of material names; the
 * special token {@code SPEAR} expands to every spear tier present on the server (any material
 * whose name ends in {@code SPEAR}), so all tiers can be covered without naming each one. One
 * unknown name refuses the whole input.
 */
@NullMarked
public final class MaterialSetFlag extends Flag<Set<Material>> {

    public MaterialSetFlag(final String name) {
        super(name);
    }

    /**
     * Typed input is all or nothing, so {@code LEVER,STONE_BUTON} is refused rather than stored as
     * {@code LEVER}. {@link #unreadableTokens} names what was wrong.
     */
    @Override
    public @Nullable Set<Material> parse(final String input) {
        final List<String> unreadable = new ArrayList<>(0);
        final Set<Material> materials = read(Arrays.asList(input.split(",")), unreadable);
        return unreadable.isEmpty() ? materials : null;
    }

    @Override
    public List<String> unreadableTokens(final String input) {
        final List<String> unreadable = new ArrayList<>(0);
        read(Arrays.asList(input.split(",")), unreadable);
        return unreadable;
    }

    /**
     * Stored values load leniently: the readable entries are kept and the rest reported.
     */
    @Override
    public @Nullable Set<Material> unmarshal(final Object stored) {
        final Collection<?> tokens = stored instanceof Collection<?> list
            ? list : Arrays.asList(String.valueOf(stored).split(","));
        final List<String> unreadable = new ArrayList<>(0);
        final Set<Material> materials = read(tokens, unreadable);
        DroppedValues.report(getName(), unreadable);
        return materials;
    }

    /**
     * @param unreadable collects the tokens naming no material
     */
    private static @Nullable Set<Material> read(final Collection<?> tokens, final List<String> unreadable) {
        final Set<Material> materials = EnumSet.noneOf(Material.class);
        for (final Object raw : tokens) {
            final String token = String.valueOf(raw).trim();
            if (token.isEmpty()) {
                continue;
            }
            if (token.equalsIgnoreCase("SPEAR")) {
                addSpears(materials);
                continue;
            }
            final Material material = Material.matchMaterial(token);
            if (material != null) {
                materials.add(material);
            } else {
                unreadable.add(token);
            }
        }
        return materials.isEmpty() ? null : materials;
    }

    @Override
    public Object marshal(final Set<Material> value) {
        final List<String> names = new ArrayList<>(value.size());
        for (final Material material : value) {
            names.add(material.name());
        }
        return names;
    }

    private static void addSpears(final Set<Material> out) {
        for (final Material material : Material.values()) {
            if (material.name().endsWith("SPEAR")) {
                out.add(material);
            }
        }
    }
}

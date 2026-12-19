package com.tricrotism.uworldguard.flags;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.EntityType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * A flag whose value is a set of {@link EntityType}s — used by {@code deny-spawn}. Parsing accepts a
 * comma-separated list of either namespaced keys ({@code minecraft:creeper}) or plain names
 * ({@code CREEPER}), so a list copied out of a WorldGuard region file and one typed by hand both work.
 * One unknown name refuses the whole input.
 *
 * <p>Values marshal back as namespaced keys, matching what WorldGuard writes.
 */
@NullMarked
public final class EntityTypeSetFlag extends Flag<Set<EntityType>> {

    public EntityTypeSetFlag(final String name) {
        super(name);
    }

    /**
     * Typed input is all or nothing, so a misspelt entity is refused instead of silently dropped.
     */
    @Override
    public @Nullable Set<EntityType> parse(final String input) {
        final List<String> unreadable = new ArrayList<>(0);
        final Set<EntityType> types = read(Arrays.asList(input.split(",")), unreadable);
        return unreadable.isEmpty() ? types : null;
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
    public @Nullable Set<EntityType> unmarshal(final Object stored) {
        final Collection<?> tokens = stored instanceof Collection<?> list
            ? list : Arrays.asList(String.valueOf(stored).split(","));
        final List<String> unreadable = new ArrayList<>(0);
        final Set<EntityType> types = read(tokens, unreadable);
        DroppedValues.report(getName(), unreadable);
        return types;
    }

    /**
     * @param unreadable collects the non-blank tokens naming no entity type
     */
    private static @Nullable Set<EntityType> read(final Collection<?> tokens, final List<String> unreadable) {
        final Set<EntityType> types = EnumSet.noneOf(EntityType.class);
        for (final Object raw : tokens) {
            final String token = String.valueOf(raw).trim();
            if (token.isEmpty()) {
                continue;
            }
            final EntityType type = entityType(token);
            if (type != null) {
                types.add(type);
            } else {
                unreadable.add(token);
            }
        }
        return types.isEmpty() ? null : types;
    }

    @Override
    public Object marshal(final Set<EntityType> value) {
        final List<String> keys = new ArrayList<>(value.size());
        for (final EntityType type : value) {
            keys.add(type.getKey().asString());
        }
        return keys;
    }

    private static @Nullable EntityType entityType(final String raw) {
        final String token = raw.trim().toLowerCase(Locale.ROOT);
        if (token.isEmpty()) {
            return null;
        }
        final NamespacedKey key = NamespacedKey.fromString(token);
        if (key == null) {
            return null;
        }
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.ENTITY_TYPE).get(key);
    }
}

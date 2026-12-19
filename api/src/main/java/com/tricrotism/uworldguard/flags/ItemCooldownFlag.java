package com.tricrotism.uworldguard.flags;

import org.bukkit.Material;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * A flag mapping items to a use cooldown, used by {@code item-cooldowns}. Input is a comma-separated
 * list of {@code ITEM:seconds} tokens such as {@code iron_spear:2.5,netherite_spear:3}. Seconds may
 * have decimals, must be above 0 and at most {@value #MAX_SECONDS}, and are held as ticks rounded to
 * the nearest one (at least one). Items are looked up as {@link MaterialSetFlag} looks them up and
 * must be items, not blocks with no item form. One bad token refuses the whole input.
 *
 * <p>The value is an unmodifiable map from item to cooldown in ticks.
 */
@NullMarked
public final class ItemCooldownFlag extends Flag<Map<Material, Integer>> {

    /**
     * Longest cooldown accepted, in seconds.
     */
    public static final int MAX_SECONDS = 3600;

    private static final int TICKS_PER_SECOND = 20;

    public ItemCooldownFlag(final String name) {
        super(name);
    }

    @Override
    public @Nullable Map<Material, Integer> parse(final String input) {
        final List<String> unreadable = new ArrayList<>(0);
        final Map<Material, Integer> cooldowns = read(Arrays.asList(input.split(",")), unreadable);
        return unreadable.isEmpty() ? cooldowns : null;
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
    public @Nullable Map<Material, Integer> unmarshal(final Object stored) {
        final Collection<?> tokens = stored instanceof Collection<?> list
            ? list : Arrays.asList(String.valueOf(stored).split(","));
        final List<String> unreadable = new ArrayList<>(0);
        final Map<Material, Integer> cooldowns = read(tokens, unreadable);
        DroppedValues.report(getName(), unreadable);
        return cooldowns;
    }

    /**
     * Written as {@code ITEM:seconds}, the form {@link #parse} reads.
     */
    @Override
    public Object marshal(final Map<Material, Integer> value) {
        final List<String> tokens = new ArrayList<>(value.size());
        for (final Map.Entry<Material, Integer> entry : value.entrySet()) {
            tokens.add(entry.getKey().name() + ":" + seconds(entry.getValue()));
        }
        return tokens;
    }

    private static String seconds(final int ticks) {
        return ticks % TICKS_PER_SECOND == 0
            ? Integer.toString(ticks / TICKS_PER_SECOND) : Double.toString(ticks / (double) TICKS_PER_SECOND);
    }

    /**
     * @param unreadable collects the non-blank tokens that name no item or carry no valid duration
     */
    private static @Nullable Map<Material, Integer> read(final Collection<?> tokens, final List<String> unreadable) {
        final Map<Material, Integer> cooldowns = new EnumMap<>(Material.class);
        for (final Object raw : tokens) {
            final String token = String.valueOf(raw).trim();
            if (token.isEmpty()) {
                continue;
            }
            // the last colon, as a key like minecraft:iron_spear carries one of its own
            final int colon = token.lastIndexOf(':');
            final Material material = colon > 0 ? Material.matchMaterial(token.substring(0, colon).trim()) : null;
            final int ticks = colon > 0 ? ticks(token.substring(colon + 1).trim()) : -1;
            if (material == null || !material.isItem() || ticks <= 0) {
                unreadable.add(token);
                continue;
            }
            cooldowns.put(material, ticks);
        }
        return cooldowns.isEmpty() ? null : Collections.unmodifiableMap(cooldowns);
    }

    /**
     * @return the duration in ticks, or -1 when it is not a number in (0, {@value #MAX_SECONDS}] seconds
     */
    private static int ticks(final String seconds) {
        final double value;
        try {
            value = Double.parseDouble(seconds);
        } catch (final NumberFormatException e) {
            return -1;
        }
        if (!(value > 0.0) || value > MAX_SECONDS) {
            return -1;
        }
        return (int) Math.max(1L, Math.round(value * TICKS_PER_SECOND));
    }
}

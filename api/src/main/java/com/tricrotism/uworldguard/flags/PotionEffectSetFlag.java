package com.tricrotism.uworldguard.flags;

import org.bukkit.NamespacedKey;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * A flag whose value is a set of potion effects — used by {@code give-effects} (the amplifier is
 * applied) and {@code blocked-effects} (only the effect type is consulted). Parsing accepts a
 * comma-separated list of {@code TYPE} or {@code TYPE:amplifier} tokens, where {@code TYPE} is an
 * effect key such as {@code SPEED}, {@code JUMP_BOOST} or {@code minecraft:night_vision}. Bukkit's
 * legacy names ({@code JUMP}, {@code INCREASE_DAMAGE}, ...) are also read.
 *
 * <p>The stored duration is irrelevant: applying services re-apply the effect on a short interval
 * while the player is inside the region, so only type and amplifier round-trip.
 */
@NullMarked
public final class PotionEffectSetFlag extends Flag<Set<PotionEffect>> {

    private static final int DURATION = 200;

    public PotionEffectSetFlag(final String name) {
        super(name);
    }

    /**
     * Typed input is all or nothing, so a misspelt effect is refused instead of silently dropped.
     */
    @Override
    public @Nullable Set<PotionEffect> parse(final String input) {
        final List<String> unreadable = new ArrayList<>(0);
        final Set<PotionEffect> effects = read(input.split(","), unreadable);
        return unreadable.isEmpty() ? effects : null;
    }

    /**
     * @param unreadable collects the tokens naming no known effect, for the caller to report
     */
    private static @Nullable Set<PotionEffect> read(final String[] tokens, final List<String> unreadable) {
        final Set<PotionEffect> effects = new LinkedHashSet<>();
        for (final String raw : tokens) {
            final String token = raw.trim();
            if (token.isEmpty()) {
                continue;
            }
            // The last colon, as a key like minecraft:speed carries one of its own.
            final int colon = token.lastIndexOf(':');
            int amplifier = 0;
            String name = token;
            if (colon >= 0) {
                try {
                    amplifier = Math.max(0, Integer.parseInt(token.substring(colon + 1).trim()));
                    name = token.substring(0, colon).trim();
                } catch (final NumberFormatException e) {
                    amplifier = 0;
                }
            }
            final PotionEffectType type = effectType(name);
            if (type == null) {
                unreadable.add(token);
                continue;
            }
            effects.add(new PotionEffect(type, DURATION, amplifier, true, false, false));
        }
        return effects.isEmpty() ? null : effects;
    }

    @Override
    public List<String> unreadableTokens(final String input) {
        final List<String> unreadable = new ArrayList<>(0);
        read(input.split(","), unreadable);
        return unreadable;
    }

    /**
     * Stored values load leniently: the readable effects are kept and the rest reported, so one
     * effect this server no longer knows does not cost the region the whole list.
     */
    @Override
    public @Nullable Set<PotionEffect> unmarshal(final Object stored) {
        final String[] tokens;
        if (stored instanceof Collection<?> list) {
            tokens = new String[list.size()];
            int i = 0;
            for (final Object element : list) {
                tokens[i++] = String.valueOf(element);
            }
        } else {
            tokens = String.valueOf(stored).split(",");
        }
        final List<String> unreadable = new ArrayList<>(0);
        final Set<PotionEffect> effects = read(tokens, unreadable);
        DroppedValues.report(getName(), unreadable);
        return effects;
    }

    /**
     * Saved by registry key. {@code getName()} returns Bukkit's legacy names, nine of which
     * ({@code JUMP}, {@code INCREASE_DAMAGE}, ...) the registry lookup cannot read back.
     */
    @Override
    public Object marshal(final Set<PotionEffect> value) {
        final List<String> tokens = new ArrayList<>(value.size());
        for (final PotionEffect effect : value) {
            tokens.add(name(effect.getType()) + ":" + effect.getAmplifier());
        }
        return tokens;
    }

    /**
     * The name a player would type: {@code JUMP_BOOST} for a vanilla effect, the full key otherwise.
     */
    public static String name(final PotionEffectType type) {
        final NamespacedKey key = type.getKey();
        return NamespacedKey.MINECRAFT.equals(key.getNamespace())
            ? key.getKey().toUpperCase(Locale.ROOT) : key.asString();
    }

    /**
     * Bukkit's legacy names that differ from the registry key. Older saves wrote these.
     */
    private static final Map<String, String> LEGACY = Map.of(
        "slow", "slowness", "fast_digging", "haste", "slow_digging", "mining_fatigue",
        "increase_damage", "strength", "heal", "instant_health", "harm", "instant_damage",
        "jump", "jump_boost", "confusion", "nausea", "damage_resistance", "resistance");

    @SuppressWarnings("deprecation")
    private static @Nullable PotionEffectType effectType(final String name) {
        final String lower = name.toLowerCase(Locale.ROOT);
        final PotionEffectType type = PotionEffectType.getByName(lower);
        if (type != null) {
            return type;
        }
        final String modern = LEGACY.get(lower);
        return modern == null ? null : PotionEffectType.getByName(modern);
    }
}

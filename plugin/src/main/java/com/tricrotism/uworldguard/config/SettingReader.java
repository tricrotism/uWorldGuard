package com.tricrotism.uworldguard.config;

import org.bukkit.configuration.ConfigurationSection;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Reads settings by what they say. Bukkit answers with the default when a value has another type, so
 * {@code "false"} in quotes counted as {@code true} without a word.
 *
 * <p>A value whose meaning is clear counts, whatever its type. Any other is noted, with what is used
 * instead, for the console and for staff. What each part of the plugin has noted stays until it reads its
 * settings again.
 */
@NullMarked
public final class SettingReader {

    /**
     * What may be repeated to an admin. A misplaced line can put the address or password of the database
     * anywhere.
     */
    private static final Pattern HARMLESS = Pattern.compile("[^:/=@]{1,20}");
    private static final Pattern HOLDS_SECRETS = Pattern.compile("storage(\\.sql(\\..*)?)?|shared-regions(\\..*)?");

    private record Notes(List<String> unclear, List<String> heeded) {}

    private static final Map<String, Notes> NOTES = new TreeMap<>();

    private final String file;
    private final ConfigurationSection config;
    private final List<String> unclear = new ArrayList<>();
    private final List<String> heeded = new ArrayList<>();

    public SettingReader(final String file, final ConfigurationSection config) {
        this.file = file;
        this.config = config;
    }

    /**
     * @param fallback for a setting that is not there
     * @param strict   for one that is unclear: whichever answer protects more
     */
    public boolean yes(final String path, final boolean fallback, final boolean strict) {
        final Object value = config.get(path, null);
        if (value == null) {
            return fallback;
        }
        final Boolean meaning = yesOrNo(value);
        if (meaning == null) {
            unclear(path, strict + " is used");
            return strict;
        }
        if (!(value instanceof Boolean) && meaning != fallback) {
            heeded(path, String.valueOf(fallback));
        }
        return meaning;
    }

    public int number(final String path, final int fallback) {
        final Object value = config.get(path, null);
        if (value == null) {
            return fallback;
        }
        final Integer meaning = wholeNumber(value);
        if (meaning == null) {
            unclear(path, fallback + " is used");
            return fallback;
        }
        if (!(value instanceof Number) && meaning != fallback) {
            heeded(path, String.valueOf(fallback));
        }
        return meaning;
    }

    /**
     * A list of names. One name, or several with commas between them, count as one too.
     *
     * @param instead what happens when it is unclear
     * @return {@code null} when it is unclear
     */
    public @Nullable List<String> names(final String path, final String instead) {
        final Object value = config.get(path, null);
        if (value == null) {
            return List.of();
        }
        if (value instanceof ConfigurationSection || value instanceof Map<?, ?>) {
            unclear(path, instead);
            return null;
        }
        final Collection<?> parts = value instanceof final Collection<?> list ? list : List.of(value.toString().split(","));
        final List<String> names = new ArrayList<>();
        for (final Object part : parts) {
            if (part instanceof Collection<?> || part instanceof Map<?, ?>) {
                unclear(path, instead);
                return null;
            }
            if (part != null && !part.toString().isBlank()) {
                names.add(part.toString().trim());
            }
        }
        if (!(value instanceof Collection<?>) && !names.isEmpty()) {
            heeded(path, "an empty list");
        }
        return names;
    }

    /**
     * A list whose parts have settings of their own. A single one without its dash counts as one too.
     */
    public List<Map<?, ?>> entries(final String path) {
        final Object value = config.get(path, null);
        if (value instanceof final ConfigurationSection single && !single.getKeys(false).isEmpty()) {
            heeded(path, "an empty list");
            return List.of(single.getValues(false));
        }
        final List<Map<?, ?>> entries = new ArrayList<>();
        if (value instanceof final Collection<?> list) {
            for (final Object part : list) {
                if (part instanceof final Map<?, ?> entry) {
                    entries.add(entry);
                } else if (part != null) {
                    unclear(path, "every entry has to have settings of its own, so one is left out");
                }
            }
        } else if (value != null && !(value instanceof ConfigurationSection) && !value.toString().isBlank()) {
            unclear(path, "no entry is used");
        }
        return entries;
    }

    /**
     * Notes each of {@code paths} that holds something else than settings.
     */
    public void expectSections(final String... paths) {
        for (final String path : paths) {
            final Object value = config.get(path, null);
            if (value != null && !(value instanceof ConfigurationSection)
                && !(value instanceof final Collection<?> list && list.isEmpty()) && !value.toString().isBlank()) {
                unclear(path, "it has to hold settings of its own, so the defaults are used");
            }
        }
    }

    /**
     * @param instead what is used, as the rest of a sentence
     */
    public void unclear(final String path, final String instead) {
        unclear.add(file + ": " + path + " is " + shown(path) + ", " + instead);
    }

    private void heeded(final String path, final String before) {
        heeded.add(path + " is " + shown(path) + " (was " + (HOLDS_SECRETS.matcher(path).matches() ? "the default" : before) + ")");
    }

    private String shown(final String path) {
        final Object value = config.get(path, null);
        if (HOLDS_SECRETS.matcher(path).matches()) {
            return "not shown here";
        }
        if (value instanceof ConfigurationSection || value instanceof Collection<?> || value instanceof Map<?, ?>) {
            return "a list or section";
        }
        final String text = String.valueOf(value);
        return HARMLESS.matcher(text).matches() ? "'" + text + "'" : text.isEmpty() ? "empty" : "not a single word";
    }

    /**
     * Replaces what {@code part} has noted before.
     */
    public void publish(final String part) {
        synchronized (NOTES) {
            NOTES.put(part, new Notes(List.copyOf(unclear), List.copyOf(heeded)));
        }
    }

    /**
     * Every value nobody can be sure about, and what is used instead.
     */
    public static List<String> allUnclear() {
        synchronized (NOTES) {
            return NOTES.values().stream().flatMap(notes -> notes.unclear().stream()).toList();
        }
    }

    /**
     * Every value that counts now and was ignored by versions that asked for its type.
     */
    public static List<String> allHeeded() {
        synchronized (NOTES) {
            return NOTES.values().stream().flatMap(notes -> notes.heeded().stream()).toList();
        }
    }

    /**
     * What {@code value} says, or {@code null} when that is not clear.
     */
    public static @Nullable Boolean yesOrNo(final Object value) {
        return switch (value.toString().trim().toLowerCase(Locale.ROOT)) {
            case "true", "yes", "on", "y", "1" -> true;
            case "false", "no", "off", "n", "0" -> false;
            default -> null;
        };
    }

    /**
     * What {@code value} says, or {@code null} when it is no number or too large. Digits after the point
     * are cut off, as Bukkit does.
     */
    public static @Nullable Integer wholeNumber(final Object value) {
        try {
            final double number = value instanceof final Number given ? given.doubleValue()
                : value instanceof final String text ? Integer.parseInt(text.trim()) : Double.NaN;
            return number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE ? (int) number : null;
        } catch (final NumberFormatException _) {
            return null;
        }
    }
}

package com.tricrotism.uworldguard.config;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.reader.ReaderException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What can be said about a {@code config.yml} that is not valid YAML. Bukkit reads such a file as an empty
 * one, which selects the YAML storage and opens every world without its regions when they are in a
 * database.
 */
@NullMarked
public final class ConfigFile {

    private static final Pattern STORAGE = Pattern.compile("([\"']?)storage\\1\\s*:(.*)");
    private static final Pattern SETTING = Pattern.compile("\\s+([\"']?)(type|enabled)\\1\\s*:\\s*([\"']?)(.*?)\\3\\s*");

    private ConfigFile() {}

    /**
     * Why the file cannot be read, in words for an admin, or {@code null} when it can be or does not exist.
     * Never quotes the file, which holds the database password.
     */
    public static @Nullable String problem(final Path file) {
        final String text;
        try {
            text = Files.readString(file);
        } catch (final NoSuchFileException _) {
            return null;
        } catch (final IOException e) {
            return "it could not be opened as a text file (" + e.getClass().getSimpleName() + ")";
        }
        try {
            new YamlConfiguration().loadFromString(text);
            return null;
        } catch (final InvalidConfigurationException | RuntimeException e) {
            return explain(e, text);
        }
    }

    /**
     * What Bukkit's loader threw about {@code text}, on one line and with the place an editor shows. A quote
     * or bracket that is never closed is only noticed much later, so the line it opens in is named too.
     */
    public static String explain(final Exception thrown, final String text) {
        final Throwable cause = thrown instanceof InvalidConfigurationException ? thrown.getCause() : thrown;
        if (cause instanceof final ReaderException reader) {
            final int at = Math.min(reader.getPosition(), text.length());
            return "near line " + (text.substring(0, at).chars().filter(c -> c == '\n').count() + 1)
                + ": a character that is not allowed (code " + reader.getCodePoint() + ")";
        }
        if (!(cause instanceof final MarkedYAMLException yaml)) {
            return cause == null ? "it does not consist of settings" : "it is not valid YAML (" + cause.getClass().getSimpleName() + ")";
        }
        final Mark mark = yaml.getProblemMark();
        final Mark opened = yaml.getContextMark();
        final String where = mark == null ? "" : "near line " + (mark.getLine() + 1) + ", column " + (mark.getColumn() + 1) + ": ";
        final String problem = yaml.getProblem() == null ? "it is not valid YAML" : yaml.getProblem();
        return where + (problem.contains("alias") || problem.contains("tag")
            ? "a value that starts with *, & or ! has to be in quotes" : problem)
            + (mark == null || opened == null || opened.getLine() == mark.getLine() ? ""
            : ". The part it belongs to starts in line " + (opened.getLine() + 1));
    }

    /**
     * Whether a file that cannot be read still says clearly that the regions are in YAML files, going by
     * its lines alone. SQL is only used when {@code storage.type} and {@code storage.sql.enabled} both
     * select it, so one line that says otherwise is enough. A file without a word about storage counts,
     * and anything unclear does not.
     */
    public static boolean selectsYaml(final String text) {
        boolean anyStorage = false;
        boolean inStorage = false;
        boolean mentioned = false;
        @Nullable Boolean yaml = null;
        @Nullable Boolean off = null;
        for (final String line : text.lines().toList()) {
            final String setting = withoutComment(line);
            if (setting.isBlank()) {
                continue;
            }
            final String lower = setting.toLowerCase(Locale.ROOT);
            mentioned |= lower.contains("storage") || lower.contains("sql");
            if (!Character.isWhitespace(setting.charAt(0))) {
                final Matcher section = STORAGE.matcher(setting);
                inStorage = section.matches();
                if (inStorage && (anyStorage || !section.group(2).isBlank())) {
                    return false;
                }
                anyStorage |= inStorage;
                continue;
            }
            final Matcher found = SETTING.matcher(setting);
            if (!inStorage || !found.matches()) {
                continue;
            }
            if (found.group(2).equals("type")) {
                yaml = !Boolean.FALSE.equals(yaml) && found.group(4).equalsIgnoreCase("yaml");
            } else {
                off = !Boolean.FALSE.equals(off) && found.group(4).equalsIgnoreCase("false");
            }
        }
        return !mentioned || Boolean.TRUE.equals(yaml) || Boolean.TRUE.equals(off);
    }

    private static String withoutComment(final String line) {
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }
}

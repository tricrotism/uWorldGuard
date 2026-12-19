package com.tricrotism.uworldguard.text;

import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;
import org.jspecify.annotations.NullMarked;

import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thin bridge to PlaceholderAPI. The referenced PlaceholderAPI classes resolve lazily on
 * first call, so this is only ever touched when {@link MessageService} has confirmed the
 * plugin is installed — keeping the soft dependency truly optional.
 */
@NullMarked final class PlaceholderSupport {

    private static final Pattern PLACEHOLDER = Pattern.compile("%[^%\\s]+%");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private PlaceholderSupport() {
    }

    static String expand(final Player player, final String text) {
        return PlaceholderAPI.setPlaceholders(player, text);
    }

    /**
     * {@code template} with each placeholder expanded and its value's MiniMessage tags escaped, for a
     * template that is parsed as MiniMessage afterwards. A value is player-controlled (a nickname in
     * {@code %player_displayname%}), so expanding it raw let a player inject click and hover tags.
     *
     * @param player who the placeholders are expanded against
     * @param template the operator's MiniMessage template
     * @return the template with escaped values in place of the placeholders
     */
    static String expandEscaped(final Player player, final String template) {
        return escapedValues(template, raw -> PlaceholderAPI.setPlaceholders(player, raw));
    }

    /**
     * The substitution behind {@link #expandEscaped}, with the lookup passed in so it runs without
     * PlaceholderAPI. A placeholder the lookup leaves unchanged is copied through as it was.
     *
     * @param template the operator's MiniMessage template
     * @param lookup   expands one {@code %placeholder%}
     * @return the template with escaped values in place of the placeholders
     */
    static String escapedValues(final String template, final UnaryOperator<String> lookup) {
        return substitute(template, lookup, MiniMessage.miniMessage()::escapeTags);
    }

    /**
     * {@code command} with each placeholder expanded and all whitespace removed from its value. A
     * value is player-controlled, and a space in it would add arguments to the dispatched command.
     * The operator's own text, spaces included, is kept as written.
     *
     * @param player  who the placeholders are expanded against
     * @param command the operator's command, without the leading slash
     * @return the command with one-word values in place of the placeholders
     */
    static String expandForCommand(final Player player, final String command) {
        return commandValues(command, raw -> PlaceholderAPI.setPlaceholders(player, raw));
    }

    /**
     * The substitution behind {@link #expandForCommand}, with the lookup passed in so it runs without
     * PlaceholderAPI. A placeholder the lookup leaves unchanged is copied through as it was.
     *
     * @param command the operator's command
     * @param lookup  expands one {@code %placeholder%}
     * @return the command with one-word values in place of the placeholders
     */
    static String commandValues(final String command, final UnaryOperator<String> lookup) {
        return substitute(command, lookup, value -> WHITESPACE.matcher(value).replaceAll(""));
    }

    private static String substitute(
        final String template, final UnaryOperator<String> lookup, final UnaryOperator<String> clean
    ) {
        final Matcher matcher = PLACEHOLDER.matcher(template);
        if (!matcher.find()) {
            return template;
        }
        final StringBuilder out = new StringBuilder(template.length() + 16);
        int last = 0;
        do {
            final String raw = matcher.group();
            final String value = lookup.apply(raw);
            out.append(template, last, matcher.start())
                .append(value.equals(raw) ? raw : clean.apply(value));
            last = matcher.end();
        } while (matcher.find());
        return out.append(template, last, template.length()).toString();
    }
}

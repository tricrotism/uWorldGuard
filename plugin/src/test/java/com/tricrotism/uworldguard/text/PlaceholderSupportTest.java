package com.tricrotism.uworldguard.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PlaceholderAPI values are player-controlled, so they go into a MiniMessage template as text and
 * into a command as a single word.
 */
class PlaceholderSupportTest {

    @Test
    void aValueCannotInjectTags() {
        final String text = PlaceholderSupport.escapedValues("<gray>Hi %player_displayname%!",
            raw -> "<click:run_command:'/op me'>Bob</click>");

        final Component shown = Messages.format(text);

        assertNull(shown.clickEvent());
        for (final Component child : shown.children()) {
            assertNull(child.clickEvent());
        }
        assertEquals("Hi <click:run_command:'/op me'>Bob</click>!",
            PlainTextComponentSerializer.plainText().serialize(shown));
    }

    @Test
    void theTemplateKeepsItsOwnTagsAndUnknownPlaceholders() {
        final String text = PlaceholderSupport.escapedValues("<gray>%unknown% and %player_name%",
            raw -> raw.equals("%player_name%") ? "Bob" : raw);

        assertEquals("<gray>%unknown% and Bob", text);
    }

    @Test
    void aCommandValueCannotAddArguments() {
        final String command = PlaceholderSupport.commandValues("give %player_name% %town% 1",
            raw -> raw.equals("%town%") ? "diamond 64\n\top" : "Bob");

        assertEquals("give Bob diamond64op 1", command);
    }

    @Test
    void aCommandKeepsTheOperatorsSpacesAndUnknownPlaceholders() {
        assertEquals("say  hi %unknown%", PlaceholderSupport.commandValues("say  hi %unknown%", raw -> raw));
    }
}

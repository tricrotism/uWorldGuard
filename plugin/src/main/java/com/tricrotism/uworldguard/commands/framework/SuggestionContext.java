package com.tricrotism.uworldguard.commands.framework;

import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.bukkit.command.CommandSender;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * What a {@link Suggestions} provider can see besides the text being completed: who is typing, and
 * the arguments typed before the one being completed.
 */
@NullMarked
public final class SuggestionContext {

    private final CommandSender sender;
    private final CommandContext<CommandSourceStack> context;

    SuggestionContext(final CommandSender sender, final CommandContext<CommandSourceStack> context) {
        this.sender = sender;
        this.context = context;
    }

    public CommandSender sender() {
        return sender;
    }

    /**
     * The argument {@code name} as typed, or {@code fallback} when it has not been typed yet. The
     * whole context chain is searched, because a redirect such as {@code /execute ... run} keeps the
     * later arguments in a child context.
     */
    public String getOrDefault(final String name, final String fallback) {
        for (@Nullable CommandContext<CommandSourceStack> at = context; at != null; at = at.getChild()) {
            try {
                return String.valueOf(at.getArgument(name, Object.class));
            } catch (final IllegalArgumentException notHere) {
                // Brigadier offers no lookup that does not throw for a missing argument
            }
        }
        return fallback;
    }
}

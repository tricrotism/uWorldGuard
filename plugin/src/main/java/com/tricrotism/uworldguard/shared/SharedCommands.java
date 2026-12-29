package com.tricrotism.uworldguard.shared;

import com.tricrotism.uworldguard.commands.framework.Argument;
import com.tricrotism.uworldguard.commands.framework.Command;
import com.tricrotism.uworldguard.commands.framework.CommandDescription;
import com.tricrotism.uworldguard.commands.framework.CommandFlag;
import com.tricrotism.uworldguard.commands.framework.Permission;
import com.tricrotism.uworldguard.shared.SharedSync.Outcome;
import com.tricrotism.uworldguard.text.Messages;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.logging.Level;

/**
 * Picks the regions this server shares with others.
 */
@NullMarked
public final class SharedCommands {

    private final Plugin plugin;
    private final @Nullable SharedRegions shared;

    /**
     * @param shared {@code null} while sharing is off, and the commands then say how to turn it on
     */
    public SharedCommands(final Plugin plugin, final @Nullable SharedRegions shared) {
        this.plugin = plugin;
        this.shared = shared;
    }

    private interface Action {
        Outcome on(SharedSync sync, String world, String id) throws Exception;
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg share <id>")
    @CommandDescription("Share a region with the other servers")
    @Permission("uworldguard.region.share")
    public void share(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @CommandFlag(value = "world", aliases = "w", suggestions = "worlds") final @Nullable String worldName
    ) {
        run(sender, id, worldName, SharedSync::share,
            "<green><aqua><id></aqua> is shared now. The other servers have it within about 2 seconds.");
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg unshare <id>")
    @CommandDescription("Stop sharing a region, every server keeps it as its own")
    @Permission("uworldguard.region.share")
    public void unshare(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @CommandFlag(value = "world", aliases = "w", suggestions = "worlds") final @Nullable String worldName
    ) {
        run(sender, id, worldName, SharedSync::release,
            "<green><aqua><id></aqua> is not shared any more. Every server keeps it as a region of its own.");
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg shared take <id>")
    @CommandDescription("Replace this server's own region with the shared one of that name")
    @Permission("uworldguard.region.share")
    public void take(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @CommandFlag(value = "world", aliases = "w", suggestions = "worlds") final @Nullable String worldName
    ) {
        run(sender, id, worldName, SharedSync::take, "<green>This server has the shared <aqua><id></aqua> now.");
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg shared")
    @CommandDescription("List the shared regions")
    @Permission("uworldguard.region.share")
    public void list(final CommandSender sender) {
        final SharedRegions current = shared;
        if (current == null) {
            tellOff(sender);
            return;
        }
        plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> {
            sender.sendMessage(Messages.format(current.sync().isAnswering()
                    ? "<gray>Shared regions, group <white><group></white>. <green>The database answers."
                    : "<gray>Shared regions, group <white><group></white>. <red>The database does not answer, so they cannot be edited.",
                Placeholder.unparsed("group", current.group())));
            final Map<String, List<String>> all = current.names().all();
            if (all.isEmpty()) {
                sender.sendMessage(Messages.format("<gray>None yet. Share one with <aqua>/uwg share \\<id></aqua>."));
            }
            all.forEach((world, ids) -> sender.sendMessage(Messages.format("<gray><world>: <aqua><ids>",
                Placeholder.unparsed("world", world), Placeholder.unparsed("ids", String.join(", ", ids)))));
            current.sync().inTheWay().forEach((world, ids) -> sender.sendMessage(Messages.format(
                "<yellow><world>: this server has regions of its own named <aqua><ids></aqua>, so it does not use the shared ones."
                    + " <gray>/uwg shared take \\<id> replaces yours.",
                Placeholder.unparsed("world", world), Placeholder.unparsed("ids", String.join(", ", ids)))));
        });
    }

    private void run(
        final CommandSender sender, final String id, final @Nullable String worldName, final Action action, final String done
    ) {
        final SharedRegions current = shared;
        if (current == null) {
            tellOff(sender);
            return;
        }
        final World world = worldName != null ? Bukkit.getWorld(worldName) : sender instanceof final Player player ? player.getWorld() : null;
        if (world == null) {
            sender.sendMessage(worldName == null
                ? Messages.format("<red>Name the world from the console, like <aqua>-w world</aqua> at the end.")
                : Messages.format("<red>No world named <aqua><world></aqua>.", Placeholder.unparsed("world", worldName)));
            return;
        }
        final String name = world.getName();
        plugin.getServer().getAsyncScheduler().runNow(plugin, _ -> {
            try {
                sender.sendMessage(Messages.format(answer(action.on(current.sync(), name, id), done), Placeholder.unparsed("id", id)));
            } catch (final Exception e) {
                plugin.getLogger().log(Level.WARNING, "A change of the shared region '" + id + "' failed", e);
                sender.sendMessage(Messages.format("<red>The database did not answer. The console says why. Look at"
                    + " <aqua>/uwg shared</aqua> before you try again."));
            }
        });
    }

    private static String answer(final Outcome outcome, final String done) {
        return switch (outcome) {
            case DONE -> done;
            case NOT_ANSWERING -> "<red>The database of the shared regions does not answer, or this world is still loading. Try again in a moment.";
            case NOT_FOUND -> "<red>There is no region <aqua><id></aqua> here to do that with.";
            case IS_GLOBAL -> "<red>The global region cannot be shared.";
            case ALREADY -> "<yellow><aqua><id></aqua> is shared already.";
            case TAKEN -> "<red>Another server shares a region named <aqua><id></aqua> already."
                + " <gray>/uwg shared take <id> replaces yours with it.";
            case PARENT_NOT_SHARED -> "<red>Share the parent of <aqua><id></aqua> first.";
            case HAS_SHARED_CHILD -> "<red><aqua><id></aqua> is the parent of a shared region. Stop sharing that one first.";
            case NOT_SHARED -> "<red><aqua><id></aqua> is not shared.";
        };
    }

    private static void tellOff(final CommandSender sender) {
        sender.sendMessage(Messages.format("<red>Sharing regions is off. Turn it on under <aqua>shared-regions</aqua> in"
            + " config.yml on every server, with the same database and group, and restart."));
    }
}

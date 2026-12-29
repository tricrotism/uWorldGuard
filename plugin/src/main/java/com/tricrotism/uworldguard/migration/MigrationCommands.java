package com.tricrotism.uworldguard.migration;

import com.tricrotism.uworldguard.UWorldGuard;
import com.tricrotism.uworldguard.commands.framework.Command;
import com.tricrotism.uworldguard.commands.framework.CommandDescription;
import com.tricrotism.uworldguard.commands.framework.CommandFlag;
import com.tricrotism.uworldguard.commands.framework.Permission;
import com.tricrotism.uworldguard.region.FlagGroupSupport;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.text.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.jspecify.annotations.NullMarked;

import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Admin command that imports regions from an existing WorldGuard installation. Built into the same
 * command tree as the region commands (see {@code RegionCommands#register}).
 */
@NullMarked
public final class MigrationCommands {

    /**
     * Cap on individually logged failures. A systematic mismatch (every region carrying the same
     * unreadable flag) would otherwise write one line per region; the count above the list is
     * always exact.
     */
    private static final int MAX_LOGGED_WARNINGS = 100;

    private final UWorldGuard plugin;
    private final RegionContainerImpl container;
    private final WorldGuardImporter importer;

    public MigrationCommands(final UWorldGuard plugin, final RegionContainerImpl container) {
        this.plugin = plugin;
        this.container = container;
        this.importer = new WorldGuardImporter(plugin.getDataFolder().getParentFile());
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg migrate worldguard")
    @CommandDescription("Import regions from an existing WorldGuard installation")
    @Permission("uworldguard.admin.migrate")
    public void migrate(final CommandSender sender, @CommandFlag(value = "overwrite", aliases = "o") final boolean overwrite) {
        final Map<String, RegionManager> targets = new LinkedHashMap<>();
        for (final World world : Bukkit.getWorlds()) {
            final RegionManager manager = container.get(world);
            if (manager.isLocked()) {
                error(sender, "<aqua><world></aqua> is locked, because its own regions are not loaded, so nothing is"
                    + " imported there. The console says why.", Placeholder.unparsed("world", world.getName()));
            } else {
                targets.put(world.getName(), manager);
            }
        }

        plugin.getServer().getAsyncScheduler().runNow(plugin, task -> run(sender, targets, overwrite));
    }

    private void run(final CommandSender sender, final Map<String, RegionManager> targets, final boolean overwrite) {
        int totalImported = 0;
        int totalConflicts = 0;
        int worldsWithData = 0;
        int totalGroupQualifiers = 0;
        final Map<String, Integer> unmappedFlags = new TreeMap<>();
        final List<String> warnings = new ArrayList<>();

        for (final Map.Entry<String, RegionManager> entry : targets.entrySet()) {
            final String world = entry.getKey();
            if (!importer.hasData(world)) {
                continue;
            }
            worldsWithData++;

            final WorldGuardImporter.Result result;
            try {
                result = importer.importWorld(world, entry.getValue(), overwrite);
            } catch (final Exception e) {
                plugin.getLogger().log(Level.WARNING, "WorldGuard migration failed for world " + world, e);
                error(sender, "Failed to migrate world <aqua><world></aqua>: <reason>",
                    Placeholder.unparsed("world", world),
                    Placeholder.unparsed("reason", String.valueOf(e.getMessage())));
                continue;
            }
            if (result == null) {
                continue;
            }

            if (result.imported() > 0) {
                entry.getValue().markDirty();
            }
            totalImported += result.imported();
            totalConflicts += result.conflicts().size();
            totalGroupQualifiers += result.groupQualifiers();
            result.unmappedFlags().forEach((name, count) -> unmappedFlags.merge(name, count, Integer::sum));
            for (final String warning : result.warnings()) {
                warnings.add("[" + world + "] " + warning);
            }

            String line = "<aqua><world></aqua>: imported " + result.imported();
            if (result.skipped() > 0) {
                line += ", skipped " + result.skipped() + " unsupported";
            }
            if (!result.conflicts().isEmpty()) {
                line += ", " + result.conflicts().size() + " already exist (<conflicts>)";
            }
            note(sender, line,
                Placeholder.unparsed("world", world),
                Placeholder.component("conflicts", listed(result.conflicts().stream()
                    .map(id -> Component.text(id, NamedTextColor.AQUA)).toList())));
        }

        if (worldsWithData == 0) {
            error(sender, "No WorldGuard region data found under <aqua>plugins/WorldGuard/worlds</aqua>.");
            return;
        }

        success(sender, "Migration complete: imported " + totalImported + " region(s) from "
            + worldsWithData + " world(s).");
        if (totalConflicts > 0 && !overwrite) {
            note(sender, "<yellow>" + totalConflicts + " region(s) already existed and were left untouched. "
                + "Re-run with <aqua>--overwrite</aqua> to replace them.");
        }

        if (!unmappedFlags.isEmpty()) {
            final List<Component> flags = new ArrayList<>(unmappedFlags.size());
            unmappedFlags.forEach((name, count) -> flags.add(Component.text(name, NamedTextColor.AQUA)
                .append(Component.text(" ×" + count, NamedTextColor.DARK_GRAY))));
            note(sender, "<yellow>" + unmappedFlags.size()
                + " WorldGuard flag(s) have no uWorldGuard equivalent and were not imported:");
            note(sender, "<flags>", Placeholder.component("flags", listed(flags)));
            plugin.getLogger().warning("WorldGuard migration: unmapped flags " + unmappedFlags);
        }

        if (!warnings.isEmpty()) {
            note(sender, "<yellow>" + warnings.size() + " item(s) could not be applied. "
                + "See console for the full list.");
            final Logger log = plugin.getLogger();
            log.warning("WorldGuard migration: " + warnings.size() + " item(s) could not be applied:");
            final int shown = Math.min(warnings.size(), MAX_LOGGED_WARNINGS);
            for (int i = 0; i < shown; i++) {
                log.warning("  " + warnings.get(i));
            }
            if (warnings.size() > shown) {
                log.warning("  ... and " + (warnings.size() - shown)
                    + " more, not listed to keep the log readable.");
            }
        }

        if (totalGroupQualifiers > 0) {
            note(sender, "<yellow>" + totalGroupQualifiers + " per-flag region group(s) "
                + "(<aqua>&lt;flag&gt;-group</aqua>) could not be read and were dropped, so those flags "
                + "now apply to everyone in the region.");
        }

        final List<FlagGroupSupport.Finding> unenforced = new ArrayList<>();
        for (final Map.Entry<String, RegionManager> entry : targets.entrySet()) {
            unenforced.addAll(FlagGroupSupport.audit(entry.getKey(), entry.getValue()));
        }
        if (!unenforced.isEmpty()) {
            note(sender, "<yellow>" + unenforced.size() + " imported group qualifier(s) are stored but "
                + "not yet enforced — those flags currently apply to everyone in the region:");
            for (final FlagGroupSupport.Finding f : unenforced) {
                note(sender, "  <aqua><region></aqua> <dark_gray>/</dark_gray> <aqua><flag></aqua>"
                        + " <dark_gray>→ <group> <gray>(<world>)",
                    Placeholder.unparsed("region", f.region()),
                    Placeholder.unparsed("flag", f.flag()),
                    Placeholder.unparsed("group", f.group().serialized()),
                    Placeholder.unparsed("world", f.world()));
            }
        }
    }

    /**
     * Comma-separated, for names read from WorldGuard's files, which must not be parsed as tags.
     */
    private static Component listed(final List<? extends Component> items) {
        return Component.join(JoinConfiguration.separator(Component.text(", ", NamedTextColor.GRAY)), items);
    }

    private static void error(final CommandSender sender, final String message, final TagResolver... resolvers) {
        sender.sendMessage(Messages.format("<red>" + message, resolvers));
    }

    private static void success(final CommandSender sender, final String message) {
        sender.sendMessage(Messages.format("<green>" + message));
    }

    private static void note(final CommandSender sender, final String message, final TagResolver... resolvers) {
        sender.sendMessage(Messages.format("<gray>" + message, resolvers));
    }
}

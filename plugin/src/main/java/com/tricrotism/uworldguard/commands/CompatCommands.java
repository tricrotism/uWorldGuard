package com.tricrotism.uworldguard.commands;

import com.tricrotism.uworldguard.commands.framework.Command;
import com.tricrotism.uworldguard.commands.framework.CommandDescription;
import com.tricrotism.uworldguard.commands.framework.Permission;
import com.tricrotism.uworldguard.text.Messages;
import com.tricrotism.uworldguard.wgcompat.CompatDiagnostics;
import com.tricrotism.uworldguard.wgcompat.WgCompatBridge;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;

import java.util.Map;

@NullMarked
public final class CompatCommands {

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg compat")
    @CommandDescription("WorldGuard API compatibility diagnostics")
    @Permission("uworldguard.compat")
    public void compat(final CommandSender sender) {
        sender.sendMessage(Messages.format("<gray>WorldGuard API compatibility"));

        if (WgCompatBridge.active()) {
            sender.sendMessage(Messages.format(
                "<green>Active<gray> — emulating the WorldGuard 7 API. This is uWorldGuard, "
                    + "not EngineHub WorldGuard; report problems here, not to EngineHub."));
        } else {
            sender.sendMessage(Messages.format(
                "<red>Inactive<gray> — <reason>",
                Placeholder.unparsed("reason", WgCompatBridge.inactiveReason())));
        }

        final Plugin worldEdit = Bukkit.getPluginManager().getPlugin("WorldEdit");
        sender.sendMessage(Messages.format("<gray>WorldEdit: <white><version>",
            Placeholder.unparsed("version",
                worldEdit == null ? "not installed" : worldEdit.getPluginMeta().getVersion())));

        line(sender, "Region queries", CompatDiagnostics.QUERIES.sum());
        line(sender, "Region reads", CompatDiagnostics.REGION_READS.sum());
        line(sender, "Region mutations", CompatDiagnostics.REGION_MUTATIONS.sum());
        line(sender, "Player wraps", CompatDiagnostics.WRAPS.sum());
        line(sender, "Custom flags registered", CompatDiagnostics.FLAG_REGISTRATIONS.sum());
        line(sender, "Session dispatches", CompatDiagnostics.SESSION_DISPATCHES.sum());
        line(sender, "Events fired", CompatDiagnostics.EVENTS_FIRED.sum());
        line(sender, "Flag values rejected", CompatDiagnostics.FLAG_PARSE_FAILURES.sum());

        final Map<String, String> parseErrors = CompatDiagnostics.flagParseErrors();
        if (!parseErrors.isEmpty()) {
            sender.sendMessage(Messages.format(
                "<yellow>Last rejection per flag<gray> — the owning plugin's own words:"));
            for (final Map.Entry<String, String> entry : parseErrors.entrySet()) {
                sender.sendMessage(Messages.format("<gray>  <white><flag><gray>: <reason>",
                    Placeholder.unparsed("flag", entry.getKey()),
                    Placeholder.unparsed("reason", entry.getValue())));
            }
        }

        final Map<String, Long> stubs = CompatDiagnostics.stubHits();
        if (stubs.isEmpty()) {
            sender.sendMessage(Messages.format("<gray>No unimplemented API members have been called."));
            return;
        }
        sender.sendMessage(Messages.format(
            "<yellow>Unimplemented members called<gray> — plugins relying on these may misbehave:"));
        for (final Map.Entry<String, Long> entry : stubs.entrySet()) {
            sender.sendMessage(Messages.format("<gray>  <white><member><gray> × <count>",
                Placeholder.unparsed("member", entry.getKey()),
                Placeholder.unparsed("count", Long.toString(entry.getValue()))));
        }
    }

    private static void line(final CommandSender sender, final String label, final long count) {
        sender.sendMessage(Messages.format("<gray><label>: <white><count>",
            Placeholder.unparsed("label", label),
            Placeholder.unparsed("count", Long.toString(count))));
    }
}

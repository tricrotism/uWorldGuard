package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.SettingReader;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;

import java.util.ArrayList;
import java.util.List;

/**
 * Tells staff who may reload which settings and region values are unclear, and what is used instead.
 */
@NullMarked
public final class SettingNotice implements Listener {

    private static final String MAY_RELOAD = "uworldguard.reload";
    private static final long AFTER_JOIN_TICKS = 40;
    private static final int MOST_LINES = 5;

    private final Plugin plugin;
    private final RegionContainerImpl container;

    private SettingNotice(final Plugin plugin, final RegionContainerImpl container) {
        this.plugin = plugin;
        this.container = container;
    }

    public static void register(final Plugin plugin, final RegionContainerImpl container) {
        plugin.getServer().getPluginManager().registerEvents(new SettingNotice(plugin, container), plugin);
    }

    @EventHandler
    public void onJoin(final PlayerJoinEvent event) {
        if (unclear(container).isEmpty()) {
            return;
        }
        final Player player = event.getPlayer();
        player.getScheduler().runDelayed(plugin, _ -> {
            if (player.hasPermission(MAY_RELOAD)) {
                tell(player, container);
            }
        }, null, AFTER_JOIN_TICKS);
    }

    private static List<String> unclear(final RegionContainerImpl container) {
        final List<String> unclear = new ArrayList<>(SettingReader.allUnclear());
        unclear.addAll(container.regionNotes());
        return unclear;
    }

    public static void tell(final CommandSender sender, final RegionContainerImpl container) {
        final List<String> unclear = unclear(container);
        for (int i = 0; i < Math.min(unclear.size(), MOST_LINES); i++) {
            sender.sendMessage(MiniMessage.miniMessage().deserialize("<yellow>Unclear in <note>.",
                Placeholder.unparsed("note", unclear.get(i))));
        }
        if (unclear.size() > MOST_LINES) {
            sender.sendMessage(MiniMessage.miniMessage().deserialize("<yellow><count> more are in the console.",
                Placeholder.unparsed("count", Integer.toString(unclear.size() - MOST_LINES))));
        }
    }
}

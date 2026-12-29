package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionContainerImpl.LockedWorld;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tells staff in game which worlds are locked, why and what to do, and when they are open again. Only
 * those who may run {@code /uwg reload}, since the reason names files of the server.
 */
@NullMarked
public final class LockNotice implements Listener {

    private static final String MAY_RELOAD = "uworldguard.reload";
    /**
     * Joins the worlds that lock or open at about the same time into one message.
     */
    private static final long GATHER_TICKS = 20;
    private static final long AFTER_JOIN_TICKS = 40;
    private static final int MOST_LINES = 5;

    private final Plugin plugin;
    private final RegionContainerImpl container;
    private final AtomicBoolean gathering = new AtomicBoolean();
    /**
     * Only touched on the global thread.
     */
    private List<LockedWorld> told;

    /**
     * @param container the worlds locked in it already are only told on join, as nobody is online yet
     */
    public LockNotice(final Plugin plugin, final RegionContainerImpl container) {
        this.plugin = plugin;
        this.container = container;
        this.told = container.lockedWorlds();
    }

    /**
     * To be called whenever a world may have been locked or opened, on any thread.
     */
    public void changed() {
        if (plugin.isEnabled() && gathering.compareAndSet(false, true)) {
            plugin.getServer().getGlobalRegionScheduler().runDelayed(plugin, _ -> tellEverybody(), GATHER_TICKS);
        }
    }

    private void tellEverybody() {
        gathering.set(false);
        final List<LockedWorld> locked = container.lockedWorlds();
        final List<String> opened = new ArrayList<>();
        for (final LockedWorld before : told) {
            if (container.isOpen(before.name())) {
                opened.add(before.name());
            }
        }
        final List<LockedWorld> news = new ArrayList<>(locked);
        news.removeIf(world -> told.stream().anyMatch(world::isNoNewsAfter));
        told = locked;
        if (news.isEmpty() && opened.isEmpty()) {
            return;
        }
        for (final Player player : plugin.getServer().getOnlinePlayers()) {
            player.getScheduler().run(plugin, _ -> {
                if (player.hasPermission(MAY_RELOAD)) {
                    tell(player, news);
                    if (!opened.isEmpty()) {
                        player.sendMessage(MiniMessage.miniMessage().deserialize(
                            "<green>The regions of <aqua><worlds></aqua> are loaded, everything there works again.",
                            Placeholder.unparsed("worlds", String.join(", ", opened))));
                    }
                }
            }, null);
        }
    }

    @EventHandler
    public void onJoin(final PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        if (container.lockedWorlds().isEmpty()) {
            return;
        }
        player.getScheduler().runDelayed(plugin, _ -> {
            if (player.hasPermission(MAY_RELOAD)) {
                tell(player, container.lockedWorlds());
            }
        }, null, AFTER_JOIN_TICKS);
    }

    /**
     * One message for the worlds that share a reason and a remedy, as all do while the database is down.
     */
    private static void tell(final Player player, final List<LockedWorld> locked) {
        final Map<LockedWorld, List<String>> namesByProblem = new LinkedHashMap<>();
        for (final LockedWorld world : locked) {
            namesByProblem.computeIfAbsent(new LockedWorld("", world.reason(), world.remedy(), 0), _ -> new ArrayList<>())
                .add(world.name());
        }
        int lines = 0;
        for (final Map.Entry<LockedWorld, List<String>> entry : namesByProblem.entrySet()) {
            if (++lines > MOST_LINES) {
                player.sendMessage(MiniMessage.miniMessage().deserialize("<red>More worlds are locked. The console names them all."));
                return;
            }
            player.sendMessage(MiniMessage.miniMessage().deserialize(
                "<red>Locked: <aqua><worlds></aqua>. Nobody can build, open containers or fight there. <gray>Reason: <white><reason></white>. <remedy>",
                Placeholder.unparsed("worlds", String.join(", ", entry.getValue())),
                Placeholder.unparsed("reason", entry.getKey().reason()),
                Placeholder.unparsed("remedy", entry.getKey().remedy())));
        }
    }
}

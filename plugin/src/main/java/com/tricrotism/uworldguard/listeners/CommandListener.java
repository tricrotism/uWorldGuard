package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.config.EventGate;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.region.ApplicableRegionSet;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.text.MessageService;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.jspecify.annotations.NullMarked;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Enforces the blocked-cmds / allowed-cmds flags: which commands a player may run while standing in a
 * region. blocked-cmds is a deny-list unioned across the whole region stack, so any region that
 * blocks a command wins. allowed-cmds, when set, is exclusive — the highest-priority region that
 * defines it decides, and anything it does not name is refused.
 *
 * <p>Namespaced forms are matched too: {@code /minecraft:tp} and {@code /essentials:home} resolve to
 * {@code tp} and {@code home}, so a list cannot be sidestepped by qualifying the command. Both the
 * qualified and bare forms are tested, so listing either one works.
 *
 * <p>An entry may hold several words, as in WorldGuard. It matches a command that starts with those
 * whole words, so {@code warp pvp} blocks {@code /warp pvp} and {@code /warp pvp now} and leaves
 * {@code /warp pvpx} and {@code /warp} alone. The match ignores case and repeated spaces.
 */
@NullMarked
public final class CommandListener implements Listener {

    private final RegionQuery query;
    private final MessageService messages;

    public CommandListener(final RegionQuery query, final MessageService messages) {
        this.query = query;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCommand(final PlayerCommandPreprocessEvent event) {
        if (EventGate.disabled(event)) {
            return;
        }
        final Player player = event.getPlayer();
        final ApplicableRegionSet set = query.getApplicableRegions(player);
        final boolean hasBlocked = set.worldUses(Flags.BLOCKED_CMDS);
        final boolean hasAllowed = set.worldUses(Flags.ALLOWED_CMDS);
        if (!hasBlocked && !hasAllowed) {
            return;
        }
        if (Bypass.has(player)) {
            return;
        }

        final String qualified = normalise(event.getMessage());
        if (qualified.isEmpty()) {
            return;
        }
        final int space = qualified.indexOf(' ');
        final int colon = qualified.indexOf(':');
        final boolean namespaced = colon >= 0 && (space < 0 || colon < space) && colon + 1 < qualified.length();
        final String bare = namespaced ? qualified.substring(colon + 1) : qualified;
        final UUID uuid = player.getUniqueId();

        if (hasBlocked
            && (anyPrefix(qualified, prefix -> set.flagSetContains(Flags.BLOCKED_CMDS, prefix, uuid))
            || namespaced && anyPrefix(bare, prefix -> set.flagSetContains(Flags.BLOCKED_CMDS, prefix, uuid)))) {
            event.setCancelled(true);
            messages.sendRegionDeny(player, Flags.BLOCKED_CMDS, set);
            return;
        }

        if (hasAllowed) {
            final Set<String> allowed = set.queryValue(Flags.ALLOWED_CMDS, uuid);
            if (allowed != null && !anyPrefix(qualified, allowed::contains)
                && (!namespaced || !anyPrefix(bare, allowed::contains))) {
                event.setCancelled(true);
                messages.sendRegionDeny(player, Flags.BLOCKED_CMDS, set);
            }
        }
    }

    /**
     * A raw chat line as the lists store commands: {@code "/Warp  PvP "} to {@code "warp pvp"}.
     * Lower-cased to match the normalisation {@code StringSetFlag} applies to stored values, with
     * runs of spaces collapsed so extra spaces cannot slip past an entry.
     */
    static String normalise(final String message) {
        final String trimmed = (message.startsWith("/") ? message.substring(1) : message).trim()
            .toLowerCase(Locale.ROOT);
        return trimmed.indexOf("  ") < 0 ? trimmed : trimmed.replaceAll(" {2,}", " ");
    }

    /**
     * Whether {@code test} accepts any whole-word prefix of {@code line}, as WorldGuard matches
     * command lists: {@code "warp pvp"} matches {@code "warp pvp"} and {@code "warp pvp now"} but not
     * {@code "warp pvpx"}.
     *
     * @param line a line from {@link #normalise}
     * @param test the list lookup for one prefix
     * @return true when some prefix ending at a word boundary is accepted
     */
    static boolean anyPrefix(final String line, final Predicate<String> test) {
        int end = line.indexOf(' ');
        while (end >= 0) {
            if (test.test(line.substring(0, end))) {
                return true;
            }
            end = line.indexOf(' ', end + 1);
        }
        return test.test(line);
    }
}

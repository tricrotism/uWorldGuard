package com.tricrotism.uworldguard.service;

import com.tricrotism.uworldguard.packet.PacketHooks;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Disables player collision inside flagged regions using a native scoreboard team whose collision
 * rule is {@code NEVER}. Flips are collected and applied together once a tick on the global region
 * scheduler (the scoreboard is shared server-wide), so a crowd crossing at once costs each viewer one
 * change instead of one per player. While anyone is collision-disabled, a global task every
 * two seconds puts back entries other plugins moved into their own teams.
 *
 * <p>The team is resolved lazily on first use: {@code getScoreboardManager()} is null until the
 * server has finished starting, so it cannot be created at plugin enable.
 *
 * <p>Folia and its forks (Canvas) refuse to create teams on the main scoreboard. There the service
 * falls back to packets only: every viewer is sent the team through PacketEvents. The periodic pass
 * sends it to viewers who joined since, there and on per-player scoreboards. Without PacketEvents the
 * flag has no effect on those servers, and a warning says so once.
 */
@NullMarked
public final class CollisionService {

    private static final String TEAM_NAME = "uwg_nocollision";
    private static final long RESYNC_TICKS = 40L;

    private final Plugin plugin;
    /**
     * Player to the team entry added for them. Team entries are names, not UUIDs, so the name used
     * to add has to be the name used to remove — a player who changes name while inside the region
     * would otherwise leave a stale entry behind and stay uncollidable for the rest of the session.
     */
    private final ConcurrentHashMap<UUID, String> disabled = new ConcurrentHashMap<>();
    /**
     * Flips not applied yet, by team entry. Only a player's last flip in a tick counts.
     */
    private final ConcurrentHashMap<String, Boolean> pending = new ConcurrentHashMap<>();
    private final AtomicBoolean flushQueued = new AtomicBoolean();
    private final Set<String> inside = new LinkedHashSet<>();
    private volatile @Nullable Team team;
    /**
     * The {@link #resync} task, scheduled on the first add and cancelled once nobody is
     * collision-disabled. Written on the global region thread, and at disable.
     */
    private volatile @Nullable ScheduledTask resync;
    // set once when the main scoreboard refuses the team (Folia), after which only packets are sent
    private volatile boolean packetsOnly;

    public CollisionService(final Plugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Enable or disable collision for a player, queueing the team change only on a state flip.
     *
     * <p>Called on every block crossing, so the case where nobody on the server is in a no-collision
     * region exits before touching the set at all.
     */
    public void set(final Player player, final boolean collisionDisabled) {
        if (!collisionDisabled && disabled.isEmpty()) {
            return;
        }
        final UUID uuid = player.getUniqueId();
        if (collisionDisabled) {
            final String entry = player.getName();
            if (disabled.putIfAbsent(uuid, entry) == null) {
                queue(entry, true);
            }
            return;
        }
        final String entry = disabled.remove(uuid);
        if (entry != null) {
            queue(entry, false);
        }
    }

    private void queue(final String entry, final boolean collisionDisabled) {
        pending.put(entry, collisionDisabled);
        if (flushQueued.compareAndSet(false, true)) {
            Bukkit.getGlobalRegionScheduler().execute(plugin, this::flush);
        }
    }

    /**
     * Applies every flip since the last flush. Runs on the global region thread, where scoreboard
     * access is safe. A flip queued while this runs gets a flush of its own.
     */
    private void flush() {
        flushQueued.set(false);
        final List<String> entered = new ArrayList<>();
        final List<String> left = new ArrayList<>();
        for (final String entry : List.copyOf(pending.keySet())) {
            if (Boolean.TRUE.equals(pending.remove(entry))) {
                inside.add(entry);
                entered.add(entry);
            } else if (inside.remove(entry)) {
                left.add(entry);
            }
        }
        if (entered.isEmpty() && left.isEmpty()) {
            return;
        }
        if (!inside.isEmpty() && resync == null && plugin.isEnabled()) {
            resync = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, _ -> resync(),
                RESYNC_TICKS, RESYNC_TICKS);
        }
        publish(entered, left);
    }

    /**
     * The packet half rides the same hop. The server-side team lives on the main scoreboard, which
     * a player another plugin has put on a per-player scoreboard never sees — so their client keeps
     * pushing even though the server has stopped. When PacketEvents is available the team is sent
     * straight to those players; collision is predicted client-side, so both halves have to agree.
     */
    private void publish(final List<String> entered, final List<String> left) {
        final Team resolved = team();
        if (PacketHooks.ACTIVE) {
            PacketHooks.collision(entered, left, List.copyOf(inside), packetsOnly);
        }
        if (resolved == null) {
            return;
        }
        remove(resolved, left);
        add(resolved, entered);
    }

    /**
     * Removes the entries in one change, or one by one when the team has a colour, for the same
     * reason as {@link #add}.
     */
    private static void remove(final Team resolved, final Collection<String> entries) {
        // the server throws on a bulk removal that names anyone outside the team
        final List<String> members = new ArrayList<>(entries);
        members.removeIf(entry -> !resolved.hasEntry(entry));
        if (members.isEmpty()) {
            return;
        }
        if (resolved.hasColor()) {
            members.forEach(resolved::removeEntry);
        } else {
            resolved.removeEntries(members);
        }
    }

    /**
     * Adds the entries in one change. The bulk call does not refresh the locator bar, whose colour
     * follows the team's, so an entry whose team colour changes is added on its own.
     */
    private static void add(final Team resolved, final List<String> entries) {
        final Scoreboard scoreboard = resolved.getScoreboard();
        if (entries.isEmpty() || scoreboard == null) {
            return;
        }
        final boolean colored = resolved.hasColor();
        final List<String> together = new ArrayList<>(entries.size());
        for (final String entry : entries) {
            if (resolved.hasEntry(entry)) {
                continue;
            }
            final Team current = scoreboard.getEntryTeam(entry);
            if (colored || (current != null && current.hasColor())) {
                resolved.addEntry(entry);
            } else {
                together.add(entry);
            }
        }
        if (!together.isEmpty()) {
            resolved.addEntries(together);
        }
    }

    /**
     * Puts back team entries another plugin took. A player can be in one team per scoreboard, so a
     * nametag or tab plugin that puts a player in its own team on the main scoreboard silently drops
     * them from this one, and the flag stops working (issue #8). Runs on the global region thread
     * while anyone is collision-disabled, and cancels itself once nobody is.
     *
     * <p>Also brings viewers up to date who joined or changed scoreboard since the last change, so it
     * publishes even when no entry was taken.
     */
    private void resync() {
        if (inside.isEmpty()) {
            final ScheduledTask running = resync;
            resync = null;
            if (running != null) {
                running.cancel();
            }
            return;
        }
        final Team resolved = team();
        final List<String> taken = new ArrayList<>();
        if (resolved != null) {
            for (final String entry : inside) {
                if (!resolved.hasEntry(entry)) {
                    taken.add(entry);
                }
            }
        }
        publish(taken, List.of());
    }

    /**
     * Empties the team on disable. The main scoreboard outlives the plugin, so without this every
     * player who was inside a no-collision region stays in {@code uwg_nocollision}, still collision
     * free after uWorldGuard is gone, with nothing left to explain why.
     *
     * <p>The packet teams are withdrawn through each viewer's connection, since nothing can be
     * scheduled once the plugin is disabling.
     */
    public void shutdown() {
        final ScheduledTask running = resync;
        resync = null;
        if (running != null) {
            running.cancel();
        }
        if (PacketHooks.ACTIVE) {
            PacketHooks.clearCollision(List.copyOf(inside));
        }
        final Team resolved = team;
        if (resolved != null) {
            remove(resolved, resolved.getEntries());
        }
        disabled.clear();
        pending.clear();
        inside.clear();
    }

    /**
     * Resolves the team on first use, and empties whatever the last run left in it. The main
     * scoreboard is persisted in {@code scoreboard.dat}, so a crash — or any stop that never reaches
     * {@link #shutdown} — leaves that session's members in the team; without this drain they come back
     * collision-free at boot and stay that way, since nothing here would ever ask to remove them.
     */
    private @Nullable Team team() {
        Team resolved = team;
        if (resolved != null) {
            return resolved;
        }
        final ScoreboardManager manager = plugin.getServer().getScoreboardManager();
        if (manager == null) {
            return null;
        }
        if (packetsOnly) {
            return null;
        }
        final Scoreboard scoreboard = manager.getMainScoreboard();
        try {
            resolved = scoreboard.getTeam(TEAM_NAME);
            if (resolved == null) {
                resolved = scoreboard.registerNewTeam(TEAM_NAME);
            } else {
                remove(resolved, resolved.getEntries());
            }
            resolved.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
        } catch (final UnsupportedOperationException e) {
            // Folia and its forks refuse every change to the main scoreboard
            packetsOnly = true;
            plugin.getLogger().warning(PacketHooks.ACTIVE
                ? "This server does not allow main scoreboard teams, so disable-collision is sent to"
                    + " clients as packets only."
                : "This server does not allow main scoreboard teams and PacketEvents is not active, so"
                    + " disable-collision has no effect.");
            return null;
        }
        team = resolved;
        return resolved;
    }
}

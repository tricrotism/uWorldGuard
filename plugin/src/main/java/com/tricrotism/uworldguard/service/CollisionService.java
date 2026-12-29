package com.tricrotism.uworldguard.service;

import com.tricrotism.uworldguard.integration.TabNametags;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
 *
 * <p>A player whose nametag the TAB plugin draws is never put in our team. {@link TabNametags} has TAB
 * change the team it already gave them. Who draws a player can change at any time, so the periodic
 * pass asks again. {@link #syncUnpushable} tells the server about these players without telling the clients.
 */
@NullMarked
public final class CollisionService {

    private static final String TEAM_NAME = "uwg_nocollision";
    private static final String UNPUSHABLE_NAME = "uwg_nopush";
    private static final long RESYNC_TICKS = 40L;
    private static final long REDRAW_TICKS = 20L;
    private static final int TAB_PATIENCE = 3;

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
    /**
     * Players held by our own team. This and the collections below belong to the global region thread.
     */
    private final Set<String> inside = new LinkedHashSet<>();
    /**
     * Players TAB holds for us, and how many passes TAB has not known them for.
     */
    private final Map<String, Integer> drawnByTab = new LinkedHashMap<>();
    /**
     * Players who left our team and may need TAB to send theirs again.
     */
    private final Set<String> redraws = new LinkedHashSet<>();
    private boolean redrawQueued;
    private boolean unpushableReady;
    private int tabStarts;
    private final TabNametags tab;
    private volatile boolean reroute;
    private volatile @Nullable Team team;
    /**
     * The {@link #resync} task, scheduled on the first add and cancelled once nobody is
     * collision-disabled. Written on the global region thread, and at disable.
     */
    private volatile @Nullable ScheduledTask resync;
    // set once when the main scoreboard refuses the team (Folia), after which only packets are sent
    private volatile boolean packetsOnly;
    /**
     * Nobody's collision is turned off then, rather than some players' only.
     */
    private volatile boolean startFailed;

    public CollisionService(final Plugin plugin) {
        this.plugin = plugin;
        this.tab = new TabNametags(plugin, this::tabChanged);
    }

    /**
     * Enable or disable collision for a player, queueing the team change only on a state flip.
     *
     * <p>Called on every block crossing, so the case where nobody on the server is in a no-collision
     * region exits before touching the set at all.
     */
    public void set(final Player player, final boolean collisionDisabled) {
        if (!collisionDisabled && disabled.isEmpty() || startFailed) {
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
        queueFlush();
    }

    /**
     * Follows the TAB plugin, whether it is enabled already or comes later, and has the first tick clear
     * what a crash left behind. The scoreboard is not there yet when the plugin is enabled.
     */
    public void start() {
        startFailed = true;
        tab.start();
        Bukkit.getGlobalRegionScheduler().execute(plugin, this::clearLeftovers);
        startFailed = false;
    }

    /**
     * The main scoreboard is saved, so after a crash both teams come back with that session's members,
     * who would push nothing anywhere until somebody enters a region. The hidden team goes as a whole
     * and unhidden, so a client that was told about it is told that it is gone.
     *
     * <p>Folia and its forks never had either team, and refuse to change one that came with a world
     * from Paper.
     */
    private void clearLeftovers() {
        final ScoreboardManager manager = plugin.getServer().getScoreboardManager();
        if (manager == null) {
            return;
        }
        final Scoreboard scoreboard = manager.getMainScoreboard();
        final Team unpushable = unpushableReady ? null : scoreboard.getTeam(UNPUSHABLE_NAME);
        if (unpushable != null) {
            try {
                unpushable.unregister();
            } catch (final UnsupportedOperationException e) {
                refused();
            }
        }
        if (scoreboard.getTeam(TEAM_NAME) != null) {
            team();
        }
    }

    /**
     * TAB was enabled, disabled or reloaded, or loaded a player. Called on any thread.
     */
    private void tabChanged() {
        if (disabled.isEmpty() || !plugin.isEnabled()) {
            return;
        }
        reroute = true;
        queueFlush();
    }

    private void queueFlush() {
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
        final Changes changes = new Changes();
        for (final String entry : List.copyOf(pending.keySet())) {
            if (Boolean.TRUE.equals(pending.remove(entry))) {
                switch (tab.hold(entry)) {
                    case DRAWN, LOADING -> changes.handToTab(entry);
                    case HIDDEN, NONE -> changes.take(entry);
                }
            } else if (inside.contains(entry) || drawnByTab.containsKey(entry)) {
                tab.release(entry);
                drawnByTab.remove(entry);
                changes.letGo(entry);
            }
        }
        if (reroute) {
            reroute = false;
            reroute(changes, false);
        }
        if (!idle() && resync == null && plugin.isEnabled()) {
            resync = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, _ -> resync(),
                RESYNC_TICKS, RESYNC_TICKS);
        }
        if (!changes.entered.isEmpty() || !changes.left.isEmpty()) {
            publish(new ArrayList<>(changes.entered), new ArrayList<>(changes.left));
        }
        syncUnpushable();
        queueRedraw();
    }

    /**
     * Keeps the players TAB draws in a team of their own on the main scoreboard, for the server alone.
     * TAB's teams exist only on the clients, while the server asks its own scoreboard whether a player
     * pushes and is pushed by mobs, minecarts and boats. {@link PacketHooks#hideTeam} keeps this team
     * from every client, so it can neither take a nametag nor disconnect anyone, whatever TAB does.
     *
     * <p>A player who is in another plugin's team on the main scoreboard stays there. Taking them out
     * would be sent to the clients.
     */
    private void syncUnpushable() {
        final ScoreboardManager manager = plugin.getServer().getScoreboardManager();
        if (packetsOnly || manager == null || (drawnByTab.isEmpty() && !unpushableReady)) {
            return;
        }
        final Scoreboard scoreboard = manager.getMainScoreboard();
        final Team unpushable = unpushable(scoreboard);
        if (unpushable == null) {
            return;
        }
        final List<String> gone = new ArrayList<>(unpushable.getEntries());
        gone.removeIf(drawnByTab::containsKey);
        remove(unpushable, gone);
        final List<String> missing = new ArrayList<>();
        for (final String entry : drawnByTab.keySet()) {
            if (scoreboard.getEntryTeam(entry) == null) {
                missing.add(entry);
            }
        }
        if (!missing.isEmpty()) {
            unpushable.addEntries(missing);
        }
    }

    /**
     * Makes a new, hidden team on first use. Null where the server refuses teams or the team could not be
     * kept from the clients.
     */
    private @Nullable Team unpushable(final Scoreboard scoreboard) {
        Team unpushable = scoreboard.getTeam(UNPUSHABLE_NAME);
        if (unpushableReady && unpushable != null) {
            return unpushable;
        }
        if (!PacketHooks.hideTeam(UNPUSHABLE_NAME)) {
            return null;
        }
        try {
            if (unpushable != null) {
                unpushable.unregister();
            }
            unpushable = scoreboard.registerNewTeam(UNPUSHABLE_NAME);
            unpushable.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
        } catch (final UnsupportedOperationException e) {
            refused();
            return null;
        }
        unpushableReady = true;
        return unpushable;
    }

    private boolean idle() {
        return inside.isEmpty() && drawnByTab.isEmpty();
    }

    /**
     * What one pass changes about our own team. The last change to a player counts.
     */
    private final class Changes {
        private final Set<String> entered = new LinkedHashSet<>();
        private final Set<String> left = new LinkedHashSet<>();

        void take(final String entry) {
            drawnByTab.remove(entry);
            inside.add(entry);
            left.remove(entry);
            entered.add(entry);
        }

        void handToTab(final String entry) {
            drawnByTab.put(entry, 0);
            letGo(entry);
        }

        void letGo(final String entry) {
            if (inside.remove(entry)) {
                entered.remove(entry);
                left.add(entry);
                redraws.add(entry);
            }
        }
    }

    /**
     * Asks TAB again for everyone inside, which sets the rule a reload dropped, and moves the players
     * TAB started or stopped drawing. A player TAB does not know for {@link #TAB_PATIENCE} passes gets
     * our team: a TAB that could not read its config keeps its nametag manager and loads nobody.
     *
     * <p>TAB may have taken a player out of our team on the clients and dropped them again since the
     * last pass. So after a restart of TAB, and while its nametags are on for others, our team is
     * published again, which sends nothing to a client that still has them in it.
     */
    private void reroute(final Changes changes, final boolean pass) {
        final int starts = tab.starts();
        final boolean restarted = starts != tabStarts;
        tabStarts = starts;
        for (final String entry : List.copyOf(inside)) {
            final TabNametags.Answer answer = tab.hold(entry);
            if (answer == TabNametags.Answer.DRAWN) {
                changes.handToTab(entry);
            } else if (restarted || (packetsOnly && answer != TabNametags.Answer.NONE)) {
                changes.entered.add(entry);
            }
        }
        for (final Map.Entry<String, Integer> drawn : List.copyOf(drawnByTab.entrySet())) {
            final String entry = drawn.getKey();
            switch (tab.hold(entry)) {
                case DRAWN -> drawnByTab.put(entry, 0);
                case LOADING -> {
                    final int waited = drawn.getValue() + (pass ? 1 : 0);
                    if (waited > TAB_PATIENCE) {
                        changes.take(entry);
                    } else {
                        drawnByTab.put(entry, waited);
                    }
                }
                case HIDDEN, NONE -> changes.take(entry);
            }
        }
    }

    /**
     * Has TAB send the teams of players who were in ours once more. A client that got our team after
     * TAB's has lost the nametag, and TAB does not know. The wait lets our packets, which go through
     * each viewer's own thread, arrive first. TAB does nothing for a player it has no team for.
     */
    private void queueRedraw() {
        if (redraws.isEmpty()) {
            return;
        }
        final List<String> entries = List.copyOf(redraws);
        if (!tab.active() || !plugin.isEnabled()) {
            redraws.clear();
            return;
        }
        if (redrawQueued) {
            return;
        }
        redrawQueued = true;
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, _ -> {
            redrawQueued = false;
            for (final String entry : entries) {
                redraws.remove(entry);
                if (!inside.contains(entry)) {
                    tab.redraw(entry);
                }
            }
            queueRedraw();
        }, REDRAW_TICKS);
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
     * publishes even when no entry was taken. While TAB holds everyone there is no team of ours to
     * publish, only TAB to ask again.
     */
    private void resync() {
        if (idle()) {
            final ScheduledTask running = resync;
            resync = null;
            if (running != null) {
                running.cancel();
            }
            return;
        }
        final Changes changes = new Changes();
        reroute(changes, true);
        queueRedraw();
        if (inside.isEmpty() && changes.left.isEmpty()) {
            syncUnpushable();
            return;
        }
        final Team resolved = team();
        if (resolved != null) {
            for (final String entry : inside) {
                if (!resolved.hasEntry(entry)) {
                    changes.entered.add(entry);
                }
            }
        }
        publish(new ArrayList<>(changes.entered), new ArrayList<>(changes.left));
        syncUnpushable();
    }

    /**
     * Empties the team on disable. The main scoreboard outlives the plugin, so without this every
     * player who was inside a no-collision region stays in {@code uwg_nocollision}, still collision
     * free after uWorldGuard is gone, with nothing left to explain why.
     *
     * <p>The packet teams are withdrawn through each viewer's connection, since nothing can be
     * scheduled once the plugin is disabling. TAB gets its players back the same way, on its own thread.
     *
     * <p>The hidden team is removed as a whole. A client may still be told of that once nothing hides it,
     * and ignores the removal of a team it does not know.
     */
    public void shutdown() {
        final ScheduledTask running = resync;
        resync = null;
        if (running != null) {
            running.cancel();
        }
        drawnByTab.keySet().forEach(tab::release);
        inside.forEach(tab::release);
        redraws.addAll(inside);
        redraws.forEach(tab::redraw);
        tab.stop();
        if (unpushableReady) {
            unpushableReady = false;
            final Team unpushable = Bukkit.getScoreboardManager().getMainScoreboard().getTeam(UNPUSHABLE_NAME);
            if (unpushable != null) {
                unpushable.unregister();
            }
        }
        drawnByTab.clear();
        redraws.clear();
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
            refused();
            return null;
        }
        team = resolved;
        return resolved;
    }

    /**
     * Folia and its forks refuse every change to the main scoreboard.
     */
    private void refused() {
        packetsOnly = true;
        plugin.getLogger().warning(PacketHooks.ACTIVE
            ? "This server does not allow main scoreboard teams, so disable-collision is sent to"
                + " clients as packets only."
            : "This server does not allow main scoreboard teams and PacketEvents is not active, so"
                + " disable-collision has no effect.");
    }
}

package com.tricrotism.uworldguard.shared;

import com.tricrotism.uworldguard.region.GlobalProtectedRegion;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.shared.SharedTable.Row;
import com.tricrotism.uworldguard.shared.SharedTable.State;
import com.tricrotism.uworldguard.storage.RegionSerializer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Keeps this server's copy of the shared regions in step with the table. A shared region is an ordinary
 * region in its world's manager, so protection never asks here, and it is saved with the others, so it
 * still protects at a start without the database.
 *
 * <p>An edit is found by comparing a region with its text as it was last exchanged. The manager's own
 * mark cannot answer that, since an edit made directly on a region's members never sets it.
 *
 * <p>Every method but {@link #isAnswering} and {@link #isShared} may block on the database, and one runs
 * at a time.
 */
@NullMarked
public final class SharedSync {

    /**
     * How long after its last answer the database still counts as there. A cycle that hangs has not
     * failed yet, and an edit made meanwhile might never reach the others.
     */
    private static final long ANSWER_LASTS_NANOS = TimeUnit.SECONDS.toNanos(8);
    /**
     * What follows a region's shape in its text, at the indent only the region itself has it at.
     */
    private static final String AFTER_SHAPE = "\n    priority: ";

    /**
     * One region as it was last exchanged.
     *
     * @param lostParent a parent the others have and this server does not
     */
    private record Exchanged(long origin, long revision, String text, @Nullable String lostParent) {}

    /**
     * What has been exchanged for one loaded world. A world that is loaded again gets a new one.
     */
    private record Synced(RegionManager manager, Map<String, Exchanged> regions) {}

    public enum Outcome {DONE, NOT_ANSWERING, NOT_FOUND, IS_GLOBAL, ALREADY, TAKEN, PARENT_NOT_SHARED, HAS_SHARED_CHILD, NOT_SHARED}

    private final SharedTable table;
    private final SharedNames names;
    private final Consumer<String> log;
    private final RegionSerializer serializer = new RegionSerializer();
    /**
     * The last row of each region, by world and id.
     */
    private final Map<String, Map<String, Row>> rows = new HashMap<>();
    private final Map<String, Synced> worlds = new HashMap<>();
    /**
     * Shared regions this server has another region in the place of, by world.
     */
    private final Map<String, Set<String>> inTheWay = new TreeMap<>();
    /**
     * Children whose parent is not on every server, by world, so each is named once.
     */
    private final Map<String, Set<String>> apart = new HashMap<>();
    /**
     * Rows this version cannot read, so each is named once.
     */
    private final Set<Row> unreadable = new HashSet<>();
    /**
     * What this server began to share without hearing whether it was stored, by world and id. If it was,
     * the region here is the shared one and not another of the same name.
     */
    private final Map<String, String> unanswered = new HashMap<>();
    private long seen;
    private volatile boolean connected;
    private volatile long lastAnswer;

    public SharedSync(final SharedTable table, final SharedNames names, final Consumer<String> log) {
        this.table = table;
        this.names = names;
        this.log = log;
    }

    /**
     * Whether an edit made now would reach the other servers. Safe on any thread.
     */
    public boolean isAnswering() {
        return connected && System.nanoTime() - lastAnswer < ANSWER_LASTS_NANOS;
    }

    /**
     * Safe on any thread, also while the database is down.
     */
    public boolean isShared(final String world, final String id) {
        return names.contains(world, lower(id));
    }

    /**
     * Sends this server's edits, then takes in those of the others. Sending first makes the last of two
     * edits to the same region win. After an outage it is the other way round: what was stored meanwhile
     * is newer than an edit another plugin made here without the database.
     *
     * @param open the loaded worlds whose regions are loaded too, by name
     */
    public synchronized void exchange(final Map<String, RegionManager> open) throws Exception {
        final boolean back = !connected;
        try {
            if (!back) {
                send();
            }
            for (final Row row : table.since(back ? 0 : seen)) {
                remember(row);
                seen = Math.max(seen, row.revision());
            }
            follow(open);
            for (final Map.Entry<String, Synced> world : worlds.entrySet()) {
                takeIn(world.getKey(), world.getValue(), back);
            }
            unanswered.clear();
            if (back) {
                send();
            }
            lastAnswer = System.nanoTime();
            connected = true;
        } catch (final Exception e) {
            connected = false;
            throw e;
        } finally {
            names.save();
        }
    }

    /**
     * Sends what is still to be sent, for a server that is stopping.
     */
    public synchronized void sendLast() throws Exception {
        if (connected) {
            send();
        }
    }

    /**
     * A world that is gone or was loaded again has had its last edits sent by {@link #send}, since its old
     * manager was still followed then.
     */
    private void follow(final Map<String, RegionManager> open) {
        worlds.entrySet().removeIf(world -> open.get(world.getKey()) != world.getValue().manager());
        open.forEach((name, manager) -> worlds.computeIfAbsent(name, _ -> new Synced(manager, new HashMap<>())));
    }

    /**
     * An edit of a region somebody has stopped sharing meanwhile is not written. It stays here, and the
     * fetch that follows brings the news.
     */
    private void send() throws Exception {
        for (final Map.Entry<String, Synced> entry : worlds.entrySet()) {
            final String world = entry.getKey();
            final RegionManager manager = entry.getValue().manager();
            for (final Iterator<Map.Entry<String, Exchanged>> i = entry.getValue().regions().entrySet().iterator(); i.hasNext(); ) {
                final Map.Entry<String, Exchanged> shared = i.next();
                final String id = shared.getKey();
                final Exchanged last = shared.getValue();
                final ProtectedRegion region = manager.getRegion(id);
                if (region == null) {
                    final long revision = table.write(world, id, last.origin(), State.REMOVED, null, "");
                    if (revision >= 0) {
                        remember(new Row(world, id, last.origin(), revision, State.REMOVED, null, ""));
                        names.remove(world, id);
                        i.remove();
                    }
                    continue;
                }
                final String text = serializer.toYaml(region);
                if (text.equals(last.text())) {
                    continue;
                }
                final String parent = region.getParent() == null ? last.lostParent() : lower(region.getParent().getId());
                final long revision = table.write(world, id, last.origin(), State.SHARED, parent, text);
                if (revision >= 0) {
                    remember(new Row(world, id, last.origin(), revision, State.SHARED, parent, text));
                    shared.setValue(new Exchanged(last.origin(), revision, text, region.getParent() == null ? parent : null));
                }
            }
        }
    }

    private void remember(final Row row) {
        rows.computeIfAbsent(row.world(), _ -> new HashMap<>()).put(row.id(), row);
    }

    private void takeIn(final String world, final Synced synced, final boolean back) {
        final Map<String, Row> known = rows.getOrDefault(world, Map.of());
        final Set<String> blocked = new HashSet<>();
        final Set<String> begun = new HashSet<>();
        for (final Row row : List.copyOf(known.values())) {
            takeIn(row, known, synced, begun, blocked, back);
        }
        link(known, synced);
        final Set<String> before = inTheWay.getOrDefault(world, Set.of());
        for (final String id : blocked) {
            if (!before.contains(id)) {
                log.accept("Region '" + id + "' in world '" + world + "' is shared by another server, but this server has a"
                    + " region of its own with that name, which stays. To replace it with the shared one, run"
                    + " /uwg shared take " + id + " -w " + world + ". To keep both, give yours another name.");
            }
        }
        if (blocked.isEmpty()) {
            inTheWay.remove(world);
        } else {
            inTheWay.put(world, blocked);
        }
        nameThoseApart(world, synced);
    }

    private void takeIn(
        final Row row, final Map<String, Row> known, final Synced synced, final Set<String> begun, final Set<String> blocked,
        final boolean back
    ) {
        if (!begun.add(row.id())) {
            return;
        }
        final Exchanged last = synced.regions().get(row.id());
        if (last != null && last.revision() >= row.revision()) {
            return;
        }
        if (row.state() == State.SHARED) {
            final Row parent = row.parent() == null ? null : known.get(row.parent());
            if (parent != null) {
                takeIn(parent, known, synced, begun, blocked, back);
            }
            place(row, last, synced, blocked, back);
            return;
        }
        final boolean same = names.isFrom(row.world(), row.id(), row.origin());
        names.remove(row.world(), row.id());
        synced.regions().remove(row.id());
        if (same && row.state() == State.REMOVED) {
            removeWithoutEcho(row.id(), synced);
        }
    }

    /**
     * Brings the region in the world to what the row says. The text it then has is noted before, so an
     * edit made meanwhile differs from it and is sent.
     */
    private void place(
        final Row row, final @Nullable Exchanged last, final Synced synced, final Set<String> blocked, final boolean back
    ) {
        final RegionManager manager = synced.manager();
        final ProtectedRegion present = manager.getRegion(row.id());
        if (present != null && last == null && row.data().equals(unanswered.get(row.world() + '/' + row.id()))) {
            synced.regions().put(row.id(), new Exchanged(row.origin(), row.revision(), row.data(), null));
            names.add(row.world(), row.id(), row.origin());
            return;
        }
        final String here = present == null ? null : serializer.toYaml(present);
        if (present != null && !row.data().equals(here) && !names.isFrom(row.world(), row.id(), row.origin())) {
            names.remove(row.world(), row.id());
            synced.regions().remove(row.id());
            blocked.add(row.id());
            return;
        }
        final boolean edited = last != null && last.origin() == row.origin() && !last.text().equals(here);
        if (edited && !back) {
            return;
        }
        final ProtectedRegion wanted;
        try {
            wanted = serializer.readSingle(row.data(), row.id(), row.parent());
        } catch (final InvalidConfigurationException | RuntimeException e) {
            if (unreadable.add(row)) {
                log.accept("The shared region '" + row.id() + "' in world '" + row.world() + "' cannot be read, so this server"
                    + " keeps what it had: " + e.getMessage() + ". Do all servers run the same version of uWorldGuard?");
            }
            return;
        }
        if (edited && !row.data().equals(here)) {
            log.accept("Region '" + row.id() + "' in world '" + row.world() + "' was edited here while the database did not"
                + " answer, and on another server too. The other server's version counts.");
        }
        final ProtectedRegion parent = parentOf(row, present, synced);
        if (parent != null) {
            try {
                wanted.setParent(parent);
            } catch (final IllegalArgumentException _) {
                wanted.setParent(null);
            }
        }
        final String text = serializer.toYaml(wanted);
        final String lostParent = wanted.getParent() == null ? row.parent() : null;
        names.add(row.world(), row.id(), row.origin());
        synced.regions().put(row.id(), new Exchanged(row.origin(), row.revision(), text, lostParent));
        try {
            if (here != null && shapeOf(here).equals(shapeOf(text))) {
                RegionUpdate.apply(manager, present, wanted);
                wanted.setParent(null);
            } else {
                manager.addRegion(wanted);
            }
        } catch (final IllegalArgumentException _) {
            wanted.setParent(null);
            synced.regions().put(row.id(), new Exchanged(row.origin(), row.revision(), serializer.toYaml(wanted), row.parent()));
            manager.addRegion(wanted);
        }
    }

    /**
     * A parent only this server has, such as one another plugin set, stays as long as the row names it.
     */
    private static @Nullable ProtectedRegion parentOf(final Row row, final @Nullable ProtectedRegion present, final Synced synced) {
        if (row.parent() == null) {
            return null;
        }
        if (synced.regions().containsKey(row.parent())) {
            return synced.manager().getRegion(row.parent());
        }
        final ProtectedRegion own = present == null ? null : present.getParent();
        return own != null && lower(own.getId()).equals(row.parent()) ? own : null;
    }

    private static String shapeOf(final String text) {
        final int end = text.indexOf(AFTER_SHAPE);
        return end < 0 ? text : text.substring(0, end);
    }

    /**
     * Gives every region the parent the rows say, once this server has it. Two servers can each make the
     * other's region a parent at the same moment, which closes a circle. All of them have to break it at
     * the same place, so the links count in the order they were written and one that closes a circle is
     * left out. A parent that is not shared is left alone.
     */
    private void link(final Map<String, Row> known, final Synced synced) {
        final List<Row> children = new ArrayList<>();
        for (final Row row : known.values()) {
            final Row parent = row.state() == State.SHARED && row.parent() != null ? known.get(row.parent()) : null;
            if (parent != null && parent.state() == State.SHARED) {
                children.add(row);
            }
        }
        if (children.isEmpty()) {
            return;
        }
        children.sort(Comparator.comparingLong(Row::revision));
        final Map<String, String> links = new HashMap<>();
        for (final Row row : children) {
            String up = row.parent();
            while (up != null && !up.equals(row.id())) {
                up = links.get(up);
            }
            if (up == null) {
                links.put(row.id(), row.parent());
            }
        }
        children.removeIf(row -> links.containsKey(row.id()) && !synced.regions().containsKey(row.parent()));
        for (final Row row : children) {
            link(row, links.get(row.id()), true, synced);
        }
        for (final Row row : children) {
            link(row, links.get(row.id()), false, synced);
        }
    }

    /**
     * @param clearing whether to only take away a parent that is wrong, which has to happen everywhere
     *                 before any is set
     */
    private void link(final Row row, final @Nullable String wanted, final boolean clearing, final Synced synced) {
        final Exchanged last = synced.regions().get(row.id());
        final ProtectedRegion child = synced.manager().getRegion(row.id());
        if (last == null || last.revision() != row.revision() || child == null) {
            return;
        }
        final ProtectedRegion parent = wanted == null ? null : synced.manager().getRegion(wanted);
        final ProtectedRegion present = child.getParent();
        if (present == parent || clearing && present == null || !serializer.toYaml(child).equals(last.text())) {
            return;
        }
        try {
            child.setParent(clearing ? null : parent);
        } catch (final IllegalArgumentException _) {
            return;
        }
        synced.regions().put(row.id(), new Exchanged(last.origin(), last.revision(), serializer.toYaml(child),
            child.getParent() == null ? row.parent() : null));
    }

    /**
     * A child without its parent has none of the parent's flags, owners and members, so an admin has to
     * hear of it.
     */
    private void nameThoseApart(final String world, final Synced synced) {
        final Set<String> now = new HashSet<>();
        final Set<String> before = apart.getOrDefault(world, Set.of());
        for (final Map.Entry<String, Exchanged> entry : synced.regions().entrySet()) {
            final String id = entry.getKey();
            final String lost = entry.getValue().lostParent();
            final ProtectedRegion region = synced.manager().getRegion(id);
            final ProtectedRegion parent = region == null ? null : region.getParent();
            if (lost != null) {
                now.add(id);
                if (!before.contains(id)) {
                    log.accept("The shared region '" + id + "' in world '" + world + "' has the parent '" + lost + "' on the other"
                        + " servers, but not here, so it has none of that region's flags, owners and members on this server."
                        + " Look at /uwg shared.");
                }
            } else if (parent != null && !synced.regions().containsKey(lower(parent.getId()))) {
                now.add(id);
                if (!before.contains(id)) {
                    log.accept("The shared region '" + id + "' in world '" + world + "' has the parent '" + parent.getId()
                        + "', which is not shared, so the other servers have it without that region's flags, owners and"
                        + " members. Run /uwg share " + parent.getId() + " -w " + world + ".");
                }
            }
        }
        apart.put(world, now);
    }

    /**
     * Removes a region another server removed. Its children lose their parent here as they did there,
     * which is not an edit of this server.
     */
    private void removeWithoutEcho(final String id, final Synced synced) {
        final ProtectedRegion gone = synced.manager().getRegion(id);
        if (gone == null || gone instanceof GlobalProtectedRegion) {
            return;
        }
        final List<String> children = new ArrayList<>();
        for (final Map.Entry<String, Exchanged> entry : synced.regions().entrySet()) {
            final ProtectedRegion child = synced.manager().getRegion(entry.getKey());
            if (child != null && child.getParent() == gone && serializer.toYaml(child).equals(entry.getValue().text())) {
                children.add(entry.getKey());
            }
        }
        synced.manager().removeRegion(id);
        for (final String child : children) {
            final ProtectedRegion orphan = synced.manager().getRegion(child);
            if (orphan != null) {
                synced.regions().computeIfPresent(child,
                    (_, last) -> new Exchanged(last.origin(), last.revision(), serializer.toYaml(orphan), null));
            }
        }
    }

    /**
     * Starts sharing a region of this server.
     */
    public synchronized Outcome share(final String world, final String typed) throws Exception {
        final String id = lower(typed);
        final Synced synced = worlds.get(world);
        if (!isAnswering() || synced == null) {
            return Outcome.NOT_ANSWERING;
        }
        final ProtectedRegion region = synced.manager().getRegion(id);
        if (region == null) {
            return Outcome.NOT_FOUND;
        }
        if (region instanceof GlobalProtectedRegion) {
            return Outcome.IS_GLOBAL;
        }
        if (synced.regions().containsKey(id)) {
            return Outcome.ALREADY;
        }
        final ProtectedRegion parent = region.getParent();
        if (parent != null && !synced.regions().containsKey(lower(parent.getId()))) {
            return Outcome.PARENT_NOT_SHARED;
        }
        final String parentId = parent == null ? null : lower(parent.getId());
        final String text = serializer.toYaml(region);
        unanswered.put(world + '/' + id, text);
        final long revision = reach(() -> table.create(world, id, parentId, text));
        unanswered.remove(world + '/' + id);
        if (revision < 0) {
            return Outcome.TAKEN;
        }
        remember(new Row(world, id, revision, revision, State.SHARED, parentId, text));
        synced.regions().put(id, new Exchanged(revision, revision, text, null));
        names.add(world, id, revision);
        names.save();
        return Outcome.DONE;
    }

    /**
     * Stops sharing a region. Every server keeps it as its own.
     */
    public synchronized Outcome release(final String world, final String typed) throws Exception {
        final String id = lower(typed);
        final Synced synced = worlds.get(world);
        if (!isAnswering() || synced == null) {
            return Outcome.NOT_ANSWERING;
        }
        final Exchanged last = synced.regions().get(id);
        if (last == null) {
            return Outcome.NOT_SHARED;
        }
        for (final Row row : rows.getOrDefault(world, Map.of()).values()) {
            if (row.state() == State.SHARED && id.equals(row.parent())) {
                return Outcome.HAS_SHARED_CHILD;
            }
        }
        final long revision = reach(() -> table.write(world, id, last.origin(), State.RELEASED, null, ""));
        if (revision < 0) {
            return Outcome.NOT_SHARED;
        }
        remember(new Row(world, id, last.origin(), revision, State.RELEASED, null, ""));
        synced.regions().remove(id);
        names.remove(world, id);
        names.save();
        return Outcome.DONE;
    }

    /**
     * Replaces this server's own region with the shared one of the same name.
     */
    public synchronized Outcome take(final String world, final String typed) throws Exception {
        final String id = lower(typed);
        final Synced synced = worlds.get(world);
        if (!isAnswering() || synced == null) {
            return Outcome.NOT_ANSWERING;
        }
        final Row row = rows.getOrDefault(world, Map.of()).get(id);
        if (row == null || !inTheWay.getOrDefault(world, Set.of()).contains(id)) {
            return Outcome.NOT_FOUND;
        }
        names.add(world, id, row.origin());
        takeIn(world, synced, false);
        names.save();
        return synced.regions().containsKey(id) ? Outcome.DONE : Outcome.NOT_FOUND;
    }

    private interface Reach {
        long ask() throws Exception;
    }

    private long reach(final Reach call) throws Exception {
        try {
            return call.ask();
        } catch (final Exception e) {
            connected = false;
            throw e;
        }
    }

    /**
     * The shared regions this server has another region in the place of, by world.
     */
    public synchronized Map<String, Set<String>> inTheWay() {
        final Map<String, Set<String>> copy = new TreeMap<>();
        inTheWay.forEach((world, ids) -> copy.put(world, Set.copyOf(ids)));
        return copy;
    }

    private static String lower(final String id) {
        return id.toLowerCase(Locale.ROOT);
    }
}

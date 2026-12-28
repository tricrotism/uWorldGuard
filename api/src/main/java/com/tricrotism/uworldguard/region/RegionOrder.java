package com.tricrotism.uworldguard.region;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * One world's regions in id order, ignoring case, for the callers that show them to a player.
 *
 * <p>Nothing is kept until the first {@link #snapshot}. After that an edit only notes the ids it
 * touched, and the next snapshot moves those into place in one pass over the last one, so claims made
 * while someone is typing cost neither a sort nor a copy each.
 */
@NullMarked
final class RegionOrder {

    /**
     * Ids that differ only by case share a key and never meet here. The second comparison is for
     * letters outside ASCII that fold together while their keys differ, such as a dotless i.
     */
    private static final Comparator<String> BY_ID =
        String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder());

    /**
     * Past this many touched ids with nobody reading, the order is dropped and the next snapshot sorts
     * from scratch. Keeps a bulk import from filling the set.
     */
    private static final int MAX_EDITED = 4096;

    private final Map<String, ProtectedRegion> regions;
    /**
     * Ids touched since {@link #sorted} was built. Its monitor guards the two fields below as well, and
     * is only ever held briefly, so an edit never waits for a sort.
     */
    private final Set<String> edited = new HashSet<>();
    private boolean tracking;
    private ProtectedRegion @Nullable [] sorted;
    /**
     * Whether an id outside ASCII has been seen since the last full sort. Guarded by this.
     */
    private boolean beyondAscii;

    /**
     * @param regions the manager's live map, keyed by lower-case id
     */
    RegionOrder(final Map<String, ProtectedRegion> regions) {
        this.regions = regions;
    }

    /**
     * Called after the map holds the edit, so a snapshot that takes the id also sees the change.
     */
    void edited(final @Nullable ProtectedRegion gone, final @Nullable ProtectedRegion added) {
        synchronized (edited) {
            if (!tracking) {
                return;
            }
            if (gone != null) {
                edited.add(gone.getId());
            }
            if (added != null) {
                edited.add(added.getId());
            }
            if (edited.size() > MAX_EDITED) {
                tracking = false;
                sorted = null;
                edited.clear();
            }
        }
    }

    /**
     * The regions as they stand, in an unmodifiable list that later edits do not change.
     */
    synchronized List<ProtectedRegion> snapshot() {
        final ProtectedRegion[] last;
        final String[] touched;
        synchronized (edited) {
            last = sorted;
            if (last != null && edited.isEmpty()) {
                return Collections.unmodifiableList(Arrays.asList(last));
            }
            touched = edited.toArray(new String[0]);
            edited.clear();
            sorted = null;
            tracking = true;
        }
        final ProtectedRegion[] now = last == null ? sortAll() : merge(last, touched);
        synchronized (edited) {
            if (tracking) {
                sorted = now;
            }
        }
        return Collections.unmodifiableList(Arrays.asList(now));
    }

    /**
     * The same, ordered by the ids in lower case. The two orders only part over letters outside ASCII,
     * so a world without any shares one array.
     */
    synchronized List<ProtectedRegion> lowerCaseSnapshot() {
        final List<ProtectedRegion> regionsById = snapshot();
        if (!beyondAscii) {
            return regionsById;
        }
        final List<ProtectedRegion> out = new ArrayList<>(regionsById);
        out.sort(Comparator.comparing(region -> region.getId().toLowerCase(Locale.ROOT)));
        return Collections.unmodifiableList(out);
    }

    private ProtectedRegion[] sortAll() {
        final ProtectedRegion[] all = regions.values().toArray(new ProtectedRegion[0]);
        Arrays.sort(all, Comparator.comparing(ProtectedRegion::getId, BY_ID));
        beyondAscii = false;
        for (final ProtectedRegion region : all) {
            noteLetters(region.getId());
        }
        return all;
    }

    private void noteLetters(final String id) {
        for (int i = 0, n = id.length(); i < n && !beyondAscii; i++) {
            beyondAscii = id.charAt(i) > 127;
        }
    }

    /**
     * {@code last} with every touched id replaced by whatever holds it now, if anything does.
     */
    private ProtectedRegion[] merge(final ProtectedRegion[] last, final String[] touched) {
        Arrays.sort(touched, BY_ID);
        final ProtectedRegion[] out = new ProtectedRegion[last.length + touched.length];
        int from = 0;
        int n = 0;
        for (final String id : touched) {
            noteLetters(id);
            int at = from;
            int end = last.length;
            while (at < end) {
                final int mid = (at + end) >>> 1;
                if (BY_ID.compare(last[mid].getId(), id) < 0) {
                    at = mid + 1;
                } else {
                    end = mid;
                }
            }
            System.arraycopy(last, from, out, n, at - from);
            n += at - from;
            from = at < last.length && last[at].getId().equals(id) ? at + 1 : at;
            final ProtectedRegion holder = regions.get(id.toLowerCase(Locale.ROOT));
            if (holder != null && holder.getId().equals(id)) {
                out[n++] = holder;
            }
        }
        System.arraycopy(last, from, out, n, last.length - from);
        n += last.length - from;
        return n == out.length ? out : Arrays.copyOf(out, n);
    }
}

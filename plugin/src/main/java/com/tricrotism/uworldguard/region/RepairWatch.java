package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.storage.RegionStore.Stamp;
import org.jspecify.annotations.NullMarked;

/**
 * Decides when a locked world's file may be loaded again without an admin asking, from a look at it every
 * {@link #LOOK_SECONDS}.
 *
 * <p>A file that somebody is still saving or uploading must not be loaded. Cut off between two regions,
 * one that cannot prove its end reads as complete, the world opens without the regions that were still to
 * come, and the next save makes that permanent. So a repaired file is only taken early when it proves its
 * end and has kept still since the last look. One that cannot waits for its turn and for a quiet minute.
 *
 * <p>Not thread-safe. Looks follow one another.
 */
@NullMarked
final class RepairWatch {

    static final long LOOK_SECONDS = 5;
    private static final int QUIET_LOOKS = 12;

    private final Stamp tried;
    private final long turn;
    private Stamp seen;
    private long looks;
    private int unchanged;

    /**
     * @param tried   the file as it was when the load failed
     * @param seconds until a load is tried again although nothing has changed
     */
    RepairWatch(final Stamp tried, final long seconds) {
        this.tried = tried;
        this.seen = tried;
        this.turn = Math.ceilDiv(seconds, LOOK_SECONDS);
    }

    /**
     * @param now the file as it is at this look
     */
    boolean mayLoad(final Stamp now) {
        looks++;
        unchanged = now.equals(seen) ? unchanged + 1 : 0;
        seen = now;
        if (now.equals(tried)) {
            return looks >= turn;
        }
        if (now.provesItsEnd()) {
            return unchanged >= 1;
        }
        return looks >= turn && unchanged >= QUIET_LOOKS;
    }
}

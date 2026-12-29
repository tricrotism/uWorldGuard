package com.tricrotism.uworldguard.shared;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The regions a group of servers shares. Every write raises one revision for the whole group, in the
 * order the writes become visible, so a server that has seen revision N misses nothing by asking for
 * what came after N.
 *
 * <p>Every call may block and is made from one thread at a time.
 */
@NullMarked
public interface SharedTable extends AutoCloseable {

    enum State {
        /**
         * In the world of every server.
         */
        SHARED,
        /**
         * Removed, and to be removed by every server that still has it.
         */
        REMOVED,
        /**
         * No longer shared. Every server keeps its copy as a region of its own.
         */
        RELEASED
    }

    /**
     * @param world  the world's name, the same on every server
     * @param id     the region's id in lower case
     * @param parent the parent's id, or {@code null}
     * @param data   the region as a document with this one region in it, empty unless it is shared
     */
    record Row(String world, String id, long revision, State state, @Nullable String parent, String data) {}

    /**
     * Every row written after {@code revision}, oldest first.
     */
    List<Row> since(long revision) throws Exception;

    /**
     * Writes a region that is shared already.
     *
     * @return the revision of this write
     */
    long write(String world, String id, State state, @Nullable String parent, String data) throws Exception;

    /**
     * Starts sharing a region.
     *
     * @return the revision, or -1 when another server shares one with that name already
     */
    long create(String world, String id, @Nullable String parent, String data) throws Exception;

    @Override
    void close();
}

package com.tricrotism.uworldguard.listeners;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code /delchunks} only writes a list, and WorldEdit deletes the chunks on it before the next start.
 */
class ListedChunksTest {

    private static final String OPEN = batch("/srv/world", "\"minChunk\": [752, 0], \"maxChunk\": [752, 0]");
    private static final String LOCKED = batch("/srv/world_nether/DIM-1", "\"minChunk\": [1, 1], \"maxChunk\": [2, 3]");
    private static final String LOCKED_ODD_SHAPE = batch("/srv/world_nether/DIM-1", "\"chunks\": [[5, 5], [6, 5], [9, 9]]");

    @TempDir
    private Path folder;

    private static String batch(final String world, final String chunks) {
        return "{\"worldPath\": \"" + world + "\", \"backup\": true, " + chunks + "}";
    }

    private Path list(final String... batches) throws IOException {
        return Files.writeString(folder.resolve("delete_chunks.json"), "{\"batches\": [" + String.join(", ", batches) + "]}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"//delchunks", "/delchunks", "/worldedit:/delchunks", "/worldedit:delchunks", "//DELCHUNKS",
        "/fastasyncworldedit:/delchunks", "/FastAsyncWorldEdit:/delchunks  ", "//delchunks -o 5d", "/ /delchunks"})
    void everySpellingIsRecognised(final String message) {
        assertTrue(ListedChunks.isDeletion(message), message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"//set stone", "/msg Ann //delchunks", "//delchunksnow", "/", "//", "/worldedit:", "delchunks:now",
        "/warp delchunks"})
    void othersAreLeftAlone(final String message) {
        assertFalse(ListedChunks.isDeletion(message), message);
    }

    @Test
    void onlyTheLockedWorldComesOffTheList() throws Exception {
        final Path list = list(OPEN, LOCKED, LOCKED_ODD_SHAPE);

        assertEquals(Map.of("/srv/world_nether/DIM-1", 9), ListedChunks.takeOff(list, Set.of("/srv/world_nether/DIM-1", "/srv/other")::contains));
        final String left = Files.readString(list);
        assertTrue(left.contains("/srv/world\"") && left.contains("752"), left);
        assertFalse(left.contains("world_nether"), left);
        assertEquals(Map.of(), ListedChunks.takeOff(list, "/srv/world_nether/DIM-1"::equals));
        assertEquals(left, Files.readString(list), "a list without a locked world is not touched");
        try (var files = Files.list(folder)) {
            assertEquals(List.of(list), files.toList());
        }
    }

    @Test
    void aListOfNothingElseIsGone() throws Exception {
        final Path list = list(LOCKED);

        assertEquals(Map.of("/srv/world_nether/DIM-1", 6), ListedChunks.takeOff(list, "/srv/world_nether/DIM-1"::equals));
        assertFalse(Files.exists(list));
        assertEquals(Map.of(), ListedChunks.takeOff(list, "/srv/world_nether/DIM-1"::equals), "no list at all");
    }

    @Test
    void aListNobodyCanReadIsLeftAndReported() throws Exception {
        final Path list = Files.writeString(folder.resolve("delete_chunks.json"), "{\"batches\": [");

        assertThrows(IOException.class, () -> ListedChunks.takeOff(list, "/srv/world"::equals));
        assertEquals("{\"batches\": [", Files.readString(list));
    }
}

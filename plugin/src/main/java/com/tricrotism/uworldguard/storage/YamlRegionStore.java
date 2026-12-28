package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import org.jspecify.annotations.NullMarked;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Stores each world's regions in {@code <dataFolder>/regions/<world>.yml}.
 *
 * <p>The document sits between two comment lines. One that lost its end, to a full disk or a broken
 * upload, is usually still valid YAML with fewer regions, so without the last line it could not be told
 * from a complete one. A file without the first line, written by an older version or by hand, is taken
 * as it is.
 */
@NullMarked
public final class YamlRegionStore implements RegionStore {

    private static final String FIRST_LINE =
        "# uWorldGuard regions. Keep the last line of this file, it shows that nothing is missing.";
    private static final String LAST_LINE = "# end of regions";

    private final File regionsDir;
    private final RegionSerializer serializer = new RegionSerializer();

    public YamlRegionStore(final File dataFolder) {
        this.regionsDir = new File(dataFolder, "regions");
    }

    /**
     * Only a file that is really absent means a world without regions. {@code File.exists} also says no
     * when the folder may not be read.
     */
    @Override
    public void load(final String worldName, final RegionManager manager) throws Exception {
        final String text;
        try {
            text = Files.readString(new File(regionsDir, worldName + ".yml").toPath());
        } catch (final NoSuchFileException _) {
            return;
        } catch (final CharacterCodingException e) {
            throw new IOException("the file is not readable as text, so it is damaged", e);
        } catch (final IOException e) {
            throw new IOException("the file could not be read: " + e, e);
        }
        serializer.fromYaml(document(text), manager);
    }

    private static String document(final String text) throws IOException {
        if (!text.startsWith(FIRST_LINE)) {
            return text;
        }
        final int start = text.indexOf('\n') + 1;
        final int end = text.lastIndexOf(LAST_LINE);
        if (start == 0 || end < start || !text.substring(end + LAST_LINE.length()).isBlank()) {
            throw new IOException("the file has lost its end, as its last line should be '" + LAST_LINE + "'");
        }
        return text.substring(start, end);
    }

    @Override
    public String location(final String worldName) {
        return "the file " + new File(regionsDir, worldName + ".yml").getPath();
    }

    /**
     * Writes a temporary file, forces it to disk, then moves it over the old one. Without the force a
     * power loss after the move can leave the renamed file empty, as the rename reaches disk before
     * the data does.
     *
     * @param worldName the world whose file is written
     * @param manager   the regions to save
     * @throws Exception when the file cannot be written or moved
     */
    @Override
    public void save(final String worldName, final RegionManager manager) throws Exception {
        Files.createDirectories(regionsDir.toPath());
        final Path target = new File(regionsDir, worldName + ".yml").toPath();
        final Path tmp = new File(regionsDir, worldName + ".yml.tmp").toPath();
        final String document = serializer.toYaml(manager);
        try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING)) {
            write(channel, FIRST_LINE + "\n");
            write(channel, document);
            write(channel, LAST_LINE + "\n");
            channel.force(true);
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static void write(final FileChannel channel, final String text) throws IOException {
        final ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
        while (bytes.hasRemaining()) {
            channel.write(bytes);
        }
    }
}

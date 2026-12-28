package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import org.bukkit.configuration.InvalidConfigurationException;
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
import java.util.logging.Logger;

/**
 * Stores each world's regions in {@code <dataFolder>/regions/<world>.yml}.
 *
 * <p>The document sits between two comment lines. One that lost its end, to a full disk or a broken
 * upload, is usually still valid YAML with fewer regions, so without the last line it could not be told
 * from a complete one. A file without the first line, written by an older version or by hand, is taken
 * as it is. What an admin adds above the first line or below the last changes nothing about that.
 */
@NullMarked
public final class YamlRegionStore implements RegionStore {

    private static final String FIRST_LINE =
        "# uWorldGuard regions. Keep the last line of this file, it shows that nothing is missing.";
    private static final String LAST_LINE = "# end of regions";
    private static final String NO_REGIONS = "regions: {}\n";
    private static final Logger LOG = Logger.getLogger("uWorldGuard");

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
        final int first = firstLine(text);
        if (first < 0) {
            serializer.fromYaml(text, manager);
            return;
        }
        final int start = text.indexOf('\n', first) + 1;
        final int end = start == 0 ? -1 : lastLine(text, start);
        if (end < 0) {
            throw new IOException("the file has lost its end, as its last line should be '" + LAST_LINE + "'");
        }
        final String between = text.substring(start, end);
        final String document = holdsNoRegions(between) ? NO_REGIONS : between;
        serializer.fromYaml(holdsOnlyComments(text, end) ? document : withWhatIsBelow(worldName, text, document), manager);
    }

    /**
     * Where the first line is, which may have comments, blank lines or a byte order mark above it, or -1
     * for a file without one.
     */
    private static int firstLine(final String text) {
        for (int start = 0; start < text.length(); start = nextLine(text, start)) {
            if (text.startsWith(FIRST_LINE, start) || start == 0 && text.startsWith("\ufeff" + FIRST_LINE)) {
                return start;
            }
            if (text.startsWith("regions:", start)) {
                return -1;
            }
        }
        return -1;
    }

    /**
     * Where the last line is, at or after {@code from}, or -1. A text a region holds may contain the
     * same words, but never as a line of their own.
     */
    private static int lastLine(final String text, final int from) {
        for (int at = text.lastIndexOf(LAST_LINE); at >= from; at = text.lastIndexOf(LAST_LINE, at - 1)) {
            if ((at == from || text.charAt(at - 1) == '\n')
                && text.substring(at + LAST_LINE.length(), nextLine(text, at)).isBlank()) {
                return at;
            }
        }
        return -1;
    }

    private static int nextLine(final String text, final int from) {
        final int end = text.indexOf('\n', from);
        return end < 0 ? text.length() : end + 1;
    }

    /**
     * Whether an admin has taken every region out, leaving at most an empty {@code regions:}. Only asked
     * about a complete file, as one that lost its end can look the same.
     */
    private static boolean holdsNoRegions(final String document) {
        for (int start = 0; start < document.length(); start = nextLine(document, start)) {
            final String line = document.substring(start, nextLine(document, start)).stripTrailing();
            if (!line.isBlank() && line.stripLeading().charAt(0) != '#' && !line.matches("regions:(\\s+#.*)?")) {
                return false;
            }
        }
        return true;
    }

    private static boolean holdsOnlyComments(final String text, final int from) {
        for (int start = from; start < text.length(); start = nextLine(text, start)) {
            final String line = text.substring(start, nextLine(text, start)).strip();
            if (!line.isEmpty() && line.charAt(0) != '#') {
                return false;
            }
        }
        return true;
    }

    /**
     * The document to load when something was added below the last line. Both lines are comments, so the
     * whole file is one document, in which regions added there follow the others. When it cannot be read
     * like that, or a region above would be missing from it, the part up to the last line is complete by
     * itself, and the console says that the rest was left out.
     */
    private String withWhatIsBelow(final String worldName, final String text, final String document)
        throws InvalidConfigurationException {
        final RegionManager above = new RegionManager();
        serializer.fromYaml(document, above);
        String reason;
        try {
            final RegionManager all = new RegionManager();
            serializer.fromYaml(text, all);
            if (above.getRegions().stream().allMatch(region -> all.hasRegion(region.getId()))) {
                return text;
            }
            reason = "it would replace the regions above";
        } catch (final InvalidConfigurationException e) {
            reason = String.valueOf(e.getMessage()).lines().findFirst().orElse("");
        }
        LOG.warning("World '" + worldName + "': what stands below the last line ('" + LAST_LINE + "') of its region"
            + " file cannot be read and was left out: " + reason + ". The other regions are loaded. Copy that text out"
            + " of the file now, since the next save rewrites the file without it, at the latest when the server"
            + " stops. Regions belong above that line.");
        return document;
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

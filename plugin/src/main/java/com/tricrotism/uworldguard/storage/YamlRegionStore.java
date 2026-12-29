package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import org.bukkit.configuration.InvalidConfigurationException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Stores each world's regions in {@code <dataFolder>/regions/<world>.yml}, and never outside that folder.
 *
 * <p>The document sits between two comment lines. One that lost its end, to a full disk or a broken
 * upload, is usually still valid YAML with fewer regions, so without the last line it could not be told
 * from a complete one. A file without the first line, written by an older version or by hand, is taken
 * as it is. What an admin adds above the first line or below the last is part of the document, and a
 * mistake there refuses the file like one between them, as the next save would erase it.
 */
@NullMarked
public final class YamlRegionStore implements RegionStore {

    private static final String FIRST_LINE =
        "# uWorldGuard regions. Keep the last line of this file, it shows that nothing is missing.";
    private static final String LAST_LINE = "# end of regions";
    private static final Pattern CHANGED_LAST_LINE = Pattern.compile("#\\s*end\\s+of\\s+regions\\s*\\n", Pattern.CASE_INSENSITIVE);
    private static final String NO_REGIONS = "regions: {}\n";
    private static final String OUTSIDE_NAME = ".yaml";
    private static final int HEAD_BYTES = 4096;
    private static final List<String> OWN_FILES = List.of("config.yml", "messages.yml", "pending-restores.yml");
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
        refuseDeadLink(fileOf(worldName));
        final String text;
        try {
            text = withoutOddities(Files.readString(fileToRead(worldName)));
        } catch (final NoSuchFileException _) {
            return;
        } catch (final CharacterCodingException e) {
            throw new IOException("the file is not readable as text. It is damaged, or an editor has saved it in another"
                + " encoding. In that case open it there and save it as UTF-8", e);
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
            throw new IOException("the file has lost its end, as its last line should be '" + LAST_LINE + "'. If you are"
                + " sure that no region is missing, add that line at the end");
        }
        final String between = text.substring(start, end);
        final String document = holdsNoRegions(between) ? NO_REGIONS : between;
        final int linesBefore = (int) text.substring(0, start).chars().filter(c -> c == '\n').count();
        final boolean above = !holdsOnlyComments(text.substring(0, first));
        final boolean below = !holdsOnlyComments(text.substring(end));
        if (above || below) {
            loadWithWhatIsOutside(text, document, linesBefore, manager, above
                ? below ? "above its first line or below its last line" : "above its first line"
                : "below its last line ('" + LAST_LINE + "')");
        } else {
            serializer.fromYaml(document, linesBefore, manager);
        }
    }

    /**
     * What some editors put into a file without changing what it says: a byte order mark, and line breaks
     * as old Macs wrote them.
     */
    private static String withoutOddities(final String read) {
        final String text = read.startsWith("\ufeff") ? read.substring(1) : read;
        return text.indexOf('\n') < 0 ? text.replace('\r', '\n') : text;
    }

    /**
     * Where the first line is, or -1 for a file without one.
     */
    private static int firstLine(final String text) {
        int at = text.indexOf(FIRST_LINE);
        while (at > 0 && text.charAt(at - 1) != '\n') {
            at = text.indexOf(FIRST_LINE, at + 1);
        }
        return at;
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
        return changedLastLine(text, from);
    }

    /**
     * The last line as somebody may have typed it again, with other capitals or spaces. Only at the very
     * start of a line, where nothing a region holds can stand, and only with nothing but comments below it.
     * With other words behind it, or cut off before its line break, it may be an admin's own comment between
     * two regions, and a file cut off there would be taken for a complete one.
     */
    private static int changedLastLine(final String text, final int from) {
        int found = -1;
        for (int at = from; at < text.length(); at = nextLine(text, at)) {
            if (text.charAt(at) == '#' && CHANGED_LAST_LINE.matcher(text.substring(at, nextLine(text, at))).matches()) {
                found = at;
            }
        }
        return found >= 0 && holdsOnlyComments(text.substring(found)) ? found : -1;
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

    private static boolean holdsOnlyComments(final String text) {
        for (int start = 0; start < text.length(); start = nextLine(text, start)) {
            final String line = text.substring(start, nextLine(text, start)).strip();
            if (!line.isEmpty() && line.charAt(0) != '#') {
                return false;
            }
        }
        return true;
    }

    /**
     * Both lines are comments, so with something outside them the whole file is one document.
     *
     * @param between     the document without what stands outside, to tell in which part a mistake is
     * @param linesBefore how many lines of the file come before it
     * @param where       where something stands
     */
    private void loadWithWhatIsOutside(
        final String text, final String between, final int linesBefore, final RegionManager manager, final String where
    ) throws InvalidConfigurationException {
        try {
            serializer.fromYaml(text, manager);
        } catch (final InvalidConfigurationException e) {
            serializer.fromYaml(between, linesBefore, new RegionManager());
            throw new InvalidConfigurationException("what stands " + where + " is wrong: " + e.getMessage(), e);
        }
    }

    /**
     * A link whose target is missing, such as a drive that is not mounted, reads like a file that is not
     * there. Taken for a new world, it would be open and empty, and its save would replace the link.
     *
     * @throws IOException when {@code file}, or a folder on the way to it, is such a link
     */
    private static void refuseDeadLink(final Path file) throws IOException {
        for (@Nullable Path path = file.toAbsolutePath(); path != null; path = path.getParent()) {
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(path) && Files.notExists(path)) {
                    throw new IOException(path + " is a link to " + Files.readSymbolicLink(path) + ", which is not there."
                        + " If that is another drive, mount it. If the link is no longer wanted, delete it");
                }
                return;
            }
        }
    }

    @Override
    public String location(final String worldName) {
        try {
            return "the file " + fileToRead(worldName);
        } catch (final IOException _) {
            return "the file " + fileOf(worldName);
        }
    }

    /**
     * Only reads the start of the file, where the first line is unless an admin has put a lot above it.
     */
    @Override
    public Stamp stamp(final String worldName) {
        final Path own = fileOf(worldName);
        final Path file = own.toString().endsWith(OUTSIDE_NAME) && Files.notExists(own)
            ? new File(regionsDir, worldName + ".yml").toPath() : own;
        try (InputStream in = Files.newInputStream(file)) {
            final String head = new String(in.readNBytes(HEAD_BYTES), StandardCharsets.UTF_8);
            final BasicFileAttributes found = Files.readAttributes(file, BasicFileAttributes.class);
            return new Stamp(found.size(), found.lastModifiedTime().to(TimeUnit.NANOSECONDS), firstLine(head) >= 0);
        } catch (final NoSuchFileException _) {
            return Stamp.MISSING;
        } catch (final IOException _) {
            return Stamp.UNREADABLE;
        }
    }

    /**
     * A world in a subfolder has a slash in its name, and its file sits in a subfolder here too. A name
     * that leads out of the regions folder, as {@code ../arena} does for a world beside the server
     * folder, becomes one file name in it. That one ends in {@code .yaml}, which no other name can give.
     */
    private Path fileOf(final String worldName) {
        final Path relative = Path.of(".", worldName + ".yml").normalize();
        if (!relative.startsWith("..")) {
            return regionsDir.toPath().resolve(relative);
        }
        final String name = relative.toString().replace(File.separatorChar, '/');
        return new File(regionsDir, URLEncoder.encode(name.substring(0, name.length() - ".yml".length()),
            StandardCharsets.UTF_8) + OUTSIDE_NAME).toPath();
    }

    /**
     * The world's file, or for a name that leads out of the regions folder the place outside it where
     * earlier versions kept the regions, until the world has been saved once. Nothing is ever written
     * there, and a file there that is not about regions is not read.
     */
    private Path fileToRead(final String worldName) throws IOException {
        final Path file = fileOf(worldName);
        if (!file.toString().endsWith(OUTSIDE_NAME) || !Files.notExists(file)) {
            return file;
        }
        final Path outside = new File(regionsDir, worldName + ".yml").toPath();
        refuseDeadLink(outside);
        if (!Files.isRegularFile(outside) || isOwnFile(outside)) {
            return file;
        }
        if (Files.readString(outside).lines().noneMatch(line -> line.startsWith("regions:"))) {
            LOG.warning("World '" + worldName + "' has no regions yet. " + outside.normalize() + " is where an earlier"
                + " version would have kept them, but that file has no 'regions:' section, so it was not read.");
            return file;
        }
        return outside;
    }

    private boolean isOwnFile(final Path file) throws IOException {
        for (final String name : OWN_FILES) {
            final Path own = regionsDir.toPath().resolveSibling(name);
            if (Files.exists(own) && Files.isSameFile(own, file)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads the file again, which a full disk or a missing permission to write does not prevent.
     */
    @Override
    public boolean holds(final String worldName, final RegionManager manager) throws Exception {
        final RegionManager stored = new RegionManager();
        load(worldName, stored);
        return serializer.toYaml(stored).equals(serializer.toYaml(manager));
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
        final Path target = fileOf(worldName);
        refuseDeadLink(target);
        final Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.createDirectories(target.getParent());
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

package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import org.jspecify.annotations.NullMarked;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.logging.Logger;

/**
 * Stores each world's regions in {@code <dataFolder>/regions/<world>.yml}, and never outside that folder.
 */
@NullMarked
public final class YamlRegionStore implements RegionStore {

    private static final String OUTSIDE_NAME = ".yaml";
    private static final List<String> OWN_FILES = List.of("config.yml", "messages.yml", "pending-restores.yml");
    private static final Logger LOG = Logger.getLogger("uWorldGuard");

    private final File regionsDir;
    private final RegionSerializer serializer = new RegionSerializer();

    public YamlRegionStore(final File dataFolder) {
        this.regionsDir = new File(dataFolder, "regions");
    }

    @Override
    public void load(final String worldName, final RegionManager manager) throws Exception {
        final Path file = fileToRead(worldName);
        if (!Files.exists(file)) {
            return;
        }
        serializer.fromYaml(Files.readString(file), manager);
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
        final Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.createDirectories(target.getParent());
        final ByteBuffer bytes = ByteBuffer.wrap(serializer.toYaml(manager).getBytes(StandardCharsets.UTF_8));
        try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING)) {
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            channel.force(true);
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}

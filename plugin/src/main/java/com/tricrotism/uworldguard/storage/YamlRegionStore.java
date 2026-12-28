package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import org.jspecify.annotations.NullMarked;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Stores each world's regions in {@code <dataFolder>/regions/<world>.yml}.
 */
@NullMarked
public final class YamlRegionStore implements RegionStore {

    private final File regionsDir;
    private final RegionSerializer serializer = new RegionSerializer();

    public YamlRegionStore(final File dataFolder) {
        this.regionsDir = new File(dataFolder, "regions");
    }

    @Override
    public void load(final String worldName, final RegionManager manager) throws Exception {
        final Path file = fileOf(worldName);
        if (!Files.exists(file)) {
            return;
        }
        serializer.fromYaml(Files.readString(file), manager);
    }

    /**
     * A world in a subfolder has a slash in its name, and its file sits in a subfolder here too.
     *
     * @throws IOException when the name leads out of the regions folder
     */
    private Path fileOf(final String worldName) throws IOException {
        final Path regions = regionsDir.toPath().toAbsolutePath().normalize();
        final Path file = regions.resolve(worldName + ".yml").normalize();
        if (!file.startsWith(regions)) {
            throw new IOException("the world name '" + worldName + "' leads out of the regions folder");
        }
        return file;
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

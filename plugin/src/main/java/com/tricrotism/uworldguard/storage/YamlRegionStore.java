package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.region.RegionManager;
import org.jspecify.annotations.NullMarked;

import java.io.File;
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
        final File file = new File(regionsDir, worldName + ".yml");
        if (!file.exists()) {
            return;
        }
        serializer.fromYaml(Files.readString(file.toPath()), manager);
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

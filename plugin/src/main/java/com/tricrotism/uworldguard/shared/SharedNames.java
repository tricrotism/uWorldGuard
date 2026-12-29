package com.tricrotism.uworldguard.shared;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.NullMarked;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Which regions of this server are shared, kept in {@code shared-regions.yml}. A server that starts
 * without the database has to know, or it would let somebody edit them and tell nobody.
 */
@NullMarked
public final class SharedNames {

    /**
     * No character of a world's name, so none is read as a path.
     */
    private static final char SEPARATOR = (char) 0;

    private final Path file;
    private final String group;
    private final Consumer<String> log;
    private final Map<String, Set<String>> byWorld = new ConcurrentHashMap<>();
    private volatile boolean changed;
    private boolean failed;

    /**
     * Regions noted for another group were shared there, and are this server's own now.
     */
    public SharedNames(final Path file, final String group, final Consumer<String> log) {
        this.file = file;
        this.group = group;
        this.log = log;
        final YamlConfiguration stored = new YamlConfiguration();
        stored.options().pathSeparator(SEPARATOR);
        try {
            stored.loadFromString(Files.readString(file));
        } catch (final NoSuchFileException _) {
            return;
        } catch (final IOException | InvalidConfigurationException | RuntimeException e) {
            log.accept(file.getFileName() + " cannot be read, so this server does not know which of its regions are shared"
                + " until the database answers: " + e.getClass().getSimpleName());
            return;
        }
        if (group.equals(stored.getString("group"))) {
            for (final String key : stored.getKeys(false)) {
                if (key.startsWith("world ")) {
                    for (final String id : stored.getStringList(key)) {
                        add(key.substring("world ".length()), id);
                    }
                }
            }
            changed = false;
        }
    }

    boolean contains(final String world, final String id) {
        final Set<String> ids = byWorld.get(world);
        return ids != null && ids.contains(id);
    }

    void add(final String world, final String id) {
        if (byWorld.computeIfAbsent(world, _ -> ConcurrentHashMap.newKeySet()).add(id)) {
            changed = true;
        }
    }

    boolean remove(final String world, final String id) {
        final Set<String> ids = byWorld.get(world);
        final boolean had = ids != null && ids.remove(id);
        changed |= had;
        return had;
    }

    /**
     * Every shared region by world, in order.
     */
    public Map<String, java.util.List<String>> all() {
        final Map<String, java.util.List<String>> all = new TreeMap<>();
        byWorld.forEach((world, ids) -> {
            if (!ids.isEmpty()) {
                all.put(world, ids.stream().sorted().toList());
            }
        });
        return all;
    }

    /**
     * Writes the file if anything changed. A write that fails is tried again with the next change or
     * exchange, and named once.
     */
    synchronized void save() {
        if (!changed) {
            return;
        }
        changed = false;
        final YamlConfiguration out = new YamlConfiguration();
        out.options().pathSeparator(SEPARATOR);
        out.set("group", group);
        all().forEach((world, ids) -> out.set("world " + world, new ArrayList<>(ids)));
        try {
            Files.createDirectories(file.getParent());
            final Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, out.saveToString());
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            failed = false;
        } catch (final IOException e) {
            changed = true;
            if (!failed) {
                failed = true;
                log.accept(file.getFileName() + " cannot be written: " + e);
            }
        }
    }
}

package com.tricrotism.uworldguard.listeners;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.logging.Level;

/**
 * Keeps WorldEdit's {@code /delchunks} out of a locked world. That command changes nothing itself, so no
 * edit is ever refused. It writes a list, and WorldEdit deletes the chunks on it when the server starts the
 * next time, before any plugin could know which worlds are locked.
 *
 * <p>The command is refused where the server hands it to WorldEdit, as WorldEdit ignores its own event for
 * it being cancelled. When the server stops, the chunks of worlds that are still locked come off the list,
 * for a list from before the world was locked and for ways to run the command that no event tells about.
 * Only constructed when WorldEdit is installed.
 */
@NullMarked
public final class ListedChunks implements Listener {

    private static final String FILE = "delete_chunks.json";

    private final Plugin plugin;
    private final RegionContainerImpl container;
    private final Consumer<Player> tellLocked;
    /**
     * The locked worlds of which only staff with bypass have listed chunks since.
     */
    private final Set<String> wanted = ConcurrentHashMap.newKeySet();
    /**
     * The names of the worlds that were locked when they were last unloaded.
     */
    private final Map<String, String> unloadedLocked = new ConcurrentHashMap<>();
    private final Deletions deletions;

    /**
     * What has to be asked of WorldEdit.
     */
    interface Deletions {

        /**
         * The world its commands work on, which {@code //world} can set to another than the player's own.
         */
        World editedBy(Player player);

        /**
         * What the list calls {@code world}.
         */
        String pathOf(World world);

        Path list();
    }

    private static final class WorldEditDeletions implements Deletions {

        @Override
        public World editedBy(final Player player) {
            final LocalSession session = WorldEdit.getInstance().getSessionManager().get(BukkitAdapter.adapt(player));
            final com.sk89q.worldedit.world.World chosen = session.getWorldOverride();
            return chosen == null ? player.getWorld() : BukkitAdapter.adapt(chosen);
        }

        @Override
        public String pathOf(final World world) {
            final Path path = BukkitAdapter.adapt(world).getStoragePath();
            return (path == null ? world.getWorldFolder().toPath() : path).toAbsolutePath().normalize().toString();
        }

        @Override
        public Path list() {
            return WorldEdit.getInstance().getWorkingDirectoryPath(FILE);
        }
    }

    public ListedChunks(final Plugin plugin, final RegionContainerImpl container, final Consumer<Player> tellLocked) {
        this(plugin, container, tellLocked, new WorldEditDeletions());
    }

    ListedChunks(
        final Plugin plugin, final RegionContainerImpl container, final Consumer<Player> tellLocked, final Deletions deletions
    ) {
        this.plugin = plugin;
        this.container = container;
        this.tellLocked = tellLocked;
        this.deletions = deletions;
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        container.watchUnloads(this::onUnload);
    }

    private void onUnload(final World world, final boolean locked) {
        final String path = deletions.pathOf(world);
        if (locked) {
            unloadedLocked.put(path, world.getName());
        } else {
            unloadedLocked.remove(path);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(final PlayerCommandPreprocessEvent event) {
        if (!isDeletion(event.getMessage())) {
            return;
        }
        final Player player = event.getPlayer();
        final World world = deletions.editedBy(player);
        if (!container.get(world).isLocked()) {
            wanted.remove(deletions.pathOf(world));
        } else if (Bypass.has(player)) {
            keepOnlyWhatFollows(world);
        } else {
            event.setCancelled(true);
            tellLocked.accept(player);
        }
    }

    /**
     * Staff with bypass are about to list chunks of a locked world. What others had listed for it comes off
     * first, as nothing on the list says who asked for it.
     */
    private void keepOnlyWhatFollows(final World world) {
        final String path = deletions.pathOf(world);
        if (!wanted.contains(path) && takeOff(path::equals, Map.of(path, world.getName()))) {
            wanted.add(path);
        }
    }

    /**
     * Whether a chat line is the command, under any of its names and with or without the plugin's name.
     */
    static boolean isDeletion(final String message) {
        final String line = message.toLowerCase(Locale.ROOT);
        int start = afterSlashes(line, 0);
        int end = start;
        while (end < line.length() && line.charAt(end) != ' ') {
            if (line.charAt(end) == ':') {
                start = afterSlashes(line, end + 1);
                end = start;
            } else {
                end++;
            }
        }
        return line.substring(start, end).equals("delchunks");
    }

    private static int afterSlashes(final String line, final int from) {
        int at = from;
        while (at < line.length() && (line.charAt(at) == '/' || line.charAt(at) == ' ')) {
            at++;
        }
        return at;
    }

    /**
     * Takes the chunks of locked worlds off the list, except what staff with bypass have asked for. A world
     * that is not loaded counts as it was when it was unloaded. After a failed start every world is locked,
     * known or not.
     */
    public void stop() {
        HandlerList.unregisterAll(this);
        container.watchUnloads((_, _) -> {});
        final Map<String, String> locked = new HashMap<>(unloadedLocked);
        for (final World world : Bukkit.getWorlds()) {
            if (container.get(world).isLocked()) {
                locked.put(deletions.pathOf(world), world.getName());
            } else {
                locked.remove(deletions.pathOf(world));
            }
        }
        final boolean every = container.isLockedUntilRestart();
        if (every || !locked.isEmpty()) {
            takeOff(path -> !wanted.contains(path) && (every || locked.containsKey(path)), locked);
        }
    }

    /**
     * @param names what to call the worlds in the console, by path
     * @return whether the list could be checked
     */
    private synchronized boolean takeOff(final Predicate<String> worlds, final Map<String, String> names) {
        final Path list = deletions.list();
        try {
            takeOff(list, worlds).forEach((path, chunks) -> plugin.getLogger().warning("World '"
                + names.getOrDefault(path, path) + "' is locked, so what /delchunks had listed for it (chunks: " + chunks
                + ") will not be deleted at the next start. Once the world is unlocked, /delchunks can be run again."));
            return true;
        } catch (final IOException e) {
            plugin.getLogger().log(Level.SEVERE, "WorldEdit's list of chunks to delete at the next start could not be"
                + " checked for locked worlds. Look at " + list + " before starting the server, and delete the file if the"
                + " chunks in it are to stay.", e);
            return false;
        }
    }

    /**
     * @return how many chunks came off the list, by world
     * @throws IOException when the list cannot be read or written, which leaves it as it was
     */
    static Map<String, Integer> takeOff(final Path list, final Predicate<String> worlds) throws IOException {
        final Map<String, Integer> taken = new TreeMap<>();
        final JsonObject content;
        try {
            content = JsonParser.parseString(Files.readString(list)).getAsJsonObject();
            final JsonArray left = new JsonArray();
            for (final JsonElement entry : content.getAsJsonArray("batches")) {
                final JsonObject batch = entry.getAsJsonObject();
                final String world = batch.get("worldPath").getAsString();
                if (worlds.test(world)) {
                    taken.merge(world, chunksIn(batch), Integer::sum);
                } else {
                    left.add(batch);
                }
            }
            content.add("batches", left);
        } catch (final NoSuchFileException _) {
            return taken;
        } catch (final RuntimeException e) {
            throw new IOException("the list is damaged", e);
        }
        if (taken.isEmpty()) {
            return taken;
        }
        if (content.getAsJsonArray("batches").isEmpty()) {
            Files.delete(list);
            return taken;
        }
        final Path tmp = list.resolveSibling(FILE + ".tmp");
        Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().create().toJson(content));
        Files.move(tmp, list, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return taken;
    }

    private static int chunksIn(final JsonObject batch) {
        final @Nullable JsonElement chunks = batch.get("chunks");
        if (chunks != null && chunks.isJsonArray()) {
            return chunks.getAsJsonArray().size();
        }
        final JsonArray min = batch.getAsJsonArray("minChunk");
        final JsonArray max = batch.getAsJsonArray("maxChunk");
        return (max.get(0).getAsInt() - min.get(0).getAsInt() + 1) * (max.get(1).getAsInt() - min.get(1).getAsInt() + 1);
    }
}

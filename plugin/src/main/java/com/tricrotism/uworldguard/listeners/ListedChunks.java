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
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Keeps WorldEdit's {@code //delchunks} out of a locked world. That command changes nothing itself, so no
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
     * The locked worlds staff with bypass have listed chunks of.
     */
    private final Set<String> wanted = ConcurrentHashMap.newKeySet();

    public ListedChunks(final Plugin plugin, final RegionContainerImpl container, final Consumer<Player> tellLocked) {
        this.plugin = plugin;
        this.container = container;
        this.tellLocked = tellLocked;
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(final PlayerCommandPreprocessEvent event) {
        if (!isDeletion(event.getMessage())) {
            return;
        }
        final Player player = event.getPlayer();
        final World world = editedBy(player);
        if (!container.get(world).isLocked()) {
            return;
        }
        if (Bypass.has(player)) {
            wanted.add(pathOf(world));
            return;
        }
        event.setCancelled(true);
        tellLocked.accept(player);
    }

    /**
     * The world WorldEdit's commands work on, which {@code //world} can set to another than the player's own.
     */
    private static World editedBy(final Player player) {
        final LocalSession session = WorldEdit.getInstance().getSessionManager().get(BukkitAdapter.adapt(player));
        final com.sk89q.worldedit.world.World chosen = session.getWorldOverride();
        return chosen == null ? player.getWorld() : BukkitAdapter.adapt(chosen);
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
     * Takes the chunks of locked worlds off the list, except where staff with bypass have asked for it.
     */
    public void stop() {
        HandlerList.unregisterAll(this);
        final Map<String, String> locked = new TreeMap<>();
        for (final World world : Bukkit.getWorlds()) {
            if (container.get(world).isLocked()) {
                locked.put(pathOf(world), world.getName());
            }
        }
        final Set<String> unwanted = new HashSet<>(locked.keySet());
        unwanted.removeAll(wanted);
        if (unwanted.isEmpty()) {
            return;
        }
        final Path list = WorldEdit.getInstance().getWorkingDirectoryPath(FILE);
        try {
            takeOff(list, unwanted).forEach((path, chunks) -> plugin.getLogger().warning("World '" + locked.get(path)
                + "' is locked, so " + chunks + " of its chunks that //delchunks would have deleted at the next start were"
                + " taken off WorldEdit's list. Once the world is unlocked, //delchunks can be run again."));
        } catch (final IOException e) {
            plugin.getLogger().log(Level.SEVERE, "WorldEdit's list of chunks to delete at the next start could not be"
                + " checked for locked worlds. Look at " + list + " before starting the server, and delete the file if the"
                + " chunks in it are to stay.", e);
        }
    }

    private static String pathOf(final World world) {
        final Path path = BukkitAdapter.adapt(world).getStoragePath();
        return (path == null ? world.getWorldFolder().toPath() : path).toAbsolutePath().normalize().toString();
    }

    /**
     * @return how many chunks came off the list, by world
     * @throws IOException when the list cannot be read or written, which leaves it as it was
     */
    static Map<String, Integer> takeOff(final Path list, final Set<String> worlds) throws IOException {
        final Map<String, Integer> taken = new TreeMap<>();
        final JsonObject content;
        try {
            content = JsonParser.parseString(Files.readString(list)).getAsJsonObject();
            final JsonArray left = new JsonArray();
            for (final JsonElement entry : content.getAsJsonArray("batches")) {
                final JsonObject batch = entry.getAsJsonObject();
                final String world = batch.get("worldPath").getAsString();
                if (worlds.contains(world)) {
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

package com.tricrotism.uworldguard.shared;

import com.tricrotism.uworldguard.config.Settings;
import com.tricrotism.uworldguard.event.RegionChangeEvent;
import com.tricrotism.uworldguard.event.RegionFlagChangeEvent;
import com.tricrotism.uworldguard.event.RegionMembershipChangeEvent;
import com.tricrotism.uworldguard.event.RegionParentChangeEvent;
import com.tricrotism.uworldguard.event.RegionPriorityChangeEvent;
import com.tricrotism.uworldguard.event.RegionRedefineEvent;
import com.tricrotism.uworldguard.event.RegionRemoveEvent;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.text.Messages;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs {@link SharedSync} while the server runs, and refuses edits of shared regions that could not reach
 * the other servers. Only made when sharing is on, so it costs nothing otherwise.
 */
@NullMarked
public final class SharedRegions implements Listener {

    /**
     * An edit waits up to this long to be sent, and up to this long again to be fetched.
     */
    private static final long EXCHANGE_MILLIS = 800;
    private static final Duration LAST_EXCHANGE = Duration.ofSeconds(8);
    private static final long SAID_AGAIN_NANOS = TimeUnit.MINUTES.toNanos(10);

    private final Plugin plugin;
    private final RegionContainerImpl container;
    private final SharedNames names;
    private final SharedTable table;
    private final SharedSync sync;
    private final String group;
    private final AtomicBoolean running = new AtomicBoolean();
    /**
     * Only the exchange touches these two, and no two run at once.
     */
    private boolean failing;
    private long said;
    private @Nullable ScheduledTask task;

    private static final String NAMES_FILE = "shared-regions.yml";

    /**
     * For a server that starts with sharing off. Its copies are regions of its own from now on, so they
     * are not replaced without a word when sharing is turned on again.
     */
    public static void forget(final Plugin plugin) {
        try {
            Files.deleteIfExists(plugin.getDataFolder().toPath().resolve(NAMES_FILE));
        } catch (final IOException e) {
            plugin.getLogger().warning(NAMES_FILE + " cannot be deleted: " + e);
        }
    }

    public SharedRegions(final Plugin plugin, final RegionContainerImpl container, final Settings settings) {
        this.plugin = plugin;
        this.container = container;
        this.group = settings.sharedGroup();
        this.names = new SharedNames(plugin.getDataFolder().toPath().resolve(NAMES_FILE), group, plugin.getLogger()::warning);
        this.table = new MySqlSharedTable(settings.sharedUrl(), settings.sharedUser(), settings.sharedPassword(), group);
        this.sync = new SharedSync(table, names, plugin.getLogger()::warning);
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = plugin.getServer().getAsyncScheduler().runAtFixedRate(plugin, _ -> exchange(), 1, EXCHANGE_MILLIS, TimeUnit.MILLISECONDS);
    }

    public String group() {
        return group;
    }

    public SharedSync sync() {
        return sync;
    }

    public SharedNames names() {
        return names;
    }

    private void exchange() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            sync.exchange(container.openWorlds());
            if (failing) {
                failing = false;
                plugin.getLogger().info("The database of the shared regions answers again. They can be edited.");
            }
        } catch (final Exception e) {
            tellAboutFailure(e);
        } finally {
            running.set(false);
        }
    }

    private void tellAboutFailure(final Exception e) {
        final long now = System.nanoTime();
        if (failing && now - said < SAID_AGAIN_NANOS) {
            return;
        }
        failing = true;
        said = now;
        plugin.getLogger().warning("The database of the shared regions (shared-regions in config.yml) does not answer. They"
            + " still protect as before, but nobody can edit them until it does. uWorldGuard keeps trying. The error is "
            + described(e) + ".");
    }

    /**
     * An error for the console. Drivers put the whole address into some of theirs, and an address can
     * hold the password.
     */
    static String described(final Exception e) {
        final String message = String.valueOf(e.getMessage());
        final String line = message.lines().findFirst().orElse("");
        return e.getClass().getSimpleName() + (message.contains("jdbc:") ? ", check the url" : ": " + line);
    }

    /**
     * Sends the last edits, but does not hold up the stop for a database that hangs.
     */
    public void stop() {
        HandlerList.unregisterAll(this);
        final ScheduledTask current = task;
        task = null;
        if (current == null) {
            return;
        }
        current.cancel();
        final Thread last = Thread.ofVirtual().name("uWorldGuard last shared regions").start(() -> {
            try {
                sync.sendLast();
            } catch (final Exception e) {
                plugin.getLogger().warning("The last edits of shared regions could not be sent. The other servers do not have"
                    + " them, and this one will take over what they have. The error is " + described(e) + ".");
            }
            table.close();
        });
        try {
            if (!last.join(LAST_EXCHANGE)) {
                last.interrupt();
                plugin.getLogger().warning("The database of the shared regions hangs, so edits of the last seconds may be lost.");
            }
        } catch (final InterruptedException _) {
            last.interrupt();
            Thread.currentThread().interrupt();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFlag(final RegionFlagChangeEvent event) {
        refuseUnlessAnswering(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onMembership(final RegionMembershipChangeEvent event) {
        refuseUnlessAnswering(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPriority(final RegionPriorityChangeEvent event) {
        refuseUnlessAnswering(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onRedefine(final RegionRedefineEvent event) {
        refuseUnlessAnswering(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onRemove(final RegionRemoveEvent event) {
        refuseUnlessAnswering(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onParent(final RegionParentChangeEvent event) {
        refuseUnlessAnswering(event);
        if (event.isCancelled() || event.getNewParent() == null || !isShared(event)
            || sync.isShared(event.getWorld().getName(), event.getNewParent().getId())) {
            return;
        }
        event.setCancelled(true);
        event.setCancelMessage(Messages.format("<red><aqua><id></aqua> is shared, so its parent has to be shared too."
                + " Run <aqua>/uwg share <parent></aqua> first.",
            Placeholder.unparsed("id", event.getRegion().getId()),
            Placeholder.unparsed("parent", event.getNewParent().getId())));
    }

    private boolean isShared(final RegionChangeEvent event) {
        return sync.isShared(event.getWorld().getName(), event.getRegion().getId());
    }

    private void refuseUnlessAnswering(final RegionChangeEvent event) {
        if (sync.isAnswering() || !isShared(event)) {
            return;
        }
        event.setCancelled(true);
        event.setCancelMessage(Messages.format("<red><aqua><id></aqua> is shared with other servers, and their database does"
            + " not answer right now. It still protects, but cannot be edited until the database is back.",
            Placeholder.unparsed("id", event.getRegion().getId())));
    }
}

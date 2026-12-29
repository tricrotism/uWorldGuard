package com.tricrotism.uworldguard.integration;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/**
 * Turns collision off through the TAB plugin (NEZNAMY) for the players whose nametag it draws.
 *
 * <p>TAB gives every player a team of their own on each client, and a client holds a player in one
 * team only. A no-collision team from uWorldGuard would cost them their TAB prefix and their place in
 * the tab list, or be dropped by TAB, so TAB is asked to change the rule of its own team instead.
 *
 * <p>TAB's API is in none of the repositories uWorldGuard builds from, so it is called by name,
 * through the classloader of the TAB that is enabled now. Without TAB none of its classes are looked
 * up. TAB queues each change for a thread of its own and touches no Bukkit state, so any thread may
 * call it. {@link #hold}, {@link #release} and {@link #redraw} have to come from one thread, as TAB
 * applies them in the order they arrive.
 *
 * <p>TAB forgets the rule on {@code /tab reload} and when the player reconnects. {@code changed} runs
 * after both, and when TAB is enabled or disabled, on whatever thread that happens on.
 */
@NullMarked
public final class TabNametags implements Listener {

    /**
     * Who has to turn a player's collision off.
     */
    public enum Answer {
        /**
         * TAB draws the player's nametag and has been asked. A team of ours would take the nametag away.
         */
        DRAWN,
        /**
         * TAB draws nametags but has not loaded this player yet.
         */
        LOADING,
        /**
         * TAB draws nametags but not this player's, because of its {@code disable-condition} or another
         * plugin. That can change without an event.
         */
        HIDDEN,
        /**
         * TAB is missing or its nametags are off.
         */
        NONE
    }

    private static final String TAB = "TAB";

    private final Plugin plugin;
    private final Runnable changed;
    private final AtomicInteger starts = new AtomicInteger();
    private volatile @Nullable Api api;

    public TabNametags(final Plugin plugin, final Runnable changed) {
        this.plugin = plugin;
        this.changed = changed;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        final Plugin tab = plugin.getServer().getPluginManager().getPlugin(TAB);
        if (tab != null && tab.isEnabled()) {
            attach(tab);
        }
    }

    public void stop() {
        HandlerList.unregisterAll(this);
        detach();
    }

    private void detach() {
        final Api current = api;
        api = null;
        if (current != null) {
            current.unsubscribe();
        }
    }

    /**
     * Whether TAB is enabled and can be asked.
     */
    public boolean active() {
        return api != null;
    }

    /**
     * How often TAB was enabled, disabled or reloaded so far.
     */
    public int starts() {
        return starts.get();
    }

    private void restarted() {
        starts.incrementAndGet();
        changed.run();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEnable(final PluginEnableEvent event) {
        if (event.getPlugin().getName().equals(TAB)) {
            attach(event.getPlugin());
            restarted();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDisable(final PluginDisableEvent event) {
        if (event.getPlugin().getName().equals(TAB)) {
            detach();
            restarted();
        }
    }

    private void attach(final Plugin tab) {
        detach();
        try {
            api = new Api(tab.getClass().getClassLoader(), changed, this::restarted);
        } catch (final ReflectiveOperationException | RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "TAB " + tab.getPluginMeta().getVersion() + " is installed but"
                + " its API could not be used. Players in a disable-collision region may lose their TAB nametag.", e);
        }
    }

    /**
     * Asks TAB to turn {@code player}'s collision off. Asking again changes nothing.
     */
    public Answer hold(final String player) {
        final Api current = api;
        if (current == null) {
            return Answer.NONE;
        }
        try {
            final Object manager = current.nameTagManager.invoke(current.tab);
            if (manager == null) {
                return Answer.NONE;
            }
            final Object target = current.loaded(player);
            if (target == null) {
                return Answer.LOADING;
            }
            current.setCollisionRule.invoke(manager, target, false);
            return current.draws(manager, target) ? Answer.DRAWN : Answer.HIDDEN;
        } catch (final InvocationTargetException e) {
            if (e.getCause() instanceof IllegalStateException) {
                return Answer.LOADING;
            }
            failed(e.getCause());
        } catch (final ReflectiveOperationException | RuntimeException | LinkageError e) {
            failed(e);
        }
        return Answer.NONE;
    }

    /**
     * Gives the decision about {@code player}'s collision back to TAB.
     */
    public void release(final String player) {
        change(player, (current, manager, target) -> current.setCollisionRule.invoke(manager, target, null));
    }

    /**
     * Has TAB send {@code player}'s team again, for clients on which a team of ours arrived after it.
     */
    public void redraw(final String player) {
        change(player, (current, manager, target) -> {
            if (current.draws(manager, target)) {
                current.pauseTeamHandling.invoke(manager, target);
                current.resumeTeamHandling.invoke(manager, target);
            }
        });
    }

    private interface Change {
        void apply(Api api, Object manager, Object target) throws ReflectiveOperationException;
    }

    /**
     * A TAB that is reloading or has not loaded the player has nothing to change.
     */
    private void change(final String player, final Change change) {
        final Api current = api;
        if (current == null) {
            return;
        }
        try {
            final Object manager = current.nameTagManager.invoke(current.tab);
            final Object target = manager == null ? null : current.loaded(player);
            if (target != null) {
                change.apply(current, manager, target);
            }
        } catch (final InvocationTargetException e) {
            if (!(e.getCause() instanceof IllegalStateException)) {
                failed(e.getCause());
            }
        } catch (final ReflectiveOperationException | RuntimeException | LinkageError e) {
            failed(e);
        }
    }

    private void failed(final Throwable cause) {
        detach();
        plugin.getLogger().log(Level.WARNING, "TAB's API failed, so uWorldGuard stops using it until TAB is enabled"
            + " again. Players in a disable-collision region may lose their TAB nametag.", cause);
    }

    /**
     * The methods of one enabled TAB. Its {@code TabAPI} object and event bus outlive {@code /tab
     * reload}, while the nametag manager and the player objects do not.
     */
    private static final class Api {

        private static final String PACKAGE = "me.neznamy.tab.api.";
        private static final String TEAM_DATA = "me.neznamy.tab.shared.features.nametags.NameTagPlayerData";

        private final Object tab;
        private final Method nameTagManager;
        private final Method player;
        private final Method isLoaded;
        private final Method setCollisionRule;
        private final Method hasTeamHandlingPaused;
        private final Method pauseTeamHandling;
        private final Method resumeTeamHandling;
        private final @Nullable Object bus;
        private final Method unregister;
        private final Object handler;
        private boolean searched;
        private @Nullable MethodHandle isDisabled;

        Api(final ClassLoader loader, final Runnable playerLoaded, final Runnable reloaded) throws ReflectiveOperationException {
            final Class<?> main = Class.forName(PACKAGE + "TabAPI", true, loader);
            final Class<?> target = Class.forName(PACKAGE + "TabPlayer", true, loader);
            final Class<?> nametags = Class.forName(PACKAGE + "nametag.NameTagManager", true, loader);
            final Class<?> events = Class.forName(PACKAGE + "event.EventBus", true, loader);
            final Class<?> handlerType = Class.forName(PACKAGE + "event.EventHandler", true, loader);
            tab = main.getMethod("getInstance").invoke(null);
            nameTagManager = main.getMethod("getNameTagManager");
            player = main.getMethod("getPlayer", String.class);
            isLoaded = target.getMethod("isLoaded");
            setCollisionRule = nametags.getMethod("setCollisionRule", target, Boolean.class);
            hasTeamHandlingPaused = nametags.getMethod("hasTeamHandlingPaused", target);
            pauseTeamHandling = nametags.getMethod("pauseTeamHandling", target);
            resumeTeamHandling = nametags.getMethod("resumeTeamHandling", target);
            unregister = events.getMethod("unregister", handlerType);
            final Class<?> load = Class.forName(PACKAGE + "event.plugin.TabLoadEvent", true, loader);
            handler = Proxy.newProxyInstance(loader, new Class<?>[] {handlerType}, (self, method, args) -> {
                switch (method.getName()) {
                    case "handle" -> (load.isInstance(args[0]) ? reloaded : playerLoaded).run();
                    case "equals" -> {
                        return self == args[0];
                    }
                    case "hashCode" -> {
                        return System.identityHashCode(self);
                    }
                    case "toString" -> {
                        return "uWorldGuard";
                    }
                    default -> {
                    }
                }
                return null;
            });
            bus = main.getMethod("getEventBus").invoke(tab);
            if (bus != null) {
                final Method register = events.getMethod("register", Class.class, handlerType);
                register.invoke(bus, load, handler);
                register.invoke(bus, Class.forName(PACKAGE + "event.player.PlayerLoadEvent", true, loader), handler);
            }
        }

        /**
         * May fail on a TAB that is going away, which takes its event bus with it.
         */
        void unsubscribe() {
            try {
                if (bus != null) {
                    unregister.invoke(bus, handler);
                }
            } catch (final ReflectiveOperationException | RuntimeException | LinkageError _) {
            }
        }

        @Nullable Object loaded(final String name) throws ReflectiveOperationException {
            final Object target = player.invoke(tab, name);
            return target != null && Boolean.TRUE.equals(isLoaded.invoke(target)) ? target : null;
        }

        /**
         * Whether TAB has a team for the player. The API only tells whether another plugin paused it.
         * That the {@code disable-condition} in TAB's config applies to them is in TAB's own player
         * data, and a TAB where that cannot be read counts as drawing them.
         */
        boolean draws(final Object manager, final Object target) throws ReflectiveOperationException {
            if (!searched) {
                searched = true;
                isDisabled = findIsDisabled(target.getClass());
            }
            if (isDisabled == null) {
                return !Boolean.TRUE.equals(hasTeamHandlingPaused.invoke(manager, target));
            }
            try {
                return !(boolean) isDisabled.invokeExact(target);
            } catch (final RuntimeException | Error e) {
                throw e;
            } catch (final Throwable e) {
                throw new InvocationTargetException(e);
            }
        }

        /**
         * Reads {@code teamData.isDisabled()} of a TAB player. Method handles look up this one field and
         * this one method. {@link Class#getField} loads the type of every field of the class, one of which
         * belongs to LuckPerms, and so fails on a server without it.
         */
        private static @Nullable MethodHandle findIsDisabled(final Class<?> player) {
            try {
                final Class<?> data = Class.forName(TEAM_DATA, false, player.getClassLoader());
                final MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                return MethodHandles.filterReturnValue(lookup.findGetter(player, "teamData", data),
                        lookup.findVirtual(data, "isDisabled", MethodType.methodType(boolean.class)))
                    .asType(MethodType.methodType(boolean.class, Object.class));
            } catch (final ReflectiveOperationException | LinkageError _) {
                return null;
            }
        }
    }
}

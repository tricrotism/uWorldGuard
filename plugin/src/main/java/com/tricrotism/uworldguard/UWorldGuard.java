package com.tricrotism.uworldguard;

import com.tricrotism.uworldguard.blacklist.BlacklistService;
import com.tricrotism.uworldguard.commands.BlacklistCommands;
import com.tricrotism.uworldguard.commands.CompatCommands;
import com.tricrotism.uworldguard.commands.RegionCommands;
import com.tricrotism.uworldguard.config.*;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.gui.ChatInputListener;
import com.tricrotism.uworldguard.gui.ChatInputService;
import com.tricrotism.uworldguard.integration.*;
import com.tricrotism.uworldguard.listeners.*;
import com.tricrotism.uworldguard.migration.MigrationCommands;
import com.tricrotism.uworldguard.packet.PacketSink;
import com.tricrotism.uworldguard.region.FlagLifecycle;
import com.tricrotism.uworldguard.region.RegionContainer;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.selection.SelectionService;
import com.tricrotism.uworldguard.selection.WandSelectionProvider;
import com.tricrotism.uworldguard.service.*;
import com.tricrotism.uworldguard.shared.SharedCommands;
import com.tricrotism.uworldguard.shared.SharedRegions;
import com.tricrotism.uworldguard.storage.ConfiguredStorage;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.storage.YamlRegionStore;
import com.tricrotism.uworldguard.text.ChatTags;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.text.Messages;
import com.tricrotism.uworldguard.wgcompat.FlagBridge;
import com.tricrotism.uworldguard.wgcompat.SessionDispatch;
import com.tricrotism.uworldguard.wgcompat.WgCompatBridge;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bstats.MetricsBase;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.ServicePriority;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import xyz.xenondevs.invui.InvUI;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

@NullMarked
public class UWorldGuard extends com.sk89q.worldguard.bukkit.WorldGuardPlugin {

    private @Nullable RegionContainerImpl container;
    private @Nullable Settings settings;
    private @Nullable MovementListener movement;
    private @Nullable CollisionService collision;
    private @Nullable WorldEditFlagGuard worldEditGuard;
    private @Nullable ListedChunks listedChunks;
    private @Nullable RegionStore store;
    private @Nullable SharedRegions sharedRegions;
    private @Nullable MetricsBase metrics;
    private boolean packetsInstalled;
    private volatile @Nullable ScheduledTask autoSaveTask;
    private long autoSavePeriod;
    private volatile @Nullable ScheduledTask messageExpiryTask;
    private @Nullable FlagLifecycle flagLifecycle;
    private @Nullable PlayerTickService playerTick;
    private @Nullable ChunkUnloadService chunkUnload;
    private @Nullable WorldListener worlds;
    private @Nullable PendingRestores restores;
    private @Nullable BlacklistService blacklist;
    private @Nullable SafezoneListener safezone;
    private @Nullable BuildProtectionListener buildProtection;
    /**
     * What {@link #prepareWorldGuardCompat} answered, or {@code null} before it has run.
     */
    private @Nullable Boolean worldGuardCompat;
    private volatile boolean lockedUntilRestart;
    /**
     * Stands in while {@code config.yml} has not been readable since the start.
     */
    private volatile @Nullable FileConfiguration defaultConfig;
    private volatile boolean configRead;

    /**
     * Re-reads {@code config.yml} and applies everything that can change at runtime, movement mode,
     * autosave cadence, safezone isolation and ghost-climb included. The storage backend, the
     * selection wand, the update check and the compatibility layer are still bound at enable.
     *
     * <p>Does nothing after a start that failed, as it would start parts again that were taken down.
     *
     * @return why {@code config.yml} cannot be read, in which case every setting stays as it is, or
     *     {@code null}
     */
    public @Nullable String reloadSettings() {
        if (lockedUntilRestart) {
            return null;
        }
        final String problem = readConfig();
        if (problem != null) {
            return problem;
        }
        final Settings current = this.settings;
        if (current != null) {
            current.load(getConfig());
        }
        EventGate.load(getConfig(), getLogger());
        InteractionWhitelist.load(getConfig(), getLogger());
        final BlacklistService list = this.blacklist;
        if (list != null) {
            list.load(getConfig(), getLogger());
        }
        Messages.expire();
        final MovementListener listener = this.movement;
        if (listener != null && current != null) {
            listener.applySettings(current);
        }
        if (current != null) {
            scheduleAutoSave(current);
        }
        final PlayerTickService ticks = this.playerTick;
        if (ticks != null && current != null) {
            ticks.infiniteEffects(current.infiniteEffects());
        }
        final SafezoneListener isolation = this.safezone;
        if (isolation != null && current != null) {
            isolation.enabled(current.safezoneIsolation());
        }
        final BuildProtectionListener build = this.buildProtection;
        if (build != null && current != null) {
            build.stopGhostClimb(current.stopGhostClimb());
        }
        reportUnclearSettings();
        return null;
    }

    private void reportUnclearSettings() {
        for (final String unclear : SettingReader.allUnclear()) {
            getLogger().warning("Unclear in " + unclear + ".");
        }
    }

    /**
     * Said at every start until the admin has written the values as they are meant, since nobody can tell
     * which start is the first one with this version.
     */
    private void reportHeededSettings() {
        final List<String> heeded = SettingReader.allHeeded();
        if (!heeded.isEmpty()) {
            getLogger().warning("config.yml or messages.yml has values in quotes or without the dash of a list. Up to version"
                + " 1.2.3 they were ignored without a word, now they count as what they say: " + String.join("; ", heeded)
                + ". If you do not want that, change them. Written without the quotes, or as a list, this line goes away.");
        }
    }

    /**
     * Re-applies the region state around {@code player} now, so a bypass toggle takes effect before
     * they next move.
     */
    public void refreshState(final Player player) {
        final MovementListener listener = this.movement;
        if (listener != null) {
            listener.refresh(player);
        }
    }

    /**
     * (Re)starts the autosave at the configured cadence, cancelling any task already running. Reading
     * the period once at enable and dropping the handle meant a reload could neither retune it nor
     * start one that had been configured off at boot.
     *
     * <p>A running task with the same period is kept, since re-arming it would push the next save out
     * by a full period on every reload.
     *
     * <p>Synchronized with {@link #cancelAutoSave}: two overlapping {@code /uwg reload}s could each
     * cancel the same old task and each assign a new one, orphaning the first.
     */
    private synchronized void scheduleAutoSave(final Settings settings) {
        final long period = settings.autoSaveMinutes();
        if (autoSaveTask != null && period == autoSavePeriod) {
            return;
        }
        cancelAutoSave();
        final RegionContainerImpl regionContainer = this.container;
        if (period <= 0L || regionContainer == null) {
            return;
        }
        this.autoSaveTask = getServer().getAsyncScheduler().runAtFixedRate(this,
            _ -> regionContainer.saveAll(), period, period, TimeUnit.MINUTES);
        this.autoSavePeriod = period;
    }

    private synchronized void cancelAutoSave() {
        final ScheduledTask running = this.autoSaveTask;
        if (running != null) {
            running.cancel();
            this.autoSaveTask = null;
        }
    }

    /**
     * Publishes the reported version before any other plugin loads.
     *
     * <p>Consumers read the WorldGuard version at two moments, and one of them is their own
     * {@code onLoad} — PvPManager registers its region flag there and skips it when the version
     * check fails. Doing this at enable is already too late for those, so it happens here, off the
     * config file directly: {@link Settings} is not built until enable.
     */
    @Override
    public void onLoad() {
        readConfig();
        ReportedVersion.publish(this, getConfig().getString("compatibility.report-version", ""), getLogger());
    }

    /**
     * Never throws. Paper disables a plugin whose enable throws, and without its listeners every world
     * would be open to everyone, so a start that fails locks them instead. The few parts that protect
     * nothing go through {@link #startOptional} and only cost themselves.
     */
    @Override
    public void onEnable() {
        try {
            enable();
        } catch (final Exception | Error e) {
            lockEveryWorld(e);
        }
    }

    /**
     * Whether starting failed. The plugin then only refuses harm, in every world, until the server is
     * restarted.
     */
    public boolean lockedUntilRestart() {
        return lockedUntilRestart;
    }

    /**
     * Takes down whatever {@link #enable} had put up and refuses everything harmful in every world. The
     * lockdown comes first, so there is no moment without protection, and every other step may fail
     * without costing it.
     */
    private void lockEveryWorld(final Throwable cause) {
        lockedUntilRestart = true;
        final LockdownListener lockdown = new LockdownListener(this);
        lockdown.register();
        getLogger().log(Level.SEVERE, "uWorldGuard could not start, so every world is LOCKED until the server is"
            + " restarted: nobody can build, break, open containers, use blocks or fight each other, except staff"
            + " with bypass on. Players can still move, leave and talk. Nothing is saved, so the stored regions stay"
            + " as they are. What to do: fix what the error below names and restart. The error is "
            + cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
        final RegionContainerImpl started = this.container;
        if (started != null) {
            started.lockUntilRestart();
        }
        attempt(() -> {
            for (final RegisteredListener registered : HandlerList.getRegisteredListeners(this)) {
                if (registered.getListener() != lockdown) {
                    HandlerList.unregisterAll(registered.getListener());
                }
            }
        });
        releaseRuntime();
        attempt(() -> getServer().getAsyncScheduler().cancelTasks(this));
        attempt(() -> getServer().getGlobalRegionScheduler().cancelTasks(this));
        attempt(() -> StrandedTrips.register(this, new StrandedTrips.Rule() {
            @Override
            public boolean mayRefuse(final World to) {
                return true;
            }

            @Override
            public boolean refusesAt(final Location arrival) {
                return true;
            }

            @Override
            public void tell(final Player player, final World refused) {
                lockdown.tell(player);
            }
        }));
        attempt(() -> lockTheApi(lockdown));
    }

    /**
     * Gives plugins that ask uWorldGuard, or WorldGuard through it, a container that refuses in every
     * world. With nothing bound most of them would take the answer for a yes.
     */
    private void lockTheApi(final LockdownListener lockdown) {
        final RegionContainerImpl regions = this.container != null ? this.container
            : new RegionContainerImpl(this, new YamlRegionStore(getDataFolder()));
        regions.lockUntilRestart();
        this.container = regions;
        UWorldGuardApi.bind(regions);
        UWorldGuardApi.bindBypass(Bypass::has);
        attempt(() -> {
            getServer().getServicesManager().unregisterAll(this);
            getServer().getServicesManager().register(RegionContainer.class, regions, this, ServicePriority.Normal);
        });
        attempt(() -> {
            if (worldGuardCompat == null) {
                worldGuardCompat = prepareWorldGuardCompat();
            }
            if (worldGuardCompat) {
                activateWorldGuardCompat(regions);
            }
        });
        attempt(() -> guardWorldEdit(regions, lockdown::tell));
    }

    private void guardWorldEdit(final RegionContainerImpl regions, final Consumer<Player> tellLocked) {
        if (getServer().getPluginManager().getPlugin("WorldEdit") == null) {
            return;
        }
        final WorldEditFlagGuard guard = new WorldEditFlagGuard(regions, tellLocked);
        guard.register();
        this.worldEditGuard = guard;
        final ListedChunks chunks = new ListedChunks(this, regions, tellLocked);
        chunks.register();
        this.listedChunks = chunks;
    }

    /**
     * Runs one step of a teardown, so that one that throws does not cost the ones after it.
     */
    private void attempt(final Runnable step) {
        attempt(Level.SEVERE, "Error while shutting down a part of uWorldGuard.", step);
    }

    private void attempt(final Level level, final String failed, final Runnable step) {
        try {
            step.run();
        } catch (final RuntimeException | Error e) {
            getLogger().log(level, failed, e);
        }
    }

    /**
     * Runs a step of {@link #enable} the server is just as safe without: it has no part in protection, in
     * loading or saving regions, or in what staff need to repair them. Any other step has to throw, which
     * locks every world. The one exception is {@code disable-collision}, the only flag without which nobody
     * can harm anything, and the console names it.
     *
     * @param missing what does not work without it
     */
    private void startOptional(final String missing, final Runnable step) {
        attempt(Level.WARNING, "uWorldGuard has started and protects as usual, but " + missing, step);
    }

    private @Nullable SharedRegions sharedRegions(final Settings settings, final RegionContainerImpl regions) {
        if (!settings.sharedEnabled()) {
            SharedRegions.forget(this);
            return null;
        }
        final String problem = settings.sharedProblem();
        if (problem != null) {
            getLogger().severe("Regions are not shared with other servers, because " + problem + " under shared-regions in"
                + " config.yml. Repair it and restart. Every region here protects as usual.");
            return null;
        }
        final SharedRegions shared = new SharedRegions(this, regions, settings);
        this.sharedRegions = shared;
        shared.start();
        return shared;
    }

    private void expireMessages() {
        this.messageExpiryTask = getServer().getAsyncScheduler().runAtFixedRate(this,
            _ -> Messages.expire(), Messages.EXPIRE_MINUTES, Messages.EXPIRE_MINUTES, TimeUnit.MINUTES);
    }

    private void enable() {
        startOptional("its menus do not open until a restart. Every command works.", () -> InvUI.getInstance().setPlugin(this));
        saveDefaultConfig();
        final List<String> addedSettings = readConfig() != null ? List.of()
            : ConfigUpdater.merge(this, new File(getDataFolder(), "config.yml"), "config.yml");
        final String configProblem = readConfig();
        if (!addedSettings.isEmpty()) {
            getLogger().info("config.yml gained " + addedSettings.size()
                + " new setting(s) from this version: " + String.join(", ", addedSettings));
        }
        final Settings settings = new Settings();
        settings.load(getConfig());
        this.settings = settings;
        if (!settings.membershipGrantsTrust()) {
            getLogger().warning("regions.membership-grants-trust is off: region owners and members"
                + " are not trusted anywhere. Protection is flag-only, so a region without a build"
                + " flag now denies every player including its owner. Set it back to true to"
                + " restore the stored trust lists, which are kept either way.");
        }
        EventGate.load(getConfig(), getLogger());
        InteractionWhitelist.load(getConfig(), getLogger());
        final boolean swapped = HotSwap.reclaimProvidedNames(this, getLogger());
        final boolean worldGuardCompat = prepareWorldGuardCompat();
        this.worldGuardCompat = worldGuardCompat;

        final RegionStore store = createStore(settings, configProblem);
        this.store = store;

        final RegionContainerImpl regionContainer = new RegionContainerImpl(this, store);
        this.container = regionContainer;
        regionContainer.loadAll();
        final FlagLifecycle flagLifecycle = new FlagLifecycle(this, regionContainer);
        flagLifecycle.install();
        this.flagLifecycle = flagLifecycle;
        getServer().getPluginManager().registerEvents(flagLifecycle, this);

        getServer().getServicesManager().register(
            RegionContainer.class, regionContainer, this, ServicePriority.Normal);
        UWorldGuardApi.bind(regionContainer);
        UWorldGuardApi.bindBypass(Bypass::has);
        if (worldGuardCompat) {
            activateWorldGuardCompat(regionContainer);
        }

        final RegionQuery query = regionContainer.createQuery();
        final SelectionService selection = new SelectionService(this, settings);
        final MessageService messages = new MessageService(this);
        final CollisionService collision = new CollisionService(this);
        this.collision = collision;
        attempt(Level.SEVERE, "uWorldGuard has started, but the region flag disable-collision does NOT work until a"
            + " restart, so players push each other in those regions. Every other flag protects as usual.", collision::start);
        final ChamberedPearlTracker pearls = new ChamberedPearlTracker(this);
        final ChatInputService chatInput = new ChatInputService();
        final ChatTags chatTags = new ChatTags();
        final BlacklistService blacklist = new BlacklistService(this, messages);
        blacklist.load(getConfig(), getLogger());
        startOptional("the blacklist writes nothing into its log files until a restart. It still refuses, and the console"
            + " still gets its lines.", blacklist::start);
        this.blacklist = blacklist;

        final PendingRestores restores = new PendingRestores(this);
        this.restores = restores;
        restores.start();

        activatePackets();
        final BuildProtectionListener buildProtection = new BuildProtectionListener(query, messages, settings.stopGhostClimb());
        this.buildProtection = buildProtection;
        getServer().getPluginManager().registerEvents(buildProtection, this);
        final PlacedBlocks placedBlocks = new PlacedBlocks(this, query, messages);
        getServer().getPluginManager().registerEvents(placedBlocks, this);
        final ChunkUnloadService chunkUnload = new ChunkUnloadService(this, regionContainer);
        this.chunkUnload = chunkUnload;
        final PlayerTickService playerTick = new PlayerTickService(this, regionContainer, query, chunkUnload);
        this.playerTick = playerTick;
        playerTick.infiniteEffects(settings.infiniteEffects());
        blacklist.useStaff(playerTick.watch(BlacklistService.NOTIFY_PERMISSION, blacklist::notifies));
        final MovementListener movement = new MovementListener(this, query, messages, collision, pearls, chatTags, restores, playerTick, settings);
        this.movement = movement;
        getServer().getPluginManager().registerEvents(movement, this);
        getServer().getPluginManager().registerEvents(new NaturalListener(query), this);
        getServer().getPluginManager().registerEvents(new CropTrampleListener(query), this);
        final EntityListener entities = new EntityListener(regionContainer, query);
        getServer().getPluginManager().registerEvents(entities, this);
        entities.registerEntityBreaks(this);
        final PlayerStateListener playerState = new PlayerStateListener(query, messages);
        getServer().getPluginManager().registerEvents(playerState, this);
        getServer().getPluginManager().registerEvents(new RiderTeleportListener(playerState, movement), this);
        getServer().getPluginManager().registerEvents(new ItemUseListener(this, regionContainer, query, messages), this);
        getServer().getPluginManager().registerEvents(new EndCrystalListener(query, messages), this);
        getServer().getPluginManager().registerEvents(new WorkbenchListener(regionContainer, query, messages), this);
        final DeathListener deaths = new DeathListener(query, messages);
        getServer().getPluginManager().registerEvents(deaths, this);
        CanvasRespawns.register(this, deaths, movement);
        final TravelListener travel = new TravelListener(query);
        getServer().getPluginManager().registerEvents(travel, this);
        StrandedTrips.register(this, new StrandedTrips.Rule() {
            @Override
            public boolean mayRefuse(final World to) {
                return query.usesFlag(to, Flags.PORTAL_CREATE);
            }

            @Override
            public boolean refusesAt(final Location arrival) {
                return !query.testState(arrival, Flags.PORTAL_CREATE);
            }

            @Override
            public void tell(final Player player, final World refused) {
                if (regionContainer.get(refused).isLocked()) {
                    messages.send(player, MessageService.WORLD_LOCKED);
                }
            }
        });
        if (!CanvasTeleports.register(this, playerState, movement, travel)) {
            FoliaTeleports.register(this, playerState, movement, travel, regionContainer);
        }
        startOptional("the server can stop for a moment when a player logs in riding, far from where they left.",
            () -> LoginMountChunks.register(this));
        getServer().getPluginManager().registerEvents(new PearlListener(regionContainer, pearls), this);
        getServer().getPluginManager().registerEvents(new ChatInputListener(this, chatInput), this);
        final WandSelectionProvider wand = selection.wandListener();
        final WorldListener worlds = new WorldListener(regionContainer, chunkUnload, movement, placedBlocks, wand);
        this.worlds = worlds;
        getServer().getPluginManager().registerEvents(worlds, this);
        worlds.start(this);
        getServer().getPluginManager().registerEvents(new ChatListener(chatTags), this);
        getServer().getPluginManager().registerEvents(new CommandListener(query, messages), this);
        getServer().getPluginManager().registerEvents(new PistonListener(regionContainer), this);
        getServer().getPluginManager().registerEvents(new VehicleListener(query, messages), this);
        final InteractionListener interactions = new InteractionListener(query, messages);
        getServer().getPluginManager().registerEvents(interactions, this);
        interactions.registerNewerInteractions(this);
        final SafezoneListener safezone = new SafezoneListener(query, messages);
        safezone.enabled(settings.safezoneIsolation());
        this.safezone = safezone;
        getServer().getPluginManager().registerEvents(safezone, this);
        getServer().getPluginManager().registerEvents(new MachineListener(regionContainer, query, messages), this);
        getServer().getPluginManager().registerEvents(new BlacklistListener(blacklist), this);
        regionContainer.listenWhileLocked(new LockedWorldListener(regionContainer, messages));
        final LockNotice lockNotice = new LockNotice(this, regionContainer);
        getServer().getPluginManager().registerEvents(lockNotice, this);
        regionContainer.watchLocks(lockNotice::changed);
        if (wand != null) {
            getServer().getPluginManager().registerEvents(wand, this);
        }

        final SharedRegions shared = sharedRegions(settings, regionContainer);
        new RegionCommands(this, regionContainer, selection, chatInput, messages)
            .register(new MigrationCommands(this, regionContainer), new CompatCommands(),
                new BlacklistCommands(this, blacklist), new SharedCommands(this, shared));

        getServer().getPluginManager().registerEvents(playerTick, this);
        movement.start();
        movement.replayOnlineRestores();
        chunkUnload.start();

        guardWorldEdit(regionContainer, player -> messages.send(player, MessageService.WORLD_LOCKED));

        scheduleAutoSave(settings);
        startOptional("messages it has shown stay in memory until a restart.", this::expireMessages);
        reportHeededSettings();
        reportUnclearSettings();
        startOptional("staff are not told in game about unclear settings, only the console is.",
            () -> SettingNotice.register(this, regionContainer));

        if (settings.updateCheck()) {
            startOptional("it does not check for updates.", () -> new UpdateChecker(this).start());
        }

        // bStats | https://bstats.org/plugin/bukkit/uWorldGuard/32190
        startOptional("it sends no bStats statistics.", () -> this.metrics = BStats.start(this, 32190));
        startOptional("the plugins that use it could not be reloaded after the swap. Reload them or restart.",
            () -> HotSwap.reloadDependents(this, swapped, getLogger()));
    }

    /**
     * Decides whether the bundled WorldGuard 7 API compatibility layer can run, and if so registers
     * the flags it contributes.
     *
     * <p>Two things have to be true. WorldEdit must be present, because WorldGuard's API signatures
     * are built out of WorldEdit types and its consumers call {@code BukkitAdapter} themselves.
     * And nothing else may already answer to the name "WorldGuard" — we declare {@code provides}
     * for it, so if the real plugin is installed too, both would claim the same API and whichever
     * one a consumer reached would be a coin toss.
     *
     * <p>Separate from {@link #activateWorldGuardCompat} because of when each half has to run. The
     * shim contributes engine flags of its own ({@code teleport}, {@code teleport-message} and the
     * rest of the WorldGuard-only set), and {@code RegionSerializer} drops any stored flag whose name
     * is not registered by the time the world is read — so registering after the load silently threw
     * those values away and the next autosave persisted their absence. The binding half still needs
     * the container, which does not exist yet, so it stays where it was.
     *
     * @return whether {@link #activateWorldGuardCompat} should run once the container exists
     */
    private boolean prepareWorldGuardCompat() {
        final Plugin claimant = getServer().getPluginManager().getPlugin("WorldGuard");
        if (claimant != null && claimant != this && !HotSwap.isStaleCopy(claimant, this)) {
            WgCompatBridge.markInactive("another plugin provides WorldGuard ("
                + claimant.getName() + " " + claimant.getPluginMeta().getVersion() + ")");
            getLogger().severe("WorldGuard is installed alongside uWorldGuard. The WorldGuard API"
                + " compatibility layer is disabled, remove one of the two plugins.");
            return false;
        }
        if (getServer().getPluginManager().getPlugin("WorldEdit") == null) {
            WgCompatBridge.markInactive("WorldEdit is not installed");
            getLogger().warning("WorldGuard API compatibility layer inactive: WorldEdit is not"
                + " installed. Plugins that require WorldGuard will not function.");
            return false;
        }
        FlagBridge.bindFlags();
        return true;
    }

    /**
     * Binds the compatibility layer to the loaded container, so plugins built against WorldGuard see
     * uWorldGuard's regions and flags. Only called when {@link #prepareWorldGuardCompat} cleared it.
     */
    private void activateWorldGuardCompat(final RegionContainer regionContainer) {
        WgCompatBridge.bind(regionContainer, this);
        WgCompatBridge.bypassCheck(Bypass::has);
        getLogger().info("WorldGuard API compatibility layer active (emulating the WorldGuard 7 API"
            + ", this is uWorldGuard " + ReportedVersion.real(this)
            + ", not EngineHub WorldGuard).");
    }

    /**
     * Arms the packet layer behind {@code disable-collision} and the spear Lunge cooldown.
     *
     * <p>PacketEvents is a required dependency, but an incompatible build can still fail to link, so
     * {@code PacketSink} (the only class naming it outside InvUI) is loaded only from here. Without it
     * collision still works for every player on the main scoreboard, which is nearly all of them, and
     * spears keep their Lunge push during an {@code item-cooldowns} cooldown.
     */
    private void activatePackets() {
        try {
            PacketSink.install(this);
            packetsInstalled = true;
        } catch (final LinkageError | RuntimeException e) {
            getLogger().log(Level.SEVERE, "PacketEvents is installed but its API could not be used. Until that is fixed and"
                + " the server restarted, the region flag disable-collision does NOT work for players with a scoreboard of"
                + " their own, on Folia and Canvas for nobody, and a spear still pushes during its item-cooldowns"
                + " cooldown. Every other flag protects as usual.", e);
        }
    }

    private RegionStore createStore(final Settings settings, final @Nullable String configProblem) {
        final ConfiguredStorage storage = new ConfiguredStorage(getDataFolder(), getLogger());
        final RegionStore configured = storage.open(settings, configProblem);
        final RegionStore universe = createUniverseStore(configured);
        return universe != null ? universe : storage.watchingTheOther(configured);
    }

    /**
     * Reads {@code config.yml}, unless it cannot be read. The settings read before then stay, or the
     * defaults when there are none. Bukkit would take such a file for an empty one, or throw.
     *
     * @return why the file cannot be read, or {@code null}
     */
    private @Nullable String readConfig() {
        final String problem = ConfigFile.problem(new File(getDataFolder(), "config.yml").toPath());
        if (problem == null) {
            reloadConfig();
            configRead = true;
            defaultConfig = null;
        } else if (!configRead) {
            defaultConfig = packagedConfig();
        }
        return problem;
    }

    private FileConfiguration packagedConfig() {
        final YamlConfiguration config = new YamlConfiguration();
        final InputStream packaged = getResource("config.yml");
        if (packaged != null) {
            config.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(packaged, StandardCharsets.UTF_8)));
        }
        return config;
    }

    /**
     * Whether {@link #getConfig} holds the defaults because {@code config.yml} could not be read, and so
     * must not be written back.
     */
    public boolean runsOnDefaults() {
        return defaultConfig != null;
    }

    @Override
    public FileConfiguration getConfig() {
        final FileConfiguration defaults = defaultConfig;
        return defaults != null ? defaults : super.getConfig();
    }

    /**
     * On UniverseSpigot, regions live in the server's own region service, with {@code configured} kept
     * as the store each world migrates from on its first load there. Reflection keeps every uSpigot
     * type out of this class, so on Paper nothing from the {@code universe} source set is ever loaded.
     */
    private @Nullable RegionStore createUniverseStore(final RegionStore configured) {
        if (getClassLoader().getResource("com/universeprojects/Universe.class") == null) {
            return null;
        }
        final Object service;
        try {
            service = Class.forName("com.universeprojects.Universe").getMethod("regions").invoke(null);
        } catch (final ReflectiveOperationException | LinkageError e) {
            getLogger().log(Level.WARNING, "UniverseSpigot detected but its region service could not be reached. Using the configured storage instead.", e);
            return null;
        }
        if (service == null) {
            getLogger().warning("UniverseSpigot detected but it has no region service. Using the configured storage instead.");
            return null;
        }
        try {
            final RegionStore store = (RegionStore) Class.forName("com.tricrotism.uworldguard.universe.UniverseRegionStore")
                .getMethod("create", Plugin.class, Object.class, RegionStore.class)
                .invoke(null, this, service, configured);
            getLogger().info("UniverseSpigot detected. Regions are stored and indexed by its region service.");
            return store;
        } catch (final ReflectiveOperationException | LinkageError e) {
            getLogger().log(Level.WARNING, "UniverseSpigot detected but its region API does not match the one this build expects. Using the configured storage instead.", e);
            return null;
        }
    }

    /**
     * Releases in dependency order: stop the things that read regions, then the ones that hold state
     * outside this plugin, then write the regions out.
     *
     * <p>The write is the one step that must happen. Everything before it touches players, foreign
     * plugins and a third-party packet library on a server that is already tearing down, and any one
     * of them throwing used to take the region save with it — an unclean shutdown lost every change
     * made since the last autosave.
     *
     * <p>Cancelling comes first for the same reason. The compat layer hands control to other people's
     * code, and on a plugin-only disable — a hot swap, or a plugin manager — one throw in there used
     * to leave the autosave and the per-player ticks running against a plugin that no longer exists.
     */
    @Override
    public void onDisable() {
        if (container != null) {
            try {
                HotSwap.disableDependents(this, getLogger());
            } catch (final RuntimeException | LinkageError e) {
                getLogger().log(Level.SEVERE, "Error while disabling the plugins that use uWorldGuard.", e);
            }
        }
        releaseRuntime();
        // Outside releaseRuntime so a throw there cannot skip it. The file is deleted at boot, so a
        // missed write loses every owed game-mode, speed and flight restore.
        final PendingRestores owed = this.restores;
        if (owed != null) {
            this.restores = null;
            try {
                owed.flushNow();
            } catch (final RuntimeException e) {
                getLogger().log(Level.SEVERE, "Could not write pending-restores.yml.", e);
            }
        }
        final Settings current = this.settings;
        if (container != null && current != null) {
            container.saveAllBlocking(current.unloadSaveWaitSeconds(), current.shutdownSaveLimitSeconds());
        }
        container = null;
        if (store != null) {
            store.close();
            store = null;
        }
    }

    /**
     * Stops every part that was started, in dependency order, from any point a start can have reached.
     * Each step runs whatever became of the one before it, and running it all again does nothing.
     */
    private void releaseRuntime() {
        attempt(this::cancelAutoSave);
        final SharedRegions shared = this.sharedRegions;
        this.sharedRegions = null;
        if (shared != null) {
            attempt(shared::stop);
        }
        final ScheduledTask messageExpiry = this.messageExpiryTask;
        this.messageExpiryTask = null;
        if (messageExpiry != null) {
            attempt(messageExpiry::cancel);
        }
        final PlayerTickService ticks = this.playerTick;
        this.playerTick = null;
        if (ticks != null) {
            attempt(ticks::stop);
        }
        final ChunkUnloadService chunks = this.chunkUnload;
        this.chunkUnload = null;
        if (chunks != null) {
            attempt(chunks::stop);
        }
        final WorldListener comingAndGoing = this.worlds;
        this.worlds = null;
        if (comingAndGoing != null) {
            attempt(comingAndGoing::stop);
        }
        final PendingRestores owed = this.restores;
        if (owed != null) {
            attempt(owed::stop);
        }
        final BlacklistService list = this.blacklist;
        this.blacklist = null;
        if (list != null) {
            attempt(list::stop);
        }
        final MovementListener moves = this.movement;
        this.movement = null;
        if (moves != null) {
            attempt(moves::stop);
        }
        final FlagLifecycle flags = this.flagLifecycle;
        this.flagLifecycle = null;
        if (flags != null) {
            attempt(flags::uninstall);
        }
        attempt(SessionDispatch::shutdown);
        attempt(WgCompatBridge::unbind);
        UWorldGuardApi.bind(null);
        UWorldGuardApi.bindBypass(null);
        if (moves != null) {
            attempt(moves::shutdown);
        }
        final WorldEditFlagGuard guard = this.worldEditGuard;
        this.worldEditGuard = null;
        if (guard != null) {
            attempt(guard::unregister);
        }
        final ListedChunks listed = this.listedChunks;
        this.listedChunks = null;
        if (listed != null) {
            attempt(listed::stop);
        }
        final CollisionService collisions = this.collision;
        this.collision = null;
        if (collisions != null) {
            attempt(collisions::shutdown);
        }
        if (packetsInstalled) {
            packetsInstalled = false;
            attempt(PacketSink::uninstall);
        }
        final MetricsBase running = this.metrics;
        this.metrics = null;
        if (running != null) {
            attempt(running::shutdown);
        }
    }
}

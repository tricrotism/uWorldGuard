package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.packet.PacketHooks;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.util.BlockVector3;
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent;
import io.papermc.paper.event.player.PlayerArmSwingEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.type.Chest;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.CopperGolem;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockExpEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.ExpBottleEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.ItemMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Gaps a stranger could walk through around a claim: chests merged across the border, golems,
 * storage opened with the off hand, item-holding blocks, XP sources, multi-word command lists,
 * arrow pickup, goat horns, brushing from outside, item cooldowns, and 26.x events and types
 * resolved by name.
 */
class ProtectionGapsTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    private ServerMock server;
    private WorldMock world;
    private RegionContainerImpl container;
    private RegionQuery query;
    private MessageService messages;
    private PluginMock plugin;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        world = server.addSimpleWorld("world");

        final File dataFolder = plugin.getDataFolder();
        assertTrue(dataFolder.exists() || dataFolder.mkdirs());
        Files.writeString(new File(dataFolder, "messages.yml").toPath(),
            "cooldown-seconds: 3\nmessages:\n  no-permission: \"<red>You cannot do that here.\"\n",
            StandardCharsets.UTF_8);

        container = new RegionContainerImpl(plugin, NO_STORE);
        container.loadAll();
        query = container.createQuery();
        messages = new MessageService(plugin);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private ProtectedCuboidRegion claim() {
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        final ProtectedCuboidRegion region = new ProtectedCuboidRegion("plot",
            BlockVector3.at(0, 0, 0), BlockVector3.at(32, 255, 32));
        manager.addRegion(region);
        return region;
    }

    private PlayerMock strangerAt(final double x, final double y, final double z) {
        final PlayerMock player = server.addPlayer();
        player.setLocation(new Location(world, x, y, z));
        return player;
    }

    private boolean placeChest(final PlayerMock player, final Chest.Type type) {
        final Block block = world.getBlockAt(-1, 64, 5);
        final BlockState before = block.getState();
        block.setType(Material.CHEST);
        final Chest data = (Chest) block.getBlockData();
        data.setFacing(BlockFace.NORTH);
        data.setType(type);
        block.setBlockData(data);
        final BlockPlaceEvent event = new BlockPlaceEvent(block, before, world.getBlockAt(-1, 63, 5),
            new ItemStack(Material.CHEST), player, true, EquipmentSlot.HAND);
        new BuildProtectionListener(query, messages, false).onPlace(event);
        return !event.isCancelled();
    }

    @Test
    void aChestOutsideCannotJoinAClaimedChest() {
        claim();
        final PlayerMock stranger = strangerAt(-3, 64, 5);

        assertFalse(placeChest(stranger, Chest.Type.LEFT), "its other half lies inside the claim");
    }

    @Test
    void aSingleChestOutsideIsAllowed() {
        claim();
        final PlayerMock stranger = strangerAt(-3, 64, 5);

        assertTrue(placeChest(stranger, Chest.Type.SINGLE));
    }

    @Test
    void denyInteractStopsAnItemThatChangesTheBlock() {
        final PlayerMock owner = strangerAt(5, 64, 5);
        final ProtectedCuboidRegion region = claim();
        region.getOwners().addPlayer(owner.getUniqueId());
        region.setFlag(Flags.DENY_INTERACT, Set.of(Material.SPAWNER, Material.CHEST));
        final BuildProtectionListener listener = new BuildProtectionListener(query, messages, false);

        final Block spawner = world.getBlockAt(5, 64, 6);
        spawner.setType(Material.SPAWNER);
        final PlayerInteractEvent egg = new PlayerInteractEvent(owner, Action.RIGHT_CLICK_BLOCK,
            new ItemStack(Material.ZOMBIE_SPAWN_EGG), spawner, BlockFace.UP, EquipmentSlot.HAND);
        listener.onInteract(egg);
        assertEquals(Event.Result.DENY, egg.useItemInHand(), "the egg would change the listed spawner");

        final Block chest = world.getBlockAt(5, 64, 7);
        chest.setType(Material.CHEST);
        final PlayerInteractEvent stick = new PlayerInteractEvent(owner, Action.RIGHT_CLICK_BLOCK,
            new ItemStack(Material.STICK), chest, BlockFace.UP, EquipmentSlot.HAND);
        listener.onInteract(stick);
        assertEquals(Event.Result.DENY, stick.useInteractedBlock());
        assertNotEquals(Event.Result.DENY, stick.useItemInHand(), "a plain item stays usable");
    }

    @Test
    void aGolemOutsideCannotTargetAChestInside() {
        claim();
        final CopperGolem golem = world.spawn(new Location(world, -5, 64, 5), CopperGolem.class);
        final Block chest = world.getBlockAt(3, 64, 5);
        chest.setType(Material.COPPER_CHEST);
        final ItemTransportingEntityValidateTargetEvent event = new ItemTransportingEntityValidateTargetEvent(golem, chest);

        new MachineListener(container, query, messages).onGolemTarget(event);

        assertFalse(event.isAllowed());
    }

    @Test
    void aGolemThatWalkedInCannotTargetAChestInside() {
        claim();
        final CopperGolem golem = world.spawn(new Location(world, -5, 64, 5), CopperGolem.class);
        final MachineListener listener = new MachineListener(container, query, messages);
        listener.onGolemSpawn(new CreatureSpawnEvent(golem, CreatureSpawnEvent.SpawnReason.BUILD_COPPERGOLEM));
        golem.teleport(new Location(world, 5, 64, 5));
        final Block chest = world.getBlockAt(3, 64, 5);
        chest.setType(Material.COPPER_CHEST);
        final ItemTransportingEntityValidateTargetEvent event = new ItemTransportingEntityValidateTargetEvent(golem, chest);

        listener.onGolemTarget(event);

        assertFalse(event.isAllowed(), "a golem is judged from where it was built");
    }

    @Test
    void aGolemInsideMayTargetAChestInside() {
        claim();
        final CopperGolem golem = world.spawn(new Location(world, 5, 64, 5), CopperGolem.class);
        final Block chest = world.getBlockAt(3, 64, 5);
        chest.setType(Material.COPPER_CHEST);
        final ItemTransportingEntityValidateTargetEvent event = new ItemTransportingEntityValidateTargetEvent(golem, chest);

        new MachineListener(container, query, messages).onGolemTarget(event);

        assertTrue(event.isAllowed());
    }

    @Test
    void theOffHandCannotOpenACartInAClaim() {
        claim();
        final PlayerMock stranger = strangerAt(4, 64, 5);
        final StorageMinecart cart = world.spawn(new Location(world, 5, 64, 5), StorageMinecart.class);
        final PlayerInteractEntityEvent event = new PlayerInteractEntityEvent(stranger, cart, EquipmentSlot.OFF_HAND);

        new InteractionListener(query, messages).onEntityContainer(event);

        assertTrue(event.isCancelled());
        assertNull(stranger.nextMessage(), "only the main hand explains itself");
    }

    @Test
    void aJukeboxAnswersToChestAccess() {
        claim().setFlag(Flags.USE, State.ALLOW);
        final PlayerMock stranger = strangerAt(4, 64, 5);
        final Block jukebox = world.getBlockAt(5, 64, 5);
        jukebox.setType(Material.JUKEBOX);
        final PlayerInteractEvent event = new PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK,
            null, jukebox, BlockFace.UP, EquipmentSlot.HAND);

        new PlayerStateListener(query, messages).onChestAccess(event);

        assertTrue(event.isCancelled(), "use allow does not let a stranger take the disc");
    }

    @Test
    void expDropsCoversBlocksAndBottles() {
        claim().setFlag(Flags.EXP_DROPS, State.DENY);
        final PlayerStateListener listener = new PlayerStateListener(query, messages);

        final BlockExpEvent inside = new BlockExpEvent(world.getBlockAt(5, 20, 5), 7);
        listener.onBlockExp(inside);
        assertEquals(0, inside.getExpToDrop());

        final BlockExpEvent outside = new BlockExpEvent(world.getBlockAt(-50, 20, 5), 7);
        listener.onBlockExp(outside);
        assertEquals(7, outside.getExpToDrop());

        final ThrownExpBottle bottle = world.spawn(new Location(world, 5, 64, 5), ThrownExpBottle.class);
        final ExpBottleEvent thrown = new ExpBottleEvent(bottle, 5);
        listener.onExpBottle(thrown);
        assertEquals(0, thrown.getExperience());
    }

    private boolean command(final PlayerMock player, final String line) {
        final PlayerCommandPreprocessEvent event = new PlayerCommandPreprocessEvent(player, line);
        new CommandListener(query, messages).onCommand(event);
        return !event.isCancelled();
    }

    @Test
    void aBlockedEntryMatchesWholeWords() {
        claim().setFlag(Flags.BLOCKED_CMDS, Set.of("warp pvp"));
        final PlayerMock player = strangerAt(5, 64, 5);

        assertFalse(command(player, "/warp pvp"));
        assertFalse(command(player, "/Warp  PvP now"));
        assertFalse(command(player, "/essentials:warp pvp"));
        assertTrue(command(player, "/warp pvpx"));
        assertTrue(command(player, "/warp"));
        assertTrue(command(player, "/warp spawn"));
    }

    @Test
    void anAllowedEntryPermitsWhatItNames() {
        claim().setFlag(Flags.ALLOWED_CMDS, Set.of("warp pvp", "spawn"));
        final PlayerMock player = strangerAt(5, 64, 5);

        assertTrue(command(player, "/warp pvp"));
        assertTrue(command(player, "/spawn"));
        assertTrue(command(player, "/minecraft:spawn"));
        assertFalse(command(player, "/warp spawn"));
        assertFalse(command(player, "/home"));
    }

    @Test
    void prefixesEndAtWordBoundaries() {
        assertEquals("warp pvp now", CommandListener.normalise("/Warp   PvP now "));
        assertTrue(CommandListener.anyPrefix("warp pvp now", "warp pvp"::equals));
        assertFalse(CommandListener.anyPrefix("warp pvpx", "warp pvp"::equals));
    }

    @Test
    void anArrowCannotBePickedUpWhereItemPickupIsDenied() {
        claim().setFlag(Flags.ITEM_PICKUP, State.DENY);
        final PlayerMock player = strangerAt(5, 64, 5);
        final Arrow arrow = world.spawn(new Location(world, 5, 64, 6), Arrow.class);
        final ItemMock item = new ItemMock(server, UUID.randomUUID(), new ItemStack(Material.ARROW));
        final PlayerPickupArrowEvent event = new PlayerPickupArrowEvent(player, item, arrow);

        new ItemUseListener(plugin, container, query, messages).onPickupArrow(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void aGoatHornIsRefusedWhereTheFlagDenies() {
        claim().setFlag(Flags.GOAT_HORN, State.DENY);
        final PlayerMock player = strangerAt(5, 64, 5);
        final PlayerInteractEvent event = new PlayerInteractEvent(player, Action.RIGHT_CLICK_AIR,
            new ItemStack(Material.GOAT_HORN), null, BlockFace.SELF, EquipmentSlot.OFF_HAND);

        new ItemUseListener(plugin, container, query, messages).onGoatHorn(event);

        assertEquals(Event.Result.DENY, event.useItemInHand());
    }

    @Test
    void aBrushCannotBeStartedWithClaimedSandInReach() {
        claim();
        world.getBlockAt(1, 64, 5).setType(Material.SUSPICIOUS_SAND);
        final PlayerMock stranger = strangerAt(-2.5, 64, 5.5);
        final Block clicked = world.getBlockAt(-3, 63, 5);
        clicked.setType(Material.SAND);
        final PlayerInteractEvent event = new PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK,
            new ItemStack(Material.BRUSH), clicked, BlockFace.UP, EquipmentSlot.HAND);

        new ItemUseListener(plugin, container, query, messages).onBrush(event);

        assertTrue(event.isCancelled());
    }

    @Test
    void aBrushFarFromAnyClaimWorks() {
        claim();
        final PlayerMock stranger = strangerAt(-40.5, 64, 5.5);
        final Block clicked = world.getBlockAt(-41, 63, 5);
        clicked.setType(Material.SUSPICIOUS_SAND);
        final PlayerInteractEvent event = new PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK,
            new ItemStack(Material.BRUSH), clicked, BlockFace.UP, EquipmentSlot.HAND);

        new ItemUseListener(plugin, container, query, messages).onBrush(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void aJabDuringTheCooldownLosesItsLunge() {
        claim().setFlag(Flags.ITEM_COOLDOWNS, Map.of(Material.IRON_SPEAR, 40));
        final PlayerMock player = strangerAt(5, 64, 5);
        player.getInventory().setItemInMainHand(new ItemStack(Material.IRON_SPEAR));
        final ItemUseListener listener = new ItemUseListener(plugin, container, query, messages);
        final long now = System.nanoTime();
        assertFalse(PacketHooks.lungeBlocked(player.getUniqueId(), now), "the first jab keeps its lunge");

        listener.onSwing(new PlayerArmSwingEvent(player, EquipmentSlot.HAND));

        assertTrue(player.hasCooldown(Material.IRON_SPEAR), "the first jab starts the cooldown");
        assertTrue(PacketHooks.lungeBlocked(player.getUniqueId(), now), "jabs during the cooldown lose their lunge");
        assertFalse(PacketHooks.lungeBlocked(player.getUniqueId(), now + 41 * 50_000_000L), "the block ends with the cooldown");
    }

    @Test
    void swingingAPearlDoesNotStartItsCooldown() {
        claim().setFlag(Flags.ITEM_COOLDOWNS, Map.of(Material.ENDER_PEARL, 40));
        final PlayerMock player = strangerAt(5, 64, 5);
        player.getInventory().setItemInMainHand(new ItemStack(Material.ENDER_PEARL));

        new ItemUseListener(plugin, container, query, messages).onSwing(new PlayerArmSwingEvent(player, EquipmentSlot.HAND));

        assertFalse(player.hasCooldown(Material.ENDER_PEARL));
    }

    /**
     * Stands in for a 26.x player-on-entity event MockBukkit cannot build.
     */
    public static final class FakeEntityInteractEvent extends PlayerEvent implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        private final Entity entity;
        private boolean cancelled;

        public FakeEntityInteractEvent(final Player player, final Entity entity) {
            super(player);
            this.entity = entity;
        }

        public Entity getEntity() {
            return entity;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(final boolean cancel) {
            cancelled = cancel;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    @Test
    void aReflectedInteractEventNeedsInteractAtTheEntity() {
        final ProtectedCuboidRegion region = claim();
        final PlayerMock stranger = strangerAt(4, 64, 5);
        final PlayerMock owner = strangerAt(4, 64, 6);
        region.getOwners().addPlayer(owner.getUniqueId());
        final Cow cow = world.spawn(new Location(world, 5, 64, 5), Cow.class);
        final InteractionListener listener = new InteractionListener(query, messages);

        assertTrue(listener.registerInteract(plugin, FakeEntityInteractEvent.class.getName()));
        assertFalse(listener.registerInteract(plugin, "io.papermc.paper.event.NoSuchEvent"));

        final FakeEntityInteractEvent byStranger = new FakeEntityInteractEvent(stranger, cow);
        server.getPluginManager().callEvent(byStranger);
        assertTrue(byStranger.isCancelled());
        assertNotNull(stranger.nextMessage(), "the stranger is told why");

        final FakeEntityInteractEvent byOwner = new FakeEntityInteractEvent(owner, cow);
        server.getPluginManager().callEvent(byOwner);
        assertFalse(byOwner.isCancelled());
    }

    @Test
    void typesMissingFromThisApiResolveToNull() {
        assertNull(NaturalListener.SULFUR_SPIKE);
        assertNull(EntityListener.entityType("CUSHION"));
        assertNull(EntityListener.entityType("ICE_BALL"));
        assertEquals(EntityType.SNOWBALL, EntityListener.entityType("SNOWBALL"));
    }

    @Test
    void cooldownsDoNotApplyOutsideTheRegion() {
        claim().setFlag(Flags.ITEM_COOLDOWNS, Map.of(Material.IRON_SPEAR, 40));
        final PlayerMock player = strangerAt(-50, 64, 5);
        player.getInventory().setItemInMainHand(new ItemStack(Material.IRON_SPEAR));

        new ItemUseListener(plugin, container, query, messages).onSwing(new PlayerArmSwingEvent(player, EquipmentSlot.HAND));

        assertFalse(player.hasCooldown(Material.IRON_SPEAR));
    }
}

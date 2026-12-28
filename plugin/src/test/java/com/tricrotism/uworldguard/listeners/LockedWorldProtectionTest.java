package com.tricrotism.uworldguard.listeners;

import com.sk89q.worldguard.domains.Association;
import com.sk89q.worldguard.protection.association.RegionAssociable;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.flags.Flag;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.flags.StateFlag;
import com.tricrotism.uworldguard.region.ApplicableRegionSet;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.wgcompat.UuidSubject;
import com.tricrotism.uworldguard.wgcompat.WrappedRegionSet;
import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.TreeType;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.*;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.ArrowMock;
import org.mockbukkit.mockbukkit.entity.ItemFrameMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.inventory.InventoryMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Everything harmful is refused in a world whose regions did not load, through the listeners the
 * plugin registers and the events the server fires. Each case also runs in a loaded world without
 * regions, where nothing may be refused, so a case that would be refused anywhere proves nothing.
 */
class LockedWorldProtectionTest {

    private static final class Store implements RegionStore {
        volatile boolean broken = true;

        @Override
        public void load(final String worldName, final RegionManager manager) throws Exception {
            if (broken && "locked".equals(worldName)) {
                throw new IOException("damaged");
            }
        }

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    }

    private ServerMock server;
    private Plugin plugin;
    private WorldMock locked;
    private WorldMock open;
    private Store store;
    private RegionContainerImpl container;
    private PlayerMock player;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin("uWorldGuard");
        locked = server.addSimpleWorld("locked");
        open = server.addSimpleWorld("open");
        Files.createDirectories(plugin.getDataFolder().toPath());
        Files.writeString(plugin.getDataFolder().toPath().resolve("messages.yml"),
            "cooldown-seconds: 0\nmessages:\n  no-permission: \"region denial\"\n  world-locked: \"the world is locked\"\n");
        store = new Store();
        container = new RegionContainerImpl(plugin, store);
        container.loadAll();

        final RegionQuery query = container.createQuery();
        final MessageService messages = new MessageService(plugin);
        for (final org.bukkit.event.Listener listener : List.of(
            new BuildProtectionListener(query, messages, false), new PlacedBlocks(plugin, query, messages),
            new NaturalListener(query), new CropTrampleListener(query), new EntityListener(container, query),
            new PlayerStateListener(query, messages), new ItemUseListener(plugin, container, query, messages),
            new EndCrystalListener(query, messages), new WorkbenchListener(container, query, messages),
            new TravelListener(query), new PistonListener(container), new VehicleListener(query, messages),
            new InteractionListener(query, messages), new MachineListener(container, query, messages))) {
            server.getPluginManager().registerEvents(listener, plugin);
        }
        container.listenWhileLocked(new LockedWorldListener(container, messages));
        player = server.addPlayer();
    }

    @AfterEach
    void tearDown() {
        Bypass.clear(player.getUniqueId());
        MockBukkit.unmock();
    }

    private static Block block(final WorldMock world, final Material type) {
        final Block block = world.getBlockAt(5, 64, 5);
        block.setType(type);
        return block;
    }

    private static BlockState becoming(final Block block, final Material type) {
        final BlockState state = block.getState();
        state.setType(type);
        return state;
    }

    private static Location at(final WorldMock world) {
        return new Location(world, 5.5, 65, 5.5);
    }

    private <T extends Entity> T spawn(final WorldMock world, final Class<T> type) {
        return world.spawn(at(world), type);
    }

    private PlayerMock playerIn(final WorldMock world) {
        player.setLocation(at(world));
        return player;
    }

    private EntityDamageByEntityEvent hit(final Entity victim, final Entity damager) {
        return new EntityDamageByEntityEvent(damager, victim, EntityDamageEvent.DamageCause.ENTITY_ATTACK,
            DamageSource.builder(DamageType.GENERIC).build(), 4.0);
    }

    private static PlayerInteractEvent click(final Player player, final Block block, final Material item) {
        return new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, item.isAir() ? null : new ItemStack(item),
            block, BlockFace.UP, EquipmentSlot.HAND);
    }

    private static Inventory inventoryAt(final Block block) {
        return new InventoryMock(null, 27, InventoryType.CHEST) {
            @Override
            public Location getLocation() {
                return block.getLocation();
            }
        };
    }

    private Map<String, Function<WorldMock, Event>> harm() {
        final Map<String, Function<WorldMock, Event>> cases = new LinkedHashMap<>();
        cases.put("break a block", world -> new BlockBreakEvent(block(world, Material.STONE), playerIn(world)));
        cases.put("place a block", world -> {
            final Block placed = block(world, Material.STONE);
            return new BlockPlaceEvent(placed, placed.getState(), placed.getRelative(BlockFace.DOWN),
                new ItemStack(Material.STONE), playerIn(world), true, EquipmentSlot.HAND);
        });
        cases.put("empty a lava bucket", world -> {
            final Block to = block(world, Material.AIR);
            return new PlayerBucketEmptyEvent(playerIn(world), to, to.getRelative(BlockFace.DOWN), BlockFace.UP,
                Material.LAVA_BUCKET, new ItemStack(Material.BUCKET), EquipmentSlot.HAND);
        });
        cases.put("open a chest", world -> click(playerIn(world), block(world, Material.CHEST), Material.AIR));
        cases.put("open a door", world -> click(playerIn(world), block(world, Material.OAK_DOOR), Material.AIR));
        cases.put("till with a hoe", world -> click(playerIn(world), block(world, Material.DIRT), Material.IRON_HOE));
        cases.put("use an anvil", world -> click(playerIn(world), block(world, Material.ANVIL), Material.AIR));
        cases.put("step on farmland", world -> new PlayerInteractEvent(playerIn(world), Action.PHYSICAL, null,
            block(world, Material.FARMLAND), BlockFace.SELF));
        cases.put("open a chest minecart", world -> new PlayerInteractEntityEvent(playerIn(world),
            spawn(world, org.bukkit.entity.minecart.StorageMinecart.class), EquipmentSlot.HAND));
        cases.put("turn an item frame", world -> {
            final ItemFrameMock frame = new ItemFrameMock(server, UUID.randomUUID());
            frame.setLocation(at(world));
            return new PlayerInteractEntityEvent(playerIn(world), frame, EquipmentSlot.HAND);
        });
        cases.put("break an item frame", world -> {
            final ItemFrameMock frame = new ItemFrameMock(server, UUID.randomUUID());
            frame.setLocation(at(world));
            return new HangingBreakByEntityEvent(frame, playerIn(world), org.bukkit.event.hanging.HangingBreakEvent.RemoveCause.ENTITY);
        });
        cases.put("place an armor stand", world -> new EntityPlaceEvent(spawn(world, ArmorStand.class), playerIn(world),
            block(world, Material.STONE), BlockFace.UP, EquipmentSlot.HAND));
        cases.put("break a boat", world -> new VehicleDestroyEvent(spawn(world, org.bukkit.entity.boat.OakBoat.class), playerIn(world)));
        cases.put("hit a cow", world -> hit(spawn(world, Cow.class), playerIn(world)));
        cases.put("hit a villager", world -> hit(spawn(world, Villager.class), playerIn(world)));
        cases.put("hit a player", world -> {
            final PlayerMock victim = server.addPlayer();
            victim.setLocation(at(world));
            return hit(victim, playerIn(world));
        });
        cases.put("shoot a player", world -> {
            final PlayerMock victim = server.addPlayer();
            victim.setLocation(at(world));
            final ArrowMock arrow = new ArrowMock(server, UUID.randomUUID());
            arrow.setShooter(playerIn(world));
            return hit(victim, arrow);
        });
        cases.put("a zombie hits a player", world -> hit(playerIn(world), spawn(world, Zombie.class)));
        cases.put("light a fire", world -> new BlockIgniteEvent(block(world, Material.AIR),
            BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL, playerIn(world)));
        cases.put("lightning lights a fire", world -> new BlockIgniteEvent(block(world, Material.AIR),
            BlockIgniteEvent.IgniteCause.LIGHTNING, (Entity) null));
        cases.put("an explosion lights a fire", world -> new BlockIgniteEvent(block(world, Material.AIR),
            BlockIgniteEvent.IgniteCause.EXPLOSION, (Entity) null));
        cases.put("fire spreads", world -> {
            final Block to = block(world, Material.AIR);
            final Block fire = to.getRelative(BlockFace.EAST);
            fire.setType(Material.FIRE);
            return new BlockSpreadEvent(to, fire, becoming(to, Material.FIRE));
        });
        cases.put("vines spread", world -> {
            final Block to = block(world, Material.AIR);
            final Block vine = to.getRelative(BlockFace.EAST);
            vine.setType(Material.VINE);
            return new BlockSpreadEvent(to, vine, becoming(to, Material.VINE));
        });
        cases.put("fire burns a block", world -> new BlockBurnEvent(block(world, Material.OAK_PLANKS), null));
        cases.put("water flows", world -> new BlockFromToEvent(block(world, Material.WATER), BlockFace.EAST));
        cases.put("lava flows", world -> new BlockFromToEvent(block(world, Material.LAVA), BlockFace.EAST));
        cases.put("water flows out of a waterlogged slab", world ->
            new BlockFromToEvent(block(world, Material.OAK_SLAB), BlockFace.EAST));
        cases.put("concrete powder sets", world -> {
            final Block powder = block(world, Material.WHITE_CONCRETE_POWDER);
            return new BlockFormEvent(powder, becoming(powder, Material.WHITE_CONCRETE));
        });
        cases.put("ice melts", world -> {
            final Block ice = block(world, Material.ICE);
            return new BlockFadeEvent(ice, becoming(ice, Material.WATER));
        });
        cases.put("grass dies", world -> {
            final Block grass = block(world, Material.GRASS_BLOCK);
            return new BlockFadeEvent(grass, becoming(grass, Material.DIRT));
        });
        cases.put("leaves decay", world -> new LeavesDecayEvent(block(world, Material.OAK_LEAVES)));
        cases.put("crops grow", world -> {
            final Block wheat = block(world, Material.WHEAT);
            return new BlockGrowEvent(wheat, wheat.getState());
        });
        cases.put("a tree grows", world -> {
            final Block log = block(world, Material.AIR);
            return new StructureGrowEvent(log.getLocation(), TreeType.TREE, false, null,
                new ArrayList<>(List.of(becoming(log, Material.OAK_LOG))));
        });
        cases.put("bone meal nobody holds", world -> {
            final Block grass = block(world, Material.AIR);
            return new BlockFertilizeEvent(grass, null, new ArrayList<>(List.of(becoming(grass, Material.SHORT_GRASS))));
        });
        cases.put("a piston pushes", world -> new BlockPistonExtendEvent(block(world, Material.PISTON),
            List.of(world.getBlockAt(6, 64, 5)), BlockFace.EAST));
        cases.put("a piston pushes nothing", world ->
            new BlockPistonExtendEvent(block(world, Material.PISTON), List.of(), BlockFace.EAST));
        cases.put("a piston pulls", world -> new BlockPistonRetractEvent(block(world, Material.STICKY_PISTON),
            List.of(world.getBlockAt(7, 64, 5)), BlockFace.WEST));
        cases.put("a hopper pulls", world -> {
            final Inventory hopper = inventoryAt(world.getBlockAt(5, 63, 5));
            return new InventoryMoveItemEvent(inventoryAt(block(world, Material.CHEST)), new ItemStack(Material.DIAMOND),
                hopper, false);
        });
        cases.put("a dispenser throws", world -> new BlockDispenseEvent(block(world, Material.DISPENSER),
            new ItemStack(Material.ARROW), new Vector()));
        cases.put("tnt is lit", world -> new TNTPrimeEvent(block(world, Material.TNT),
            TNTPrimeEvent.PrimeCause.PLAYER, playerIn(world), null));
        cases.put("a sponge soaks water up", world -> new SpongeAbsorbEvent(block(world, Material.SPONGE), new ArrayList<>()));
        cases.put("an enderman takes a block", world -> new EntityChangeBlockEvent(spawn(world, Enderman.class),
            block(world, Material.GRASS_BLOCK), Material.AIR.createBlockData()));
        cases.put("a sheep eats grass", world -> new EntityChangeBlockEvent(spawn(world, Sheep.class),
            block(world, Material.GRASS_BLOCK), Material.DIRT.createBlockData()));
        cases.put("sand starts to fall", world -> new EntityChangeBlockEvent(spawn(world, FallingBlock.class),
            block(world, Material.SAND), Material.AIR.createBlockData()));
        cases.put("an arrow breaks a pot", world -> {
            final ArrowMock arrow = new ArrowMock(server, UUID.randomUUID());
            arrow.setShooter(playerIn(world));
            return new EntityChangeBlockEvent(arrow, block(world, Material.DECORATED_POT), Material.AIR.createBlockData());
        });
        cases.put("a blast pushes a cow", world -> new EntityPushedByEntityAttackEvent(spawn(world, Cow.class),
            EntityKnockbackEvent.Cause.EXPLOSION, spawn(world, WindCharge.class), new Vector()));
        return cases;
    }

    private boolean refused(final Event event) {
        server.getPluginManager().callEvent(event);
        return event instanceof final PlayerInteractEvent click && click.getAction() == Action.RIGHT_CLICK_BLOCK
            ? click.useInteractedBlock() == Event.Result.DENY : ((Cancellable) event).isCancelled();
    }

    @TestFactory
    Stream<DynamicTest> everythingHarmfulIsRefusedOnlyWhereTheRegionsAreMissing() {
        return harm().entrySet().stream().map(entry -> DynamicTest.dynamicTest(entry.getKey(), () -> {
            assertFalse(refused(entry.getValue().apply(open)), "refused in a loaded world too");
            assertTrue(refused(entry.getValue().apply(locked)), "got through in the locked world");
        }));
    }

    private void onlyTheLockdown() {
        HandlerList.unregisterAll(plugin);
        new LockdownListener(plugin).register();
    }

    /**
     * After a start that failed the lockdown stands alone, in every world, whatever its regions are.
     */
    @TestFactory
    Stream<DynamicTest> theLockdownRefusesAllOfItOnItsOwn() {
        onlyTheLockdown();
        return harm().entrySet().stream().map(entry -> DynamicTest.dynamicTest(entry.getKey(), () ->
            assertTrue(refused(entry.getValue().apply(open)), "got through the lockdown")));
    }

    @Test
    void theLockdownLeavesPlayersFreeToGoAndStaffWithBypassToWork() {
        onlyTheLockdown();
        assertEquals(0, blastsLeft(open, Creeper.class));
        assertEquals(0, blastsLeft(open, null));
        assertFalse(refused(new PlayerTeleportEvent(playerIn(open), at(open), at(locked),
            PlayerTeleportEvent.TeleportCause.ENDER_PEARL)));
        assertFalse(refused(new PlayerMoveEvent(player, at(open), at(open).add(1, 0, 0))));
        assertFalse(refused(new PlayerCommandPreprocessEvent(player, "/spawn")));
        assertFalse(refused(hit(spawn(open, Zombie.class), player)), "monsters may be fought");
        assertFalse(refused(new EntityChangeBlockEvent(spawn(open, FallingBlock.class), block(open, Material.AIR),
            Material.SAND.createBlockData())), "a falling block lands");

        player.addAttachment(plugin, Bypass.NODE, true);
        assertTrue(Bypass.toggle(player));
        for (final String action : List.of("break a block", "place a block", "open a chest", "hit a cow",
            "empty a lava bucket", "break an item frame", "place an armor stand", "break a boat", "light a fire")) {
            assertFalse(refused(harm().get(action).apply(open)), action);
        }
    }

    private int blastsLeft(final WorldMock world, final Class<? extends Entity> source) {
        final List<Block> blocks = new ArrayList<>();
        for (int x = 0; x < 6; x++) {
            blocks.add(world.getBlockAt(x, 64, 0));
        }
        if (source == null) {
            final Block bed = block(world, Material.RED_BED);
            server.getPluginManager().callEvent(new BlockExplodeEvent(bed, bed.getState(), blocks, 1.0F, ExplosionResult.DESTROY));
        } else {
            server.getPluginManager().callEvent(
                new EntityExplodeEvent(spawn(world, source), at(world), blocks, 1.0F, ExplosionResult.DESTROY));
        }
        return blocks.size();
    }

    @Test
    void noExplosionBreaksAnything() {
        for (final Class<? extends Entity> source : List.of(Creeper.class, Wither.class, EnderCrystal.class)) {
            assertEquals(6, blastsLeft(open, source), source.getSimpleName());
            assertEquals(0, blastsLeft(locked, source), source.getSimpleName());
        }
        assertEquals(6, blastsLeft(open, null));
        assertEquals(0, blastsLeft(locked, null));
    }

    private String told() {
        final Component message = player.nextComponentMessage();
        return message == null ? "nothing" : PlainTextComponentSerializer.plainText().serialize(message);
    }

    @Test
    void arefusedPlayerIsToldTheWorldIsLocked() {
        for (final String action : List.of("break a block", "place a block", "open a chest", "hit a player", "hit a cow",
            "empty a lava bucket", "light a fire", "open a chest minecart")) {
            while (player.nextComponentMessage() != null) {
                continue;
            }
            refused(harm().get(action).apply(locked));
            if (!"hit a cow".equals(action)) {
                assertEquals("the world is locked", told(), action);
            }
        }
    }

    @Test
    void playersCanStillMoveLeaveAndTalk() {
        final ApplicableRegionSet set = container.createQuery().getApplicableRegions(locked, 5, 64, 5);
        final UUID id = player.getUniqueId();
        for (final StateFlag flag : List.of(Flags.ENTRY, Flags.EXIT, Flags.EXIT_VIA_TELEPORT, Flags.ENDERPEARL,
            Flags.CHORUS_TELEPORT, Flags.NETHER_PORTALS, Flags.GLIDE, Flags.SEND_CHAT, Flags.RECEIVE_CHAT,
            Flags.ITEM_DROP, Flags.ITEM_PICKUP)) {
            assertTrue(set.testState(flag, id), flag.getName());
        }
        assertFalse(refused(new PlayerTeleportEvent(playerIn(locked), at(locked), at(open),
            PlayerTeleportEvent.TeleportCause.ENDER_PEARL)));
    }

    @Test
    void whatHarmsNothingStillHappens() {
        final Block fire = block(locked, Material.FIRE);
        assertFalse(refused(new BlockFadeEvent(fire, becoming(fire, Material.AIR))), "fire burns out");
        assertFalse(refused(new EntityChangeBlockEvent(spawn(locked, FallingBlock.class), block(locked, Material.AIR),
            Material.SAND.createBlockData())), "a falling block lands");
    }

    @Test
    void staffWithBypassOnCanWork() {
        player.addAttachment(plugin, Bypass.NODE, true);
        assertTrue(Bypass.toggle(player));
        for (final String action : List.of("break a block", "place a block", "open a chest", "hit a cow",
            "empty a lava bucket", "break an item frame", "place an armor stand", "break a boat")) {
            assertFalse(refused(harm().get(action).apply(locked)), action);
        }
    }

    @Test
    void theExtraListenerIsGoneOnceEveryWorldIsLoaded() {
        final int whileLocked = HandlerList.getRegisteredListeners(plugin).size();
        store.broken = false;
        container.retryLocked((world, reason) -> assertNull(reason, world));
        server.getScheduler().performTicks(2);
        server.getScheduler().waitAsyncTasksFinished();

        assertFalse(container.get(locked).isLocked());
        assertTrue(HandlerList.getRegisteredListeners(plugin).stream()
            .noneMatch(registered -> registered.getListener() instanceof LockedWorldListener));
        assertTrue(HandlerList.getRegisteredListeners(plugin).size() < whileLocked);
        for (final Map.Entry<String, Function<WorldMock, Event>> entry : harm().entrySet()) {
            assertFalse(refused(entry.getValue().apply(locked)), entry.getKey());
        }
    }

    /**
     * A flag added later is denied in a locked world unless somebody decides otherwise.
     */
    @Test
    void everyProtectiveFlagIsDeniedForThoseWhoAsk() {
        final ApplicableRegionSet set = container.createQuery().getApplicableRegions(locked, 5, 64, 5);
        int denied = 0;
        for (final Flag<?> flag : Flags.uwgBuiltIns()) {
            if (flag instanceof final StateFlag state && set.queryState(state) == State.DENY) {
                assertTrue(container.anyRegionUses(flag) || state.getDefault() == State.DENY, flag.getName());
                denied++;
            }
        }
        assertTrue(denied > 60, denied + " flags");
        assertTrue(container.anyClaims());
        assertTrue(container.anyRules());
        assertFalse(set.isEmpty(), "a plugin that takes an empty set for wilderness");
        assertFalse(container.get(locked).getRegionsIntersecting(
            com.tricrotism.uworldguard.util.BlockVector3.at(0, 0, 0),
            com.tricrotism.uworldguard.util.BlockVector3.at(400, 90, 400)).isEmpty(), "a claim check");
    }

    @Test
    void thePluginsAskingThroughWorldGuardAreRefused() {
        record Subject(UUID uwgUuid) implements RegionAssociable, UuidSubject {
            @Override
            public Association getAssociation(final List<ProtectedRegion> regions) {
                throw new AssertionError("answered by the engine");
            }
        }
        final RegionManager manager = container.get(locked);
        final WrappedRegionSet set = WrappedRegionSet.of(manager.getApplicableRegions(5, 64, 5), manager);
        final RegionAssociable stranger = new Subject(player.getUniqueId());

        for (final com.sk89q.worldguard.protection.flags.StateFlag flag : List.of(
            com.sk89q.worldguard.protection.flags.Flags.BUILD, com.sk89q.worldguard.protection.flags.Flags.BLOCK_BREAK,
            com.sk89q.worldguard.protection.flags.Flags.BLOCK_PLACE, com.sk89q.worldguard.protection.flags.Flags.CHEST_ACCESS,
            com.sk89q.worldguard.protection.flags.Flags.PVP, com.sk89q.worldguard.protection.flags.Flags.TNT)) {
            assertFalse(set.testState(stranger, flag), flag.getName());
            assertFalse(com.sk89q.worldguard.protection.regions.RegionQuery.uwgTestBuild(set, stranger, flag), flag.getName());
        }
        assertFalse(com.sk89q.worldguard.protection.regions.RegionQuery.uwgTestBuild(set, stranger));
        assertTrue(set.testState(stranger, com.sk89q.worldguard.protection.flags.Flags.ENTRY));
        assertTrue(set.size() > 0);
    }
}

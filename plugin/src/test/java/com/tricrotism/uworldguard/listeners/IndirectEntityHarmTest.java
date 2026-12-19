package com.tricrotism.uworldguard.listeners;

import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.region.ProtectedCuboidRegion;
import com.tricrotism.uworldguard.region.RegionContainerImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.region.RegionQuery;
import com.tricrotism.uworldguard.storage.RegionStore;
import com.tricrotism.uworldguard.util.BlockVector3;
import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import org.bukkit.Location;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.*;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Harm that reaches a claim's players and animals without a direct hit from someone allowed there:
 * TNT and TNT minecarts against {@code tnt}, wind charge bursts, and harmful splash and lingering
 * potions against {@code damage-animals}. The claim spans x 16..31, the wilderness is x 40 and beyond.
 */
class IndirectEntityHarmTest {

    private static final RegionStore NO_STORE = new RegionStore() {
        @Override
        public void load(final String worldName, final RegionManager manager) {}

        @Override
        public void save(final String worldName, final RegionManager manager) {}
    };

    private static final double CLAIM = 20.5;
    private static final double WILD = 40.5;

    private ServerMock server;
    private WorldMock world;
    private EntityListener listener;
    private RegionQuery query;
    private ProtectedCuboidRegion claim;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        final RegionContainerImpl container = new RegionContainerImpl(MockBukkit.createMockPlugin("uWorldGuard"), NO_STORE);
        container.loadAll();
        query = container.createQuery();
        listener = new EntityListener(container, query);
        final RegionManager manager = container.get(world);
        assertNotNull(manager);
        claim = new ProtectedCuboidRegion("farm", BlockVector3.at(16, 0, 0), BlockVector3.at(31, 255, 31));
        manager.addRegion(claim);
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private Location at(final double x) {
        return new Location(world, x, 64, 8.5);
    }

    private <T extends Entity> T place(final T entity, final double x) {
        entity.teleport(at(x));
        return entity;
    }

    private PlayerMock playerAt(final double x) {
        final PlayerMock player = server.addPlayer();
        player.setLocation(at(x));
        return player;
    }

    private CowMock cowAt(final double x) {
        return place(new CowMock(server, UUID.randomUUID()), x);
    }

    @SuppressWarnings("removal")
    private boolean blastCancelled(final Entity damager, final Entity victim) {
        final EntityDamageByEntityEvent event = new EntityDamageByEntityEvent(damager, victim,
            EntityDamageEvent.DamageCause.ENTITY_EXPLOSION, DamageSource.builder(DamageType.EXPLOSION).build(), 6.0);
        listener.onEntityDamage(event);
        return event.isCancelled();
    }

    private ExplosiveMinecartMock tntCart() {
        return place(new ExplosiveMinecartMock(server, UUID.randomUUID()), WILD);
    }

    private TNTPrimedMock primedTnt() {
        return place(new TNTPrimedMock(server, UUID.randomUUID()) {}, WILD);
    }

    @Test
    void aTntMinecartOutsideATntDenyRegionCannotHurtAPlayerInside() {
        claim.setFlag(Flags.TNT, State.DENY);

        assertTrue(blastCancelled(tntCart(), playerAt(CLAIM)));
        assertFalse(blastCancelled(tntCart(), playerAt(WILD)));
    }

    @Test
    void primedTntOutsideATntDenyRegionCannotHurtAPlayerInside() {
        claim.setFlag(Flags.TNT, State.DENY);

        assertTrue(blastCancelled(primedTnt(), playerAt(CLAIM)));
        assertFalse(blastCancelled(primedTnt(), playerAt(WILD)));
    }

    @Test
    void tntDenyProtectsAnimals() {
        claim.setFlag(Flags.TNT, State.DENY);

        assertTrue(blastCancelled(tntCart(), cowAt(CLAIM)));
        assertFalse(blastCancelled(tntCart(), cowAt(WILD)));
    }

    /**
     * A wind charge bursting at the victim and pushing it, as Paper reports it.
     */
    private boolean pushCancelled(final Entity pusher, final Entity victim) {
        return pushAfter(place(new WindChargeMock(server, UUID.randomUUID()), victim.getX()), pusher, victim);
    }

    /**
     * {@code exploding} primes on this thread, then its blast pushes the victim in {@code pusher}'s name.
     */
    private boolean pushAfter(final Entity exploding, final Entity pusher, final Entity victim) {
        listener.onExplosionPrime(new ExplosionPrimeEvent(exploding, 1.2f, false));
        final EntityPushedByEntityAttackEvent event = new EntityPushedByEntityAttackEvent(
            victim, EntityKnockbackEvent.Cause.EXPLOSION, pusher, new Vector(1, 0, 0));
        listener.onWindChargePush(event);
        return event.isCancelled();
    }

    @Test
    void aStrangersOwnTntPushingACowIsNotAWindCharge() {
        final PlayerMock stranger = playerAt(WILD);
        final CowMock cow = cowAt(CLAIM);

        assertFalse(pushAfter(place(new TNTPrimedMock(server, UUID.randomUUID()) {}, CLAIM), stranger, cow));
    }

    @Test
    void aBurstThatCannotReachTheCowIsNotWhatPushedIt() {
        final PlayerMock stranger = playerAt(WILD);

        assertFalse(pushAfter(place(new WindChargeMock(server, UUID.randomUUID()), WILD), stranger, cowAt(CLAIM)));
    }

    @Test
    void aStrangersWindChargeCannotPushACowOutOfAClaim() {
        final PlayerMock stranger = playerAt(WILD);

        assertTrue(pushCancelled(stranger, cowAt(CLAIM)));
        assertFalse(pushCancelled(stranger, cowAt(WILD)));
    }

    @Test
    void aMemberMayPushTheirOwnCow() {
        final PlayerMock member = playerAt(CLAIM);
        claim.getMembers().addPlayer(member.getUniqueId());

        assertFalse(pushCancelled(member, cowAt(CLAIM)));
    }

    @Test
    void windChargeAllowOpensTheClaimToAnyonesCharge() {
        claim.setFlag(Flags.WIND_CHARGE, State.ALLOW);

        assertFalse(pushCancelled(playerAt(WILD), cowAt(CLAIM)));
    }

    @Test
    void anUnthrownChargeOutsideTheClaimCannotPushItsCows() {
        final WindChargeMock charge = place(new WindChargeMock(server, UUID.randomUUID()), WILD);

        assertTrue(pushAfter(charge, charge, cowAt(CLAIM)));
    }

    private boolean mayBreakIce(final Entity entity) {
        return CropTrampleListener.mayBreakBrittleIce(query, world.getBlockAt(20, 64, 8), entity);
    }

    @Test
    void brittleIceIsMissingBefore264() {
        assertNull(CropTrampleListener.BRITTLE_ICE);
    }

    @Test
    void aStrangerCannotBreakAClaimsBrittleIceOnFootOrRiding() {
        final PlayerMock stranger = playerAt(CLAIM);
        final CowMock mount = cowAt(CLAIM);
        mount.addPassenger(stranger);

        assertFalse(mayBreakIce(stranger));
        assertFalse(mayBreakIce(mount));
    }

    @Test
    void aMemberMayBreakTheirOwnBrittleIce() {
        final PlayerMock member = playerAt(CLAIM);
        claim.getMembers().addPlayer(member.getUniqueId());

        assertTrue(mayBreakIce(member));
    }

    @Test
    void aMobFromOutsideCannotBreakAClaimsBrittleIceButOneInsideMay() {
        assertFalse(mayBreakIce(cowAt(WILD)));
        assertTrue(mayBreakIce(cowAt(CLAIM)));
    }

    @Test
    void deniedBlockBreakStopsEveryoneBreakingBrittleIce() {
        claim.setFlag(Flags.BLOCK_BREAK, State.DENY);
        final PlayerMock member = playerAt(CLAIM);
        claim.getMembers().addPlayer(member.getUniqueId());

        assertFalse(mayBreakIce(cowAt(CLAIM)));
        assertFalse(mayBreakIce(cowAt(WILD)));
        assertFalse(mayBreakIce(member));
    }

    private double splash(final PlayerMock thrower, final LivingEntity victim, final PotionEffectType type) {
        final SplashPotionMock potion = place(new SplashPotionMock(server, UUID.randomUUID()), WILD);
        potion.setShooter(thrower);
        final PotionMeta meta = potion.getPotionMeta();
        meta.addCustomEffect(new PotionEffect(type, 200, 0), true);
        potion.setPotionMeta(meta);
        final Map<LivingEntity, Double> affected = new HashMap<>();
        affected.put(victim, 1.0);
        final PotionSplashEvent event = new PotionSplashEvent(potion, null, null, null, affected);
        listener.onPotionSplash(event);
        return event.getIntensity(victim);
    }

    @Test
    void aStrangersPoisonCannotReachACowInAClaim() {
        final PlayerMock stranger = playerAt(WILD);

        assertEquals(0.0, splash(stranger, cowAt(CLAIM), PotionEffectType.POISON));
        assertEquals(1.0, splash(stranger, cowAt(WILD), PotionEffectType.POISON));
    }

    @Test
    void aStrangersHealingStillReachesACowInAClaim() {
        assertEquals(1.0, splash(playerAt(WILD), cowAt(CLAIM), PotionEffectType.REGENERATION));
    }

    @Test
    void aMembersPoisonReachesTheirOwnCow() {
        final PlayerMock member = playerAt(CLAIM);
        claim.getMembers().addPlayer(member.getUniqueId());

        assertEquals(1.0, splash(member, cowAt(CLAIM), PotionEffectType.POISON));
    }

    @Test
    void aStrangersLingeringCloudDropsCowsInAClaim() {
        final CowMock inside = cowAt(CLAIM);
        final CowMock outside = cowAt(WILD);
        final AreaEffectCloudMock cloud = place(new AreaEffectCloudMock(server, UUID.randomUUID()), WILD);
        cloud.setSource(playerAt(WILD));
        cloud.addCustomEffect(new PotionEffect(PotionEffectType.SLOWNESS, 200, 0), true);
        final AreaEffectCloudApplyEvent event =
            new AreaEffectCloudApplyEvent(cloud, new ArrayList<>(List.of(inside, outside)));

        listener.onCloudApply(event);

        assertFalse(event.getAffectedEntities().contains(inside), "the cow in the claim");
        assertTrue(event.getAffectedEntities().contains(outside), "the cow beyond it");
    }
}

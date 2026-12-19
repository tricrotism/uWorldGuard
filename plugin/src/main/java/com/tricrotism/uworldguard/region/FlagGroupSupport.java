package com.tricrotism.uworldguard.region;

import com.tricrotism.uworldguard.flags.Flag;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import org.jspecify.annotations.NullMarked;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which flags actually honour a {@code <flag>-group} qualifier today.
 *
 * <p>A group only takes effect where the enforcing listener knows who is acting. Player-driven flags
 * do. Environmental ones (explosions, block spread, chunk unload) have no player to judge, so a
 * qualifier on them is stored and round-trips but is evaluated as "non-member", which for a
 * {@code deny} means it applies to everyone, stricter than the author intended.
 *
 * <p>That silent over-restriction is exactly the migration failure this class exists to surface, so
 * the qualifier is never dropped; it is reported instead. Keep {@link #HONOURED} in step with the
 * listeners: a flag belongs here only once its enforcement passes a subject.
 */
@NullMarked
public final class FlagGroupSupport {

    private static final Set<Flag<?>> HONOURED = Set.of(
        // Player-specific values and per-region crossing effects
        Flags.GAME_MODE, Flags.WALK_SPEED, Flags.FLY_SPEED, Flags.FLY,
        Flags.DISABLE_COLLISION, Flags.CHAT_PREFIX, Flags.CHAT_SUFFIX, Flags.HIDE_PLAYERS,
        Flags.GREETING, Flags.GREETING_TITLE, Flags.FAREWELL, Flags.FAREWELL_TITLE,
        Flags.COMMAND_ON_ENTRY, Flags.CONSOLE_COMMAND_ON_ENTRY,
        Flags.COMMAND_ON_EXIT, Flags.CONSOLE_COMMAND_ON_EXIT,
        Flags.PLAY_SOUNDS, Flags.TELEPORT_ON_ENTRY, Flags.TELEPORT_ON_EXIT,
        Flags.NOTIFY_ENTER, Flags.NOTIFY_LEAVE,
        Flags.ENTRY_MIN_LEVEL, Flags.ENTRY_MAX_LEVEL, Flags.PLAYER_COUNT_LIMIT,
        Flags.ENTRY_DENY_MESSAGE, Flags.EXIT_DENY_MESSAGE, Flags.EXIT_OVERRIDE,
        Flags.HEAL_AMOUNT, Flags.HEAL_DELAY, Flags.HEAL_MIN_HEALTH, Flags.HEAL_MAX_HEALTH,
        Flags.FEED_AMOUNT, Flags.FEED_DELAY, Flags.MIN_FOOD, Flags.MAX_FOOD,
        Flags.TIME_LOCK, Flags.WEATHER_LOCK, Flags.GIVE_EFFECTS, Flags.BLOCKED_EFFECTS,
        Flags.KEEP_INVENTORY, Flags.KEEP_EXP, Flags.RESPAWN_LOCATION, Flags.JOIN_LOCATION,
        Flags.INVINCIBLE, Flags.GODMODE, Flags.DISABLE_THROW, Flags.DISABLE_COMPLETELY,
        Flags.DENY_ITEM_DROPS, Flags.DENY_ITEM_PICKUP, Flags.BLOCKED_CMDS, Flags.ALLOWED_CMDS,
        Flags.TELEPORT, Flags.TELEPORT_MESSAGE,
        Flags.DENY_BLOCK_BREAK, Flags.ALLOW_BLOCK_BREAK, Flags.DENY_BLOCK_PLACE, Flags.ALLOW_BLOCK_PLACE,
        Flags.ALLOW_INTERACT, Flags.DENY_INTERACT, Flags.ALLOW_ENTITY_DAMAGE, Flags.CHAMBERED_ENDERPEARL,
        // ApplicableRegionSet.canBuild
        Flags.BUILD,
        // BuildProtectionListener.onBreak
        Flags.BLOCK_BREAK,
        // BuildProtectionListener.onPlace
        Flags.BLOCK_PLACE,
        // BuildProtectionListener.onInteract
        Flags.INTERACT,
        Flags.USE,
        // BuildProtectionListener.checkBucket
        Flags.BUCKET_FILL,
        Flags.BUCKET_EMPTY,
        // BuildProtectionListener.onPvp (judged against the attacker)
        Flags.PVP,
        // PlayerStateListener.onChestAccess
        Flags.CHEST_ACCESS,
        // PlayerStateListener.onItemDamage
        Flags.ITEM_DURABILITY,
        // TravelListener.onGlide
        Flags.GLIDE,
        // EntityListener.onEntityDamage (victim is the player)
        Flags.MOB_DAMAGE,
        // MovementListener crossing + containment sweep, and onMount
        Flags.ENTRY,
        // MovementListener crossing
        Flags.EXIT,
        // PlayerStateListener.onSleep
        Flags.SLEEP,
        // PlayerStateListener.onRide, and MovementListener.onMount for cushions
        Flags.RIDE,
        // PlayerStateListener.onDamage
        Flags.FALL_DAMAGE,
        // TravelListener.onPortal (the player-driven path)
        Flags.NETHER_PORTALS,
        // WorkbenchListener.onOpen
        Flags.PERMIT_WORKBENCHES,
        // WorkbenchListener.onCraft
        Flags.INVENTORY_CRAFT,
        // CropTrampleListener.onPlayerTrample / onEntityTrample
        Flags.CROP_TRAMPLE,
        Flags.EGG_TRAMPLE,
        // NaturalListener.onForm
        Flags.FROSTWALKER,
        // ItemUseListener.onTrade
        Flags.VILLAGER_TRADE,
        // EndCrystalListener.onPlace
        Flags.END_CRYSTAL_PLACE,
        // EndCrystalListener.onAttack
        Flags.END_CRYSTAL_INTERACT,
        // WorldEditFlagGuard.onEditSession
        Flags.WORLDEDIT,
        // InteractionListener.deny / denyAt
        Flags.SHEAR,
        Flags.LEASH,
        Flags.NAME_ENTITY,
        Flags.BUCKET_ENTITY,
        Flags.ARMOR_STAND_MANIPULATE,
        Flags.MANNEQUIN_MANIPULATE,
        Flags.FLOWER_POT,
        Flags.LECTERN,
        Flags.SIGN_EDIT,
        // VehicleListener
        Flags.VEHICLE_PLACE,
        Flags.VEHICLE_DESTROY,
        // EntityListener.onEntityDamage / onHangingBreak
        Flags.DAMAGE_ANIMALS,
        Flags.ENTITY_ITEM_FRAME_DESTROY,
        Flags.ENTITY_PAINTING_DESTROY,
        Flags.ENTITY_ARMOR_STAND_DESTROY,
        // InteractionListener.onItemFrame
        Flags.ITEM_FRAME_ROTATION,
        // MachineListener.onVault
        Flags.VAULT_USE,
        // PlayerStateListener.onChestAccess (the respawn-anchor branch)
        Flags.RESPAWN_ANCHORS,
        // ItemUseListener.onDrop / onPickup
        Flags.ITEM_DROP,
        Flags.ITEM_PICKUP,
        // PlayerStateListener.teleportRefused
        Flags.ENDERPEARL,
        Flags.CHORUS_TELEPORT,
        // PlayerStateListener.checkExitViaTeleport
        Flags.EXIT_VIA_TELEPORT,
        // PlayerStateListener regen and hunger handlers
        Flags.NATURAL_HEALTH_REGEN,
        Flags.NATURAL_HUNGER_DRAIN,
        // EntityListener breed, tame and raid handlers (player-caused path)
        Flags.BREED,
        Flags.TAME,
        Flags.RAID,
        // ItemUseListener wind charge handlers and EntityListener.mayHarm
        Flags.WIND_CHARGE,
        // WorkbenchListener and InteractFlags
        Flags.USE_ANVIL,
        // MachineListener enchanting table
        Flags.ENCHANT,
        // CropTrampleListener dripleaf
        Flags.USE_DRIPLEAF,
        // ItemUseListener goat horn
        Flags.GOAT_HORN
    );

    /**
     * One region's use of a group qualifier that will not behave as written.
     */
    public record Finding(String world, String region, String flag, RegionGroup group) {}

    private FlagGroupSupport() {}

    public static boolean honoursGroup(final Flag<?> flag) {
        return HONOURED.contains(flag);
    }

    /**
     * Every group qualifier in {@code manager} that its flag does not yet honour.
     */
    public static List<Finding> audit(final String world, final RegionManager manager) {
        final List<Finding> findings = new ArrayList<>();
        for (final ProtectedRegion region : manager.getRegions()) {
            for (final Map.Entry<Flag<?>, RegionGroup> entry : region.getFlagGroups().entrySet()) {
                if (entry.getValue() != RegionGroup.ALL && !honoursGroup(entry.getKey())) {
                    findings.add(new Finding(
                        world, region.getId(), entry.getKey().getName(), entry.getValue()));
                }
            }
        }
        return findings;
    }

    /**
     * Regions where {@code passthrough} is allowed — they take no part in build protection. Reported
     * at startup because the flag is newly honoured: a region carrying it now stops protecting, which
     * is correct WorldGuard behaviour but a change worth stating out loud rather than discovering.
     */
    public static List<String> passthroughRegions(final RegionManager manager) {
        final List<String> ids = new ArrayList<>();
        for (final ProtectedRegion region : manager.getRegions()) {
            if (region.getFlags().get(Flags.PASSTHROUGH) == State.ALLOW) {
                ids.add(region.getId());
            }
        }
        return ids;
    }
}

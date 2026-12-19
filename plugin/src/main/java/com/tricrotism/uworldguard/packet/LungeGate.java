package com.tricrotism.uworldguard.packet;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import org.jspecify.annotations.NullMarked;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Drops the Lunge push of a spear jab made while {@link PacketHooks#lungeBlocked} holds the player.
 *
 * <p>Vanilla applies the push on the server and sends it to the jabbing player as a velocity of
 * themselves. Up to 26.2 that goes out at the end of the tick, and from 26.3 at once while the jab is
 * handled, before the swing that follows it and with no Bukkit event. So the jab is caught here on its
 * way in, before the server sees it, and every velocity the player is sent of themselves in the next
 * {@link #WINDOW_NANOS} is dropped.
 *
 * <p>Both handlers run on Netty threads for every packet, so each returns on a packet type compare.
 */
@NullMarked final class LungeGate implements PacketListener {

    /**
     * Two ticks, so the end-of-tick velocity is caught without a later knockback.
     */
    private static final long WINDOW_NANOS = 100_000_000L;

    private final Map<UUID, Long> dropUntil = new ConcurrentHashMap<>();

    @Override
    public void onPacketReceive(final PacketReceiveEvent event) {
        if (event.getPacketType() != PacketType.Play.Client.PLAYER_DIGGING) {
            return;
        }
        final UUID id = event.getUser().getUUID();
        final long now = System.nanoTime();
        if (id != null && PacketHooks.lungeBlocked(id, now)
            && new WrapperPlayClientPlayerDigging(event).getAction() == DiggingAction.STAB) {
            dropUntil.put(id, now + WINDOW_NANOS);
        }
    }

    @Override
    public void onPacketSend(final PacketSendEvent event) {
        if (event.getPacketType() != PacketType.Play.Server.ENTITY_VELOCITY || dropUntil.isEmpty()) {
            return;
        }
        final User user = event.getUser();
        final UUID id = user.getUUID();
        final Long until = id == null ? null : dropUntil.get(id);
        if (until == null) {
            return;
        }
        if (System.nanoTime() - until >= 0) {
            dropUntil.remove(id, until);
        } else if (new WrapperPlayServerEntityVelocity(event).getEntityId() == user.getEntityId()) {
            event.setCancelled(true);
        }
    }

    @Override
    public void onUserDisconnect(final UserDisconnectEvent event) {
        final UUID id = event.getUser().getUUID();
        if (id != null) {
            dropUntil.remove(id);
        }
    }
}

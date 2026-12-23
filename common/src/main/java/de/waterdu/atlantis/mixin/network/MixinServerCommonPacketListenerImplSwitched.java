package de.waterdu.atlantis.mixin.network;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Drops the packets that code sends to a player after the server sent the packet that starts a reconfiguration. The
 * connection then has the configuration protocol, which cannot encode packets of the game, so one such packet
 * disconnects the player. Vanilla never reconfigures a player, so it does not guard against this.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class MixinServerCommonPacketListenerImplSwitched {

    @Shadow
    private boolean closed;

    @Unique
    private final Object atlantis$sendLock = new Object();

    /**
     * Sends a packet unless this is a game listener that went into a reconfiguration. The start packet itself and a
     * disconnect still go out. The send listener of a dropped packet gets {@link PacketSendListener#onSuccess()}, as
     * for a packet that an event listener canceled.
     * <p>
     * Vanilla sets {@code closed} before it sends the start packet. The check and the send hold one lock, so a packet
     * of another thread is either queued before the start packet or dropped. On the network thread, a packet is written
     * at once, thus before a start packet that is still queued, and needs no lock.
     *
     * @param connection the connection
     * @param packet the packet
     * @param listener the listener for the send result, or {@code null}
     * @param flush {@code true} to flush the channel
     * @param original the original send
     */
    @WrapOperation(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;Z)V"))
    private void atlantis$dropAfterSwitch(Connection connection, Packet<?> packet, @Nullable PacketSendListener listener, boolean flush, Operation<Void> original) {
        var channel = ((MixinConnectionChannel) connection).atlantis$getChannel();
        if (!((Object) this instanceof ServerGamePacketListenerImpl) || channel == null) {
            original.call(connection, packet, listener, flush);
            return;
        }

        if (channel.eventLoop().inEventLoop()) {
            if (this.atlantis$canSend(packet)) {
                original.call(connection, packet, listener, flush);
                return;
            }
        } else {
            synchronized (this.atlantis$sendLock) {
                if (this.atlantis$canSend(packet)) {
                    original.call(connection, packet, listener, flush);
                    return;
                }
            }
        }

        if (listener != null) {
            listener.onSuccess();
        }
    }

    /**
     * Checks if the client can still get a packet from this game listener.
     *
     * @param packet the packet
     * @return {@code true} before the reconfiguration, and for the start packet and a disconnect
     */
    @Unique
    private boolean atlantis$canSend(Packet<?> packet) {
        return !this.closed || packet.isTerminal() || packet instanceof ClientboundDisconnectPacket;
    }
}

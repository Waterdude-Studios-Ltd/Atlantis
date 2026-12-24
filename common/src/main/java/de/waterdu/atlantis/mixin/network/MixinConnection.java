package de.waterdu.atlantis.mixin.network;

import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.network.PacketInterceptEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.CancelledPacket;
import de.waterdu.atlantis.network.internal.decode.ItemPackets;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.network.internal.frame.FrameSlot;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.server.network.ServerPlayerConnection;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;

/**
 * Emits INTERCEPT_PACKET for packets that a player connection sends or handles. Listeners can change or cancel the
 * packet. It also gives each connection, on the server and on the client, the {@link FrameSlot} that holds its
 * {@link ConnectionFrames}, and drops the frame state when the connection handles its disconnection, in each phase. It
 * also tells {@link ItemPackets} the connection of the packets of a player.
 */
@Mixin(value = Connection.class)
public abstract class MixinConnection implements FrameConnection {

    @Shadow private PacketListener packetListener;
    @Shadow @Final private PacketFlow receiving;
    @Shadow private boolean disconnectionHandled;

    @Unique private final FrameSlot atlantis$frameSlot = new FrameSlot();

    /**
     * Gives the frame state of this connection, and makes it first if there is none.
     *
     * @return the state, or {@code null} after this connection handled its disconnection
     */
    @Override
    public @Nullable ConnectionFrames atlantis$frames() {
        return this.atlantis$frameSlot.get(this.receiving);
    }

    /**
     * Gives the frame state of this connection, if it has one.
     *
     * @return the state, or {@code null} if this connection has none or handled its disconnection
     */
    @Override
    public @Nullable ConnectionFrames atlantis$existingFrames() {
        return this.atlantis$frameSlot.peek();
    }

    /**
     * Drops the frame state after this connection handled its disconnection, and tells {@link RuntimeDimensionTypes}
     * on a server connection, so that it forgets the reconfiguration that this connection owns. This runs for a
     * connection in each phase, also for a player who leaves in the configuration phase, or before the client
     * acknowledged a reconfiguration, where {@code LOG_OUT} does not fire again.
     *
     * @param ci the callback info
     */
    @Inject(method = "handleDisconnection", at = @At("RETURN"))
    private void atlantis$dropFrames(CallbackInfo ci) {
        if (!this.disconnectionHandled) {
            return;
        }

        this.atlantis$frameSlot.drop();
        if (this.receiving == PacketFlow.SERVERBOUND) {
            RuntimeDimensionTypes.onConnectionClosed((Connection) (Object) this);
        }
    }

    /**
     * Makes the codec of the packets of a player in the game know this connection, for {@link ItemPackets}. The packet
     * decoder uses this codec, and so does NeoForge for a packet that came in parts.
     *
     * @param protocol the protocol of the packets that this connection gets
     * @param <T> the type of the listener that gets the packets
     * @return the protocol to use
     */
    @ModifyVariable(method = "setupInboundProtocol", at = @At("HEAD"), argsOnly = true)
    private <T extends PacketListener> ProtocolInfo<T> atlantis$limitItemPackets(ProtocolInfo<T> protocol) {
        return ItemPackets.limit(protocol, (Connection) (Object) this);
    }

    /**
     * @author Water
     * @reason To handle packet interception.
     */
    @SuppressWarnings("unchecked")
    @Overwrite
    private static <T extends PacketListener> void genericsFtw(Packet<T> packet, PacketListener listener) {
        packet = (Packet<T>) atlantis$interceptPacketStatic(packet, listener);
        if (!atlantis$isPacketCancelled(packet)) {
            packet.handle((T) listener);
        }
    }

    /**
     * Replaces the packet to send with the packet from {@link #atlantis$interceptPacket}.
     *
     * @param packet the packet to send
     * @return the changed packet, or {@link CancelledPacket#INSTANCE} if a listener canceled it
     */
    @ModifyVariable(
            method = "doSendPacket",
            at = @At(value = "HEAD"),
            argsOnly = true
    )
    public Packet<?> modifyPacketB(Packet<?> packet) {
        return atlantis$interceptPacket(packet);
    }

    /**
     * Stops the send if the packet is {@link CancelledPacket#INSTANCE}. The listener of the send still gets
     * {@link PacketSendListener#onSuccess()}, as for a sent packet, because callers such as a disconnect close the
     * channel in it.
     *
     * @param packet the packet to send
     * @param listener the listener for the send result, or {@code null}
     * @param flush {@code true} to flush the channel
     * @param ci the callback info
     */
    @Inject(
            method = "doSendPacket",
            at = @At(value = "HEAD"),
            cancellable = true
    )
    public void onDoSendPacket(Packet<?> packet, PacketSendListener listener, boolean flush, CallbackInfo ci) {
        if (atlantis$isPacketCancelled(packet)) {
            ci.cancel();

            if (listener != null) {
                listener.onSuccess();
            }
        }
    }

    /**
     * Emits INTERCEPT_PACKET for this connection if its listener is a player connection.
     *
     * @param packet the packet
     * @return the changed packet, {@link CancelledPacket#INSTANCE} if a listener canceled it, or the same packet. A
     *     bundle is also checked packet by packet.
     */
    @Unique
    private Packet<?> atlantis$interceptPacket(Packet<?> packet) {
        if (this.packetListener instanceof ServerPlayerConnection spc) {
            var event = Mods.modLoader().event(UEvent.INTERCEPT_PACKET).emit(new PacketInterceptEventPayload((Connection) (Object) this, spc.getPlayer(), packet));
            if (event.cancelled()) {
                return CancelledPacket.INSTANCE;
            } else if (event.isPacketChanged()) {
                packet = event.packet();
            }

            if (packet instanceof ClientboundBundlePacket bundle) {
                return this.atlantis$interceptBundle(spc, bundle);
            }
        }
        return packet;
    }

    /**
     * Emits INTERCEPT_PACKET for each packet of a bundle, such as the packets that start to track an entity, and
     * makes the bundle again from the packets that are left. A bundle with no packets left is canceled.
     *
     * @param connection the player connection
     * @param bundle the bundle
     * @return the same bundle if no packet changed, a new bundle, or {@link CancelledPacket#INSTANCE}
     */
    @Unique
    @SuppressWarnings("unchecked")
    private Packet<?> atlantis$interceptBundle(ServerPlayerConnection connection, ClientboundBundlePacket bundle) {
        var packets = new ArrayList<Packet<? super ClientGamePacketListener>>();
        var changed = false;
        for (var sub : bundle.subPackets()) {
            var event = Mods.modLoader().event(UEvent.INTERCEPT_PACKET).emit(new PacketInterceptEventPayload((Connection) (Object) this, connection.getPlayer(), sub));
            if (event.cancelled()) {
                changed = true;
            } else if (event.isPacketChanged()) {
                changed = true;
                packets.add((Packet<? super ClientGamePacketListener>) event.packet());
            } else {
                packets.add(sub);
            }
        }

        if (!changed) {
            return bundle;
        }

        return packets.isEmpty() ? CancelledPacket.INSTANCE : new ClientboundBundlePacket(packets);
    }

    /**
     * Emits INTERCEPT_PACKET for a handled packet if the listener is a player connection. Gets the connection from the
     * packet listener of the player.
     *
     * @param packet the packet
     * @param listener the listener that handles the packet
     * @return the changed packet, {@link CancelledPacket#INSTANCE} if a listener canceled it, or the same packet
     */
    @Unique
    private static Packet<?> atlantis$interceptPacketStatic(Packet<?> packet, PacketListener listener) {
        if (listener instanceof ServerPlayerConnection spc) {
            var connection = ((MixinServerCommonPacketListenerImpl) (Object) spc.getPlayer().connection).atlantis$getConnection();
            var event = Mods.modLoader().event(UEvent.INTERCEPT_PACKET).emit(new PacketInterceptEventPayload(connection, spc.getPlayer(), packet));
            if (event.cancelled()) {
                return CancelledPacket.INSTANCE;
            } else if (event.isPacketChanged()) {
                return event.packet();
            }
        }
        return packet;
    }

    /**
     * Checks if the packet is {@link CancelledPacket#INSTANCE}.
     *
     * @param packet the packet
     * @return {@code true} if the packet is canceled
     */
    @Unique
    private static boolean atlantis$isPacketCancelled(Packet<?> packet) {
        return packet == CancelledPacket.INSTANCE;
    }
}

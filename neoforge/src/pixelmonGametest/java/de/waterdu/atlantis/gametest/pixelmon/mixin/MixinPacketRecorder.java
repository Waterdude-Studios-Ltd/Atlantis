package de.waterdu.atlantis.gametest.pixelmon.mixin;

import de.waterdu.atlantis.gametest.pixelmon.SentPackets;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Records each packet before the mixin of Pixelmon stops it. The low priority makes this injection run first.
 */
@Mixin(value = ServerCommonPacketListenerImpl.class, priority = 500)
public abstract class MixinPacketRecorder {

    /**
     * Records the packet.
     *
     * @param packet the packet
     * @param listener the listener for the end of the write
     * @param ci the callback
     */
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V", at = @At("HEAD"))
    private void atlantis$record(Packet<?> packet, PacketSendListener listener, CallbackInfo ci) {
        SentPackets.record((ServerCommonPacketListenerImpl) (Object) this, packet);
    }
}

package de.waterdu.atlantis.mixin.network;

import de.waterdu.atlantis.network.internal.Handshake;
import de.waterdu.atlantis.ui.internal.CreativeSlotGuard;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Gives the pongs of players in the game to {@link CreativeSlotGuard}, and the pongs of the configuration phase to
 * {@link Handshake}, which waits for the pong of its barrier ping. Vanilla does nothing with a pong, and handles it on
 * the network thread. NeoForge's configuration listener calls this method before it handles its own ping, and Fabric
 * injects into it without a cancel, so this sees every pong on both loaders.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class MixinServerCommonPacketListenerImplPong {

    /**
     * Passes the pong of a player in the game to the guard, and a pong in the configuration phase to the handshake.
     *
     * @param packet the pong
     * @param ci the callback info
     */
    @Inject(method = "handlePong", at = @At("HEAD"))
    private void atlantis$passPong(ServerboundPongPacket packet, CallbackInfo ci) {
        if ((Object) this instanceof ServerGamePacketListenerImpl game) {
            CreativeSlotGuard.pong(game.player, packet.getId());
        } else if ((Object) this instanceof ServerConfigurationPacketListenerImpl configuration) {
            Handshake.onPong(configuration, packet.getId());
        }
    }
}

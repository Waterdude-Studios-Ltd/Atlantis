package de.waterdu.atlantis.mixin.network;

import de.waterdu.atlantis.ui.internal.CreativeSlotGuard;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Gives the pongs of players to {@link CreativeSlotGuard}. Vanilla does nothing with a pong, and handles it on the
 * network thread.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class MixinServerCommonPacketListenerImplPong {

    /**
     * Passes the pong of a player in the game to the guard.
     *
     * @param packet the pong
     * @param ci the callback info
     */
    @Inject(method = "handlePong", at = @At("HEAD"))
    private void atlantis$passPong(ServerboundPongPacket packet, CallbackInfo ci) {
        if ((Object) this instanceof ServerGamePacketListenerImpl game) {
            CreativeSlotGuard.pong(game.player, packet.getId());
        }
    }
}

package de.waterdu.atlantis.mixin.level;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Starts the configuration of a player that Atlantis reconfigures for a runtime dimension type. When the client
 * acknowledges {@code switchToConfig()}, vanilla (and NeoForge and Fabric) only install a new configuration listener
 * and never call its {@code startConfiguration()}, because vanilla never reconfigures players itself. Without the
 * call, no configuration task runs and the client waits on the reconfiguring screen forever. It also hides the
 * "left the game" message of such a player.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class MixinServerGamePacketListenerImplReconfigure {

    @Shadow
    public ServerPlayer player;

    /**
     * Skips the "left the game" message of a player that Atlantis reconfigures, because the player does not leave; it
     * is placed in the world again when the configuration ends.
     *
     * @param playerList the player list
     * @param message the message
     * @param overlay {@code true} to show the message above the hotbar
     * @param original the original broadcast
     */
    @WrapOperation(method = "removePlayerFromWorld", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;broadcastSystemMessage(Lnet/minecraft/network/chat/Component;Z)V"))
    private void atlantis$hideReconfigurationLeave(PlayerList playerList, Component message, boolean overlay, Operation<Void> original) {
        if (!RuntimeDimensionTypes.isReconfiguring(this.player.getUUID())) {
            original.call(playerList, message, overlay);
        }
    }

    /**
     * Starts the new configuration listener if Atlantis reconfigures this player, also if the client answers after the
     * timeout of the reconfiguration, because it waits for the configuration as long as it is connected. Login starts
     * configuration on the network thread too, so this runs where the acknowledgement is handled.
     *
     * @param packet the acknowledgement
     * @param ci the callback
     */
    @Inject(method = "handleConfigurationAcknowledged", at = @At("TAIL"))
    private void atlantis$startReconfiguration(ServerboundConfigurationAcknowledgedPacket packet, CallbackInfo ci) {
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) this).atlantis$getConnection();
        if (!RuntimeDimensionTypes.isSwitched(this.player.getUUID(), connection)) {
            return;
        }

        if (connection.getPacketListener() instanceof ServerConfigurationPacketListenerImpl configuration) {
            configuration.startConfiguration();
        }
    }
}

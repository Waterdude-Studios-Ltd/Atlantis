package de.waterdu.atlantis.mixin.level.player;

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
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Starts the configuration of a player that Atlantis reconfigures for a runtime dimension type. When the client
 * acknowledges {@code switchToConfig()}, vanilla (and NeoForge and Fabric) only install a new configuration listener
 * and never call its {@code startConfiguration()}, because vanilla never reconfigures players itself. Without the
 * call, no configuration task runs and the client waits on the reconfiguring screen forever. It also hides the
 * "left the game" message of such a player, and does not tick the player after the switch.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class MixinServerGamePacketListenerImplReconfigure {

    @Shadow
    public ServerPlayer player;

    @Unique
    private final AtomicInteger atlantis$switchSteps = new AtomicInteger();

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
     * Does not tick a player who left the world for a reconfiguration, while the server waits for the acknowledgement
     * of the client. Such a tick could kick a player who was in the air for flying, and other mods would see a player
     * tick after the logout. Only the timeout of the client goes on.
     *
     * @param ci the callback
     */
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void atlantis$skipSwitchedPlayer(CallbackInfo ci) {
        var listener = (MixinServerCommonPacketListenerImpl) (Object) this;
        if (listener.atlantis$isClosed()) {
            listener.atlantis$keepConnectionAlive();
            ci.cancel();
        }
    }

    /**
     * Goes on with the reconfiguration after the server set up its outbound protocol, on the server thread.
     *
     * @param ci the callback
     */
    @Inject(method = "switchToConfig", at = @At("RETURN"))
    private void atlantis$afterSwitch(CallbackInfo ci) {
        this.atlantis$startAfterBothSteps();
    }

    /**
     * Goes on with the reconfiguration after the acknowledgement of the client, on the network thread.
     *
     * @param packet the acknowledgement
     * @param ci the callback
     */
    @Inject(method = "handleConfigurationAcknowledged", at = @At("TAIL"))
    private void atlantis$startReconfiguration(ServerboundConfigurationAcknowledgedPacket packet, CallbackInfo ci) {
        this.atlantis$startAfterBothSteps();
    }

    /**
     * Starts the new configuration listener if Atlantis reconfigures this player, also if the client answers after the
     * timeout of the reconfiguration, because it waits for the configuration as long as it is connected. The second
     * call does it: the acknowledgement can come before {@code switchToConfig()} set up the outbound protocol, and
     * nothing can be sent until then. The configuration starts at the pong of
     * {@link RuntimeDimensionTypes#startWhenClientIsReady}, on the network thread, as at a login.
     */
    @Unique
    private void atlantis$startAfterBothSteps() {
        if (this.atlantis$switchSteps.incrementAndGet() < 2) {
            return;
        }

        var connection = ((MixinServerCommonPacketListenerImpl) (Object) this).atlantis$getConnection();
        if (!RuntimeDimensionTypes.isSwitched(this.player.getUUID(), connection)) {
            return;
        }

        if (connection.getPacketListener() instanceof ServerConfigurationPacketListenerImpl configuration) {
            RuntimeDimensionTypes.startWhenClientIsReady(configuration);
        }
    }
}

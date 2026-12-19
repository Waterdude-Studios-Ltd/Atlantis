package de.waterdu.atlantis.mixin.level;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Records which runtime dimension types a client gets, at the moment the server sends it the registries during
 * configuration. A type that is added later, while the player is still in configuration, is then not counted as known.
 * Also tells {@link RuntimeDimensionTypes} when a connection closes in the configuration phase.
 */
@Mixin(ServerConfigurationPacketListenerImpl.class)
public abstract class MixinServerConfigurationPacketListenerImpl {

    @Shadow
    @Final
    private GameProfile gameProfile;

    /**
     * Records the current generation of runtime dimension types for the player, on the server thread, just before
     * the registries are sent.
     *
     * @param packet the packs that the client knows
     * @param ci the callback info
     */
    @Inject(method = "handleSelectKnownPacks", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/config/SynchronizeRegistriesTask;handleResponse(Ljava/util/List;Ljava/util/function/Consumer;)V"))
    private void atlantis$recordSentDimensionTypes(ServerboundSelectKnownPacks packet, CallbackInfo ci) {
        RuntimeDimensionTypes.onRegistriesSent(this.gameProfile.getId(), ((MixinServerCommonPacketListenerImpl) (Object) this).atlantis$getConnection());
    }

    /**
     * Tells {@link RuntimeDimensionTypes} that the connection closed in the configuration phase, so that it forgets
     * what the connection owns, such as the reconfiguration of the player.
     *
     * @param details the details of the disconnect
     * @param ci the callback info
     */
    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void atlantis$forgetConfiguration(DisconnectionDetails details, CallbackInfo ci) {
        RuntimeDimensionTypes.onConfigurationDisconnect(this.gameProfile.getId(), ((MixinServerCommonPacketListenerImpl) (Object) this).atlantis$getConnection());
    }
}

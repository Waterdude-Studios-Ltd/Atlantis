package de.waterdu.atlantis.mixin.level.player;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Makes a login that waits for a duplicate of its account also wait for a connection of the account that a
 * reconfiguration for a runtime dimension type took out of the world, until the close of that connection was handled.
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class MixinServerLoginPacketListenerImpl {

    /**
     * Counts a connection of the account in a reconfiguration as a player in the world.
     *
     * @param profile the profile of the account that logs in
     * @param cir the callback info, with {@code true} if a player of the account is in the world
     */
    @Inject(method = "isPlayerAlreadyInWorld", at = @At("RETURN"), cancellable = true)
    private void atlantis$waitForReconfiguringDuplicates(GameProfile profile, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && RuntimeDimensionTypes.hasSwitchedConnection(profile.getId())) {
            cir.setReturnValue(true);
        }
    }
}

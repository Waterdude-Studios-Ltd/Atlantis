package de.waterdu.atlantis.mixin.level.player;

import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps players out of runtime levels that are being created or removed, and out of levels whose dimension type
 * their client does not have yet. Every change of level of a player goes through {@link ServerPlayer#changeDimension},
 * including portals and teleport commands; respawns go through
 * {@link ServerPlayer#findRespawnPositionAndUseSpawnBlock}.
 */
@Mixin(ServerPlayer.class)
public abstract class MixinServerPlayerChangeDimension {

    /**
     * Replaces a transition into a runtime level that does not accept players with a transition to the exit target
     * of that level.
     *
     * @param transition the original transition
     * @return the original transition, or the transition to the exit target
     */
    @ModifyVariable(method = "changeDimension", at = @At("HEAD"), argsOnly = true)
    private DimensionTransition atlantis$redirectRefusedEntry(DimensionTransition transition) {
        var player = (ServerPlayer) (Object) this;
        return RuntimeDimensionTypes.redirectUnknownType(player, RuntimeLevels.redirectRefusedEntry(player, transition));
    }

    /**
     * Replaces a respawn into a runtime level that does not accept players with a respawn at the exit target of that
     * level, and a respawn into a level whose dimension type the client of the player does not have with a respawn at
     * the world spawn.
     *
     * @param keepInventory {@code true} if the player keeps its inventory
     * @param postDimensionTransition the action after the transition
     * @param cir the callback that holds the respawn transition
     */
    @Inject(method = "findRespawnPositionAndUseSpawnBlock", at = @At("RETURN"), cancellable = true)
    private void atlantis$redirectRespawn(boolean keepInventory, DimensionTransition.PostDimensionTransition postDimensionTransition, CallbackInfoReturnable<DimensionTransition> cir) {
        var transition = cir.getReturnValue();
        var player = (ServerPlayer) (Object) this;
        var redirected = RuntimeDimensionTypes.redirectUnknownRespawn(player, RuntimeLevels.redirectRefusedEntry(player, transition));
        if (redirected != transition) {
            cir.setReturnValue(redirected);
        }
    }
}

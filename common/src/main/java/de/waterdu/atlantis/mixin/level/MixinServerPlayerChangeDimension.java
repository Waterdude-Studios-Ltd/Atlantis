package de.waterdu.atlantis.mixin.level;

import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Keeps players out of runtime levels that are being created or removed. Every change of level of a player goes
 * through {@link ServerPlayer#changeDimension}, including portals and teleport commands.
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
        return RuntimeLevels.redirectRefusedEntry((ServerPlayer) (Object) this, transition);
    }

}

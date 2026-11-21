package de.waterdu.atlantis.mixin.level;

import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps entities that are not players out of runtime levels that are being created or removed.
 */
@Mixin(Entity.class)
public abstract class MixinEntityChangeDimension {

    /**
     * Cancels a change into a runtime level that does not accept entities. The entity stays where it is.
     *
     * @param transition the transition
     * @param cir the callback that returns {@code null} when the change is cancelled
     */
    @Inject(method = "changeDimension", at = @At("HEAD"), cancellable = true)
    private void atlantis$refuseEntry(DimensionTransition transition, CallbackInfoReturnable<Entity> cir) {
        if (!RuntimeLevels.acceptsPlayers(transition.newLevel().dimension())) {
            cir.setReturnValue(null);
        }
    }
}

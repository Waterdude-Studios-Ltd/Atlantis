package de.waterdu.atlantis.mixin.level.player;

import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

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

    /**
     * Cancels a teleport from another level into a runtime level that does not accept entities, for example by
     * {@code /tp}, which does not go through {@code changeDimension}. The entity stays where it is.
     *
     * @param level the target level
     * @param x the target X coordinate
     * @param y the target Y coordinate
     * @param z the target Z coordinate
     * @param relativeMovements the coordinates that are relative
     * @param yRot the target yaw
     * @param xRot the target pitch
     * @param cir the callback that returns {@code false} when the teleport is cancelled
     */
    @Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FF)Z", at = @At("HEAD"), cancellable = true)
    private void atlantis$refuseTeleport(ServerLevel level, double x, double y, double z, Set<RelativeMovement> relativeMovements, float yRot, float xRot, CallbackInfoReturnable<Boolean> cir) {
        if (level != this.level() && !RuntimeLevels.acceptsPlayers(level.dimension())) {
            cir.setReturnValue(false);
        }
    }

    /**
     * @return the level of the entity
     */
    @Shadow
    public abstract Level level();
}

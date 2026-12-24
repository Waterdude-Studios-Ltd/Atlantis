package de.waterdu.atlantis.mixin.level.storage;

import de.waterdu.atlantis.mixin.level.MixinServerLevel;
import de.waterdu.atlantis.mod.Mods;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Emits ENTITY_JOIN_LEVEL from the one method that every server-side entity addition goes through. This applies to
 * new entities and to entities loaded with their chunk. Players are left out, because {@link MixinServerLevel} emits
 * the event for them on both loaders.
 */
@Mixin(PersistentEntitySectionManager.class)
public abstract class MixinPersistentEntitySectionManager {

    /**
     * Emits ENTITY_JOIN_LEVEL for an entity in a server level that is not a player. If a listener cancels it, the
     * entity is not added.
     *
     * @param access the entity to add
     * @param loadedFromDisk {@code true} if the entity is loaded with its chunk
     * @param cir the callback that returns {@code false} when the event is canceled
     */
    @Inject(method = "addEntity", at = @At("HEAD"), cancellable = true)
    private void atlantis$emitEntityJoinLevel(EntityAccess access, boolean loadedFromDisk, CallbackInfoReturnable<Boolean> cir) {
        if (access instanceof Entity entity && !(entity instanceof Player) && entity.level() instanceof ServerLevel level && Mods.events().emitEntityJoinLevel(entity, level, loadedFromDisk)) {
            cir.setReturnValue(false);
        }
    }
}

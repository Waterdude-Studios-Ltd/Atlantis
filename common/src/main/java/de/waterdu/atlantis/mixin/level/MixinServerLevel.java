package de.waterdu.atlantis.mixin.level;

import de.waterdu.atlantis.mixin.level.storage.MixinPersistentEntitySectionManager;
import de.waterdu.atlantis.mod.Mods;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Emits ENTITY_JOIN_LEVEL for players. Login, respawn and dimension change all add the player through
 * {@code ServerLevel.addPlayer}, on both loaders; NeoForge adds players without the entity section manager, so
 * {@link MixinPersistentEntitySectionManager} does not see them.
 */
@Mixin(ServerLevel.class)
public abstract class MixinServerLevel {

    /**
     * Emits ENTITY_JOIN_LEVEL for the player. A player cannot be kept out of a level, so a listener that cancels the
     * event does not stop the player from joining.
     *
     * @param player the player that joins the level
     * @param ci the callback info
     */
    @Inject(method = "addPlayer", at = @At("HEAD"))
    private void atlantis$emitPlayerJoinLevel(ServerPlayer player, CallbackInfo ci) {
        Mods.events().emitEntityJoinLevel(player, (ServerLevel) (Object) this, false);
    }
}

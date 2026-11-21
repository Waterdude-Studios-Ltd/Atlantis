package de.waterdu.atlantis.mixin.level;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Optional;

/**
 * Moves a player who logs in to the world spawn if the player logged out in a runtime level that has since been
 * removed. Without this, the server would place the player in the overworld at the old coordinates.
 */
@Mixin(PlayerList.class)
public abstract class MixinPlayerList {

    /**
     * Loads the saved data of the player, then lets {@link RuntimeLevels#placeLoggingInPlayer} change the saved level
     * and position before the server reads them.
     *
     * @param playerList this player list
     * @param player the player who logs in
     * @param original the original load call
     * @return the saved data of the player, changed if the player logged out in a removed runtime level
     */
    @WrapOperation(method = "placeNewPlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;load(Lnet/minecraft/server/level/ServerPlayer;)Ljava/util/Optional;"))
    private Optional<CompoundTag> atlantis$leaveRemovedRuntimeLevel(PlayerList playerList, ServerPlayer player, Operation<Optional<CompoundTag>> original) {
        return RuntimeLevels.placeLoggingInPlayer(player, original.call(playerList, player));
    }

}

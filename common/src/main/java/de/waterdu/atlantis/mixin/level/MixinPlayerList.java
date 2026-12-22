package de.waterdu.atlantis.mixin.level;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.level.runtime.RuntimeLevelBorders;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * Moves a player who logs in to the world spawn if the player logged out in a runtime level that has since been
 * removed. Without this, the server would place the player in the overworld at the old coordinates. Places a player
 * at its target after a reconfiguration for a runtime dimension type, and hides its "joined the game" message. Counts
 * a connection in such a reconfiguration as a player in the world for the duplicate check of the login. Sends the
 * border of a runtime level that has its own.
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
        return Optional.ofNullable(RuntimeLevels.placeLoggingInPlayer(player, original.call(playerList, player).orElse(null)));
    }

    /**
     * Skips the "joined the game" message of a player that is placed again after Atlantis reconfigured it for a
     * runtime dimension type, because the player did not leave.
     *
     * @param playerList this player list
     * @param message the message
     * @param overlay {@code true} to show the message above the hotbar
     * @param original the original broadcast
     * @param player the player who is placed
     */
    @WrapOperation(method = "placeNewPlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;broadcastSystemMessage(Lnet/minecraft/network/chat/Component;Z)V"))
    private void atlantis$hideReconfigurationJoin(PlayerList playerList, Component message, boolean overlay, Operation<Void> original, @Local(argsOnly = true) ServerPlayer player) {
        if (!RuntimeDimensionTypes.isPlacedAfterReconfiguration(player.getUUID()) && !RuntimeDimensionTypes.hasSwitchedConnection(player.getUUID())) {
            original.call(playerList, message, overlay);
        }
    }

    /**
     * Sends the border of a runtime level that has its own border, because the game always sends the border of the
     * overworld.
     *
     * @param player the player who entered the level
     * @param level the level
     * @param ci the callback info
     */
    @Inject(method = "sendLevelInfo", at = @At("TAIL"))
    private void atlantis$sendRuntimeLevelBorder(ServerPlayer player, ServerLevel level, CallbackInfo ci) {
        RuntimeLevelBorders.onLevelInfoSent(player, level);
    }

    /**
     * Also disconnects a connection of the account that a reconfiguration took out of the world, with the duplicate
     * login reason, and makes the login wait for it, as for a player in the world. Without this, a second login of the
     * account joins while the first connection is open, and the close of that connection logs out and saves the old
     * player over the new one.
     *
     * @param profile the profile of the account that logs in
     * @param cir the callback info, with {@code true} if the login must wait for a duplicate to leave
     */
    @Inject(method = "disconnectAllPlayersWithProfile", at = @At("RETURN"), cancellable = true)
    private void atlantis$disconnectReconfiguringDuplicates(GameProfile profile, CallbackInfoReturnable<Boolean> cir) {
        if (RuntimeDimensionTypes.disconnectSwitched(profile.getId())) {
            cir.setReturnValue(true);
        }
    }
}

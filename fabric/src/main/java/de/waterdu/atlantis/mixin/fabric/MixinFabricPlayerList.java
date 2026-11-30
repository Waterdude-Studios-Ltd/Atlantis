package de.waterdu.atlantis.mixin.fabric;

import de.waterdu.atlantis.mod.Mods;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs the login and logout hooks of Atlantis on Fabric at the same points as NeoForge fires its player events: the
 * login at the end of {@link PlayerList#placeNewPlayer}, when the player is in the player list and in its level, and
 * the logout at the start of {@link PlayerList#remove}, when the player is still in its level. Both run on the server
 * thread.
 */
@Mixin(PlayerList.class)
public abstract class MixinFabricPlayerList {

    /**
     * Runs the login hook after the player is placed.
     *
     * @param connection the connection of the player
     * @param player the player who logs in
     * @param cookie the data of the login
     * @param ci the callback info
     */
    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void atlantis$onPlayerLogin(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        Mods.modLoader().onPlayerLogin(player);
    }

    /**
     * Runs the logout hook before the player is removed.
     *
     * @param player the player who logs out
     * @param ci the callback info
     */
    @Inject(method = "remove", at = @At("HEAD"))
    private void atlantis$onPlayerLogout(ServerPlayer player, CallbackInfo ci) {
        Mods.modLoader().onPlayerLogout(player);
    }
}

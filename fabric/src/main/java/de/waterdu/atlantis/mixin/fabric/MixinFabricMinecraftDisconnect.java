package de.waterdu.atlantis.mixin.fabric;

import de.waterdu.atlantis.client.ClientMods;
import de.waterdu.atlantis.client.event.UClientEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fires {@link UClientEvent#LEAVE_SERVER} on Fabric at the point where NeoForge fires
 * {@code ClientPlayerNetworkEvent.LoggingOut}: in {@link Minecraft#disconnect(Screen, boolean)}, after the connection
 * closed and before the client clears its game mode, level and player, on the client main thread. Every leave of a
 * game goes through that method, also a kick. Fabric API's {@code ClientPlayConnectionEvents.DISCONNECT} is not used,
 * because it can fire on the Netty thread of the connection.
 */
@Mixin(Minecraft.class)
public abstract class MixinFabricMinecraftDisconnect {

    @Shadow
    public @Nullable LocalPlayer player;

    /**
     * Calls the leave hook with the player of the client and its connection, before the game mode is cleared.
     *
     * @param nextScreen the screen to show after the disconnect
     * @param keepResourcePacks {@code true} if the downloaded resource packs stay
     * @param ci the callback info
     */
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;Z)V", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Minecraft;gameMode:Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;", opcode = Opcodes.PUTFIELD))
    private void atlantis$onDisconnect(Screen nextScreen, boolean keepResourcePacks, CallbackInfo ci) {
        var player = this.player;
        ClientMods.client().onLeaveServer(player == null ? null : player.connection, player);
    }
}

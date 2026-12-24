package de.waterdu.atlantis.mixin.network.client;

import de.waterdu.atlantis.client.ClientMods;
import de.waterdu.atlantis.client.event.UClientEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fires {@link UClientEvent#LEAVE_SERVER} at the start of a reconfiguration, on both loaders. The server fires
 * {@code LOG_OUT} when it sends the player back into configuration, and the client gets a new connection and player
 * after it. Neither loader fires a client leave event there.
 * <p>
 * Pinned to Minecraft 1.21.1, vanilla and NeoForge 21.1.100 and 21.1.265 alike: {@code handleConfigurationStart} first calls
 * {@code PacketUtils.ensureRunningOnSameThread}, which sends the packet to the client main thread and stops the Netty
 * thread with an exception, and then {@code Minecraft.clearClientLevel}, which clears the level and the player. This
 * mixin runs right after the thread check, so it runs once, on the main thread, while the old level and player exist.
 * <p>
 * The injector is not required, so that a mod that overwrites {@code handleConfigurationStart} does not stop the game.
 * {@link MixinMinecraftClearClientLevel} then fires the event. The high priority lets the injector go into an overwritten
 * method: Mixin refuses an injector with a priority that is not above that of the overwrite, also one that is not
 * required.
 */
@Mixin(value = ClientPacketListener.class, priority = 10_000)
public abstract class MixinClientPacketListenerConfigurationStart {

    /**
     * Calls the configuration start hook of the client delegate with this connection and the player of the client.
     *
     * @param packet the packet that starts the configuration
     * @param ci the callback info
     */
    @Inject(method = "handleConfigurationStart", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/util/thread/BlockableEventLoop;)V", shift = At.Shift.AFTER))
    private void atlantis$onConfigurationStart(ClientboundStartConfigurationPacket packet, CallbackInfo ci) {
        ClientMods.client().onConfigurationStart((ClientPacketListener) (Object) this, Minecraft.getInstance().player);
    }
}

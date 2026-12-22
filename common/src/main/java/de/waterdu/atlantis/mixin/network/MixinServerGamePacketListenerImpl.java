package de.waterdu.atlantis.mixin.network;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.InteractEntityEventPayload;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.ui.internal.CreativeSlotGuard;
import de.waterdu.atlantis.util.network.ActionReader;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Emits CHAT before the server broadcasts a validated message. Emits PLAYER_INTERACT_ENTITY after the interaction
 * passes the range and world border checks, immediately before the server dispatches it to the entity. Ignores the
 * creative slot packets that {@link CreativeSlotGuard} refuses, and close packets for a page that is no longer open.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class MixinServerGamePacketListenerImpl {

    @Shadow
    public ServerPlayer player;

    /**
     * Counts the chat message for the spam check, and kicks the player if they send too many.
     */
    @Shadow
    private void detectRateSpam() {
        throw new AssertionError();
    }

    /**
     * Emits CHAT. If a listener cancels it, the message is not broadcast, but it still counts for the vanilla spam
     * check, so a muted player cannot flood the chat.
     *
     * @param message the validated chat message
     * @param ci the callback info
     */
    @Inject(method = "broadcastChatMessage", at = @At("HEAD"), cancellable = true)
    private void atlantis$emitChat(PlayerChatMessage message, CallbackInfo ci) {
        if (Mods.events().emitChat(this.player, message)) {
            this.detectRateSpam();
            ci.cancel();
        }
    }

    /**
     * Reads the action and the hand from the packet and emits PLAYER_INTERACT_ENTITY. Does nothing if the target
     * entity or the action is {@code null}. If a listener cancels the event, the interaction is not dispatched.
     *
     * @param packet the interaction packet
     * @param ci the callback info
     */
    @Inject(method = "handleInteract", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/game/ServerboundInteractPacket;dispatch(Lnet/minecraft/network/protocol/game/ServerboundInteractPacket$Handler;)V"), cancellable = true)
    private void atlantis$emitInteractEntity(ServerboundInteractPacket packet, CallbackInfo ci) {
        var entity = packet.getTarget(this.player.serverLevel());
        if (entity == null) {
            return;
        }

        var reader = new ActionReader();
        packet.dispatch(reader);

        if (reader.action() != null && Mods.events().emitInteractEntity(this.player, entity, reader.action(), reader.hand())) {
            ci.cancel();
        }
    }

    /**
     * Ignores a creative slot packet that the client sent before it got the real items back from a closed Atlantis
     * page. See {@link CreativeSlotGuard}.
     *
     * @param packet the creative slot packet
     * @param ci the callback info
     */
    @Inject(method = "handleSetCreativeModeSlot", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V", shift = At.Shift.AFTER), cancellable = true)
    private void atlantis$guardCreativeSlot(ServerboundSetCreativeModeSlotPacket packet, CallbackInfo ci) {
        if (CreativeSlotGuard.refuses(this.player)) {
            ci.cancel();
        }
    }

    /**
     * Ignores a close packet for a page that another Atlantis page replaced, which the client sent before it got the new
     * page. Vanilla does not compare the container ID, and would close the new page. If the new page is the same page with
     * new contents, the player wanted to close it, so it closes, and the client gets a close packet for it.
     *
     * @param packet the close packet
     * @param ci the callback info
     */
    @Inject(method = "handleContainerClose", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V", shift = At.Shift.AFTER), cancellable = true)
    private void atlantis$ignoreCloseOfReplacedPage(ServerboundContainerClosePacket packet, CallbackInfo ci) {
        if (!(this.player.containerMenu instanceof AtlantisContainerMenuInternal menu) || menu.containerId == packet.getContainerId()) {
            return;
        }

        if (menu.atlantisInventory().hadContainerId(packet.getContainerId())) {
            this.player.closeContainer();
        }

        ci.cancel();
    }
}

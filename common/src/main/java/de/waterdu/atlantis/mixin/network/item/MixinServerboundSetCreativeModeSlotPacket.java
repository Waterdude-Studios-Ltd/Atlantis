package de.waterdu.atlantis.mixin.network.item;

import de.waterdu.atlantis.network.internal.decode.ItemPackets;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Limits the time that the server takes to decode a change of a creative slot ({@link ItemPackets}). It adds the limit around the
 * finished codec, so the changes of other mods to the packet and its codec stay.
 */
@Mixin(ServerboundSetCreativeModeSlotPacket.class)
public abstract class MixinServerboundSetCreativeModeSlotPacket {

    @Shadow
    @Final
    @Mutable
    public static StreamCodec<RegistryFriendlyByteBuf, ServerboundSetCreativeModeSlotPacket> STREAM_CODEC;

    /**
     * Replaces the codec after the class made it.
     *
     * @param ci the callback info
     */
    @Inject(method = "<clinit>", at = @At("TAIL"))
    private static void atlantis$limitDecode(CallbackInfo ci) {
        STREAM_CODEC = ItemPackets.limitCreativeSlots(STREAM_CODEC);
    }
}

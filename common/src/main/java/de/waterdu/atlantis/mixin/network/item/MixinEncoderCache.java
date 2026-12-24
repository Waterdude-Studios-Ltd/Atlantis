package de.waterdu.atlantis.mixin.network.item;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.serialization.Codec;
import de.waterdu.atlantis.network.internal.decode.EncoderCacheBypass;
import net.minecraft.util.EncoderCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Lets the check of a creative slot packet encode its components without the cache of vanilla, so that no network thread
 * waits for the decode of another player ({@link EncoderCacheBypass}).
 */
@Mixin(EncoderCache.class)
public abstract class MixinEncoderCache {

    /**
     * Adds the way around the cache.
     *
     * @param cached the codec with the cache
     * @param codec the codec without the cache
     * @param <A> the type of the values
     * @return the codec that chooses one of them
     */
    @ModifyReturnValue(method = "wrap", at = @At("RETURN"))
    private <A> Codec<A> atlantis$bypass(Codec<A> cached, Codec<A> codec) {
        return new EncoderCacheBypass<>(codec, cached);
    }
}

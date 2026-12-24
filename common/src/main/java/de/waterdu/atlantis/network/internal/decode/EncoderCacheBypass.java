package de.waterdu.atlantis.network.internal.decode;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import org.jspecify.annotations.NullMarked;

/**
 * A codec that vanilla put its cache of encoded components in front of. It leaves the cache out for the ops of a packet of
 * vanilla that a client sent ({@link UntrustedOps#skipsCache()}), and is the codec of vanilla for all other ops.
 *
 * @param codec the codec without the cache
 * @param cached the codec with the cache
 * @param <A> the type of the values
 */
@NullMarked
public record EncoderCacheBypass<A>(Codec<A> codec, Codec<A> cached) implements Codec<A> {

    /**
     * Decodes a value. The cache of vanilla holds only encoded values.
     *
     * @param ops the ops
     * @param input the encoded value
     * @param <T> the type of the encoded value
     * @return the value and what is left, or an error
     */
    @Override
    public <T> DataResult<Pair<A, T>> decode(DynamicOps<T> ops, T input) {
        return this.cached.decode(ops, input);
    }

    /**
     * Encodes a value. As the codec with the cache, it does not use the prefix.
     *
     * @param input the value
     * @param ops the ops
     * @param prefix the value to add to
     * @param <T> the type of the encoded value
     * @return the encoded value, or an error
     */
    @Override
    public <T> DataResult<T> encode(A input, DynamicOps<T> ops, T prefix) {
        return ops instanceof UntrustedOps<?> untrusted && untrusted.skipsCache() ? this.codec.encodeStart(ops, input) : this.cached.encode(input, ops, prefix);
    }
}

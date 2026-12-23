package de.waterdu.atlantis.mixin.network;

import io.netty.channel.Channel;
import net.minecraft.network.Connection;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Gives access to the channel of a {@link Connection}.
 */
@Mixin(Connection.class)
public interface MixinConnectionChannel {

    /**
     * @return the channel, or {@code null} before the connection is active
     */
    @Accessor("channel")
    @Nullable Channel atlantis$getChannel();
}

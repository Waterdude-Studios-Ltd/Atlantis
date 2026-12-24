package de.waterdu.atlantis.mixin.network.client;

import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Gives access to the connection of a {@link ClientCommonPacketListenerImpl}, in the configuration phase and in the
 * game.
 */
@Mixin(ClientCommonPacketListenerImpl.class)
public interface MixinClientCommonPacketListenerImpl {

    /**
     * @return the connection of this packet listener
     */
    @Accessor("connection")
    Connection atlantis$getConnection();
}

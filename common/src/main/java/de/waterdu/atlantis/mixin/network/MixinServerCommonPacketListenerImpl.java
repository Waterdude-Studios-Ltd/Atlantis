package de.waterdu.atlantis.mixin.network;

import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Gives access to the connection, the server and the closed flag of a {@link ServerCommonPacketListenerImpl}.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public interface MixinServerCommonPacketListenerImpl {

    /**
     * @return the connection of this packet listener
     */
    @Accessor("connection")
    Connection atlantis$getConnection();

    /**
     * @return the server of this packet listener
     */
    @Accessor("server")
    MinecraftServer atlantis$getServer();

    /**
     * @return {@code true} after this packet listener sent a terminal packet, which ends the protocol phase of the
     *     listener, such as the packet that starts a reconfiguration
     */
    @Accessor("closed")
    boolean atlantis$isClosed();
}

package de.waterdu.atlantis.mixin.network;

import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Gives access to the connection, the server, the closed flag and the keep-alive of a
 * {@link ServerCommonPacketListenerImpl}.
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

    /**
     * Sends a keep-alive if it is time for one, and disconnects a client that did not answer in time. After a terminal
     * packet it sends none, but disconnects a client that does not end the protocol phase within 15 seconds.
     */
    @Invoker("keepConnectionAlive")
    void atlantis$keepConnectionAlive();
}

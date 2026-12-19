package de.waterdu.atlantis.client.network;

import net.minecraft.network.PacketListener;

/**
 * The client side of the {@code atlantis:main} channel on one loader. The client entry point of each loader installs
 * one with {@link ClientNetwork#install(ClientChannel)}.
 */
public interface ClientChannel {

    /**
     * Checks if the server of a connection can get frames. NeoForge asks {@code hasChannel}, Fabric asks
     * {@code canSend} of the phase of the listener.
     *
     * @param listener the client listener of the connection, in the configuration phase or in the game
     * @return {@code true} if the server has the channel
     */
    boolean canSend(PacketListener listener);

    /**
     * Sends one frame to the server. Call it only after {@link #canSend(PacketListener)} returned {@code true}.
     *
     * @param listener the client listener of the connection
     * @param frame the data of the frame
     */
    void send(PacketListener listener, byte[] frame);
}

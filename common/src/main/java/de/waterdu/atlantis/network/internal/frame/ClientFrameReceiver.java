package de.waterdu.atlantis.network.internal.frame;

import net.minecraft.network.PacketListener;

/**
 * Gets the frames that come to the client. The client entry point of each loader installs one with
 * {@link Frames#installClient(ClientFrameReceiver)}. The type uses no client class, so the loader code that both
 * sides run can pass frames to it, and a dedicated server never loads a client class.
 */
@FunctionalInterface
public interface ClientFrameReceiver {

    /**
     * Gets a frame on the thread that the loader delivers it on.
     *
     * @param listener the client listener of the connection that got the frame
     * @param data the bytes of the frame
     */
    void receive(PacketListener listener, byte[] data);
}

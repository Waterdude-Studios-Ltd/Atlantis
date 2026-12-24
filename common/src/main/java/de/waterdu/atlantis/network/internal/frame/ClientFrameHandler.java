package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.network.internal.RecordCodec;
import net.minecraft.network.PacketListener;

/**
 * Handles the frames of one {@link FrameKind} that the client gets. Register it with
 * {@link Frames#handleOnClient(FrameKind, ClientFrameHandler)}. The client network calls it on the client main thread.
 * The handler type uses no client class, so common code can name it, but its handlers belong to client code.
 */
@FunctionalInterface
public interface ClientFrameHandler {

    /**
     * Handles a frame, or a whole message that came in parts. Decode the body here, before the method returns: the
     * body is not read again. Read fields of the body with {@link FrameReader.Frame#read}, or decode it with
     * {@link RecordCodec#decode}. For a fault of the server, throw {@link BadFrameException}, or let a
     * {@code DecoderException} of the decode through: {@link Frames} then logs the frame as a bad frame. An
     * {@link IndexOutOfBoundsException}, which Netty throws for a read past the end of the body, is a bad frame too,
     * so do not throw it for a fault of the handler. Any other exception is a fault of the handler: {@link Frames} logs
     * it at the warn level with its stack, at most once each {@link HandlerFaults#LOG_INTERVAL_MILLIS} per connection.
     *
     * @param listener the listener of the connection: a {@code ClientConfigurationPacketListenerImpl} in the
     *     configuration phase, or a {@code ClientPacketListener} in the game
     * @param connection the frame state of the connection
     * @param frame the frame, whose kind is the kind of this handler
     */
    void handle(PacketListener listener, ConnectionFrames connection, FrameReader.Frame frame);
}

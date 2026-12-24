package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.network.internal.RecordCodec;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;

/**
 * Handles the frames of one {@link FrameKind} that the server gets. Register it with
 * {@link Frames#handleOnServer(FrameKind, ServerFrameHandler)}. {@link Frames} calls it on the server thread.
 */
@FunctionalInterface
public interface ServerFrameHandler {

    /**
     * Handles a frame, or a whole message that came in parts. Decode the body here, before the method returns: the
     * body is not read again. Read fields of the body with {@link FrameReader.Frame#read}, or decode it with
     * {@link RecordCodec#decode}. For a fault of the peer, throw {@link BadFrameException}, or let a
     * {@code DecoderException} of the decode through: {@link Frames} then counts the frame as a bad frame of the peer.
     * An {@link IndexOutOfBoundsException}, which Netty throws for a read past the end of the body, counts as a bad
     * frame too, so do not throw it for a fault of the handler. Throw nothing else for a fault of the peer. Any other
     * exception is a fault of the handler: {@link Frames} does not count it against the peer, and logs it at the warn
     * level with its stack, at most once each {@link HandlerFaults#LOG_INTERVAL_MILLIS} per connection.
     *
     * @param listener the listener of the connection: a {@code ServerConfigurationPacketListenerImpl} in the
     *     configuration phase, or a {@code ServerGamePacketListenerImpl}, which holds the player, in the game
     * @param connection the frame state of the connection
     * @param frame the frame, whose kind is the kind of this handler
     */
    void handle(ServerCommonPacketListenerImpl listener, ConnectionFrames connection, FrameReader.Frame frame);
}

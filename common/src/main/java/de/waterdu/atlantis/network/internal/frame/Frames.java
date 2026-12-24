package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.util.thread.BlockableEventLoop;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The send and receive entry points of the {@code atlantis:main} channel, and its handler tables.
 *
 * <h2>Handlers</h2>
 * Each side has one handler per {@link FrameKind}. Register a server handler with
 * {@link #handleOnServer(FrameKind, ServerFrameHandler)} and a client handler with
 * {@link #handleOnClient(FrameKind, ClientFrameHandler)}. A frame of a kind that has no handler on the side that gets
 * it is a bad frame. A handler gets:
 * <ul>
 *     <li>the listener of the connection: on the server a {@code ServerConfigurationPacketListenerImpl} in the
 *     configuration phase, or a {@code ServerGamePacketListenerImpl}, which holds the player, in the game; on the client
 *     the client listener of the phase;</li>
 *     <li>the {@link ConnectionFrames} of the connection, which holds the state that tasks keep per connection as
 *     attachments;</li>
 *     <li>the {@link FrameReader.Frame}: its kind, its direction and its body. A message that came in parts comes as
 *     one frame with the whole body.</li>
 * </ul>
 *
 * <h2>Threads</h2>
 * The loaders deliver frames on different threads: NeoForge on the network thread, Fabric on the network thread in
 * the configuration phase and on the server thread in the game. A frame is read on the thread that delivers it: its
 * size, its kind and its parts are checked there, and the parts are joined there. Its body is not decoded there. The
 * payload codec already copied the bytes out of the Netty buffer into an array that Atlantis owns, and the body is a
 * buffer over that array or over the joined parts, so another thread can read it. Frames then runs the handler on the
 * server thread, or on the client main thread, and the handler decodes the body there. Thus a decode never races a
 * change of the addons, which also happens on that thread. A caller that is on that thread already runs the handler at
 * once. The loader then runs in a task of the thread, behind the vanilla packets that came before the frame. A new task
 * would run after the vanilla packets that came later, such as the start of a configuration.
 *
 * <h2>Registries</h2>
 * The server reads and writes bodies with {@code server.registryAccess()} in both phases. The client uses the registries
 * of its game connection in the game. In the configuration phase it has only the built-in registries, so a body sent
 * in that phase holds only plain types.
 *
 * <h2>Bad frames</h2>
 * A bad frame is dropped and logged at the debug level. On the server it counts toward the {@link BadFrames} of the
 * connection; at the limit the player is disconnected with {@code network.too_many_bad_messages}. A client only logs.
 * A frame is bad when it cannot be read, when its kind has no handler, or when its handler throws
 * {@link BadFrameException}, {@link DecoderException} or {@link IndexOutOfBoundsException}, or the decode overflows
 * the stack. Netty throws {@link IndexOutOfBoundsException} for a read past the end of the body, so a handler that
 * reads a truncated body without {@link FrameReader.Frame#read} still makes the frame bad. Thus a handler must not
 * throw {@link IndexOutOfBoundsException} for a fault of its own. Any other throwable of a handler, checked
 * exceptions and errors included, is a fault of the handler: it does not count against the peer, and it is logged at
 * the warn level with its stack, at most once each {@link HandlerFaults#LOG_INTERVAL_MILLIS} per connection. Only a
 * {@link VirtualMachineError} other than a {@link StackOverflowError} goes on. No other throwable of a frame reaches
 * the loader, no error of a decode stops the main thread, and no client can flood the log.
 * <p>
 * A frame above the frame rate or the byte rate of {@link FrameRate} is dropped, with the message that it is a part of.
 * At most one such frame each second counts as a bad frame, so only a client that stays above the rate is disconnected.
 * An empty frame and a frame that is larger than the frame cap are bad before the rate counts them.
 *
 * <h2>Sends</h2>
 * Each send asks the loader first if the peer has the channel, and sends nothing if not. All frames of one
 * {@link FrameWriter#write} result go out as one unit per connection, so no other unit goes between them. A loader can
 * still put a frame that is sent on the network thread between frames that wait for that thread. Then the parts of two
 * messages mix, and {@link PartAssembler} joins them by their sequence ID.
 */
public final class Frames {

    private static final int EXPIRE_INTERVAL_TICKS = 20;

    private static final Map<FrameKind, ServerFrameHandler> SERVER_HANDLERS = new ConcurrentHashMap<>();
    private static final Map<FrameKind, ClientFrameHandler> CLIENT_HANDLERS = new ConcurrentHashMap<>();

    private static volatile @Nullable ClientFrameReceiver clientReceiver;

    /**
     * Prevents instantiation.
     */
    private Frames() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Sets or removes the server handler of a kind.
     *
     * @param kind the kind, not {@link FrameKind#PART}
     * @param handler the handler, or {@code null} to remove the handler of the kind
     * @return the handler that the kind had before, or {@code null} if it had none
     * @throws IllegalArgumentException if the kind is {@link FrameKind#PART}
     */
    public static @Nullable ServerFrameHandler handleOnServer(FrameKind kind, @Nullable ServerFrameHandler handler) {
        Frames.requireWholeKind(kind);
        return handler == null ? SERVER_HANDLERS.remove(kind) : SERVER_HANDLERS.put(kind, handler);
    }

    /**
     * Sets or removes the client handler of a kind.
     *
     * @param kind the kind, not {@link FrameKind#PART}
     * @param handler the handler, or {@code null} to remove the handler of the kind
     * @return the handler that the kind had before, or {@code null} if it had none
     * @throws IllegalArgumentException if the kind is {@link FrameKind#PART}
     */
    public static @Nullable ClientFrameHandler handleOnClient(FrameKind kind, @Nullable ClientFrameHandler handler) {
        Frames.requireWholeKind(kind);
        return handler == null ? CLIENT_HANDLERS.remove(kind) : CLIENT_HANDLERS.put(kind, handler);
    }

    /**
     * Checks if the client of a connection can get frames. A connection that is not connected, such as the connection
     * of a fake player, which has no Netty channel, never can.
     *
     * @param listener the server listener of the connection
     * @return {@code true} if the connection is connected and the loader says that the client has the channel
     */
    public static boolean canSend(ServerCommonPacketListenerImpl listener) {
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) listener).atlantis$getConnection();
        return connection.isConnected() && Mods.modLoader().canReceiveFrames(listener);
    }

    /**
     * Checks if the server sent the packet that starts the configuration phase through a listener. The server then
     * drops each packet of that listener but a disconnect, and the player logs in again with a new one. {@code LOG_OUT}
     * fires before that packet, so its listeners can still send messages.
     *
     * @param listener the server listener of the connection
     * @return {@code true} if a message of the game that goes out through the listener is lost
     */
    public static boolean isSwitched(ServerCommonPacketListenerImpl listener) {
        return ((MixinServerCommonPacketListenerImpl) (Object) listener).atlantis$isClosed();
    }

    /**
     * Sends one frame to the client of a connection.
     *
     * @param listener the server listener of the connection
     * @param frame the data of the frame
     * @return {@code true} if the frame was sent, {@code false} if the client does not have the channel or the
     *     connection closed
     */
    public static boolean send(ServerCommonPacketListenerImpl listener, byte[] frame) {
        return Frames.send(listener, List.of(frame));
    }

    /**
     * Sends frames to the client of a connection as one unit, such as all the frames of one {@link FrameWriter#write}
     * result. It never throws for a client without the channel. On NeoForge the client can remove the channel between
     * the check and the send, or between two frames of the unit, and NeoForge then refuses the send: the frames that
     * are left are not sent, and the client drops the parts that it got when they expire. The loader can encode the
     * frames later on the network thread, so do not change the arrays after the call.
     *
     * @param listener the server listener of the connection
     * @param frames the data of the frames, in the order to send them
     * @return {@code true} if the frames were sent, {@code false} if the client does not have the channel, removed it
     *     during the send, or the connection closed
     */
    public static boolean send(ServerCommonPacketListenerImpl listener, List<byte[]> frames) {
        if (!Frames.canSend(listener)) {
            return false;
        }

        var state = Frames.frames(listener);
        if (state == null) {
            return false;
        }

        try {
            state.sendAll(frames, frame -> listener.send(new ClientboundCustomPayloadPacket(new AtlantisFrame(frame))));
            return true;
        } catch (UnsupportedOperationException e) {
            AtlantisLogger.debug("Did not send frames to {}, who removed the channel: {}", listener.getOwner().getName(), e.toString());
            return false;
        }
    }

    /**
     * Gets a frame that the client of a connection sent. Both loaders call it on the thread that they deliver the
     * frame on. It reads the frame there and runs its handler on the server thread.
     *
     * @param listener the server listener of the connection
     * @param payload the frame
     */
    public static void receiveOnServer(ServerCommonPacketListenerImpl listener, AtlantisFrame payload) {
        var state = Frames.frames(listener);
        if (state == null) {
            return;
        }

        var server = ((MixinServerCommonPacketListenerImpl) (Object) listener).atlantis$getServer();
        var data = payload.data();
        try {
            FrameReader.requireSize(data, PacketFlow.SERVERBOUND);
        } catch (BadFrameException e) {
            Frames.badOnServer(listener, server, state, e);
            return;
        }

        var rate = ReceiveRate.of(state, listener.getOwner().getId()).acquire(data.length, payload.receivedNanos());
        if (rate != FrameRate.Result.PASS) {
            FrameReader.abandon(data, state.parts());
            if (rate == FrameRate.Result.DROP_AND_COUNT) {
                Frames.badOnServer(listener, server, state, new BadFrameException("The client sent more than " + FrameRate.FRAMES_PER_SECOND + " frames or " + FrameRate.BYTES_PER_SECOND + " bytes each second"));
            }

            return;
        }

        FrameReader.Frame frame;
        try {
            frame = FrameReader.read(data, server.registryAccess(), state.parts());
        } catch (RuntimeException e) {
            Frames.badOnServer(listener, server, state, e);
            return;
        }

        if (frame == null) {
            return;
        }

        var handler = SERVER_HANDLERS.get(frame.kind());
        if (handler == null) {
            Frames.badOnServer(listener, server, state, new BadFrameException("The server has no handler for " + frame.kind() + " frames"));
            return;
        }

        Frames.onServerThread(server, () -> Frames.dispatchOnServer(listener, server, state, handler, frame));
    }

    /**
     * Installs the receiver of the frames that come to the client. The client entry point of each loader calls it.
     *
     * @param receiver the receiver
     */
    public static void installClient(ClientFrameReceiver receiver) {
        clientReceiver = receiver;
    }

    /**
     * Gets a frame that the server sent to this client. Both loaders call it on the thread that they deliver the frame
     * on. It does nothing until a client entry point installs a receiver, so a dedicated server never loads a client
     * class.
     *
     * @param listener the client listener of the connection
     * @param data the bytes of the frame
     */
    public static void receiveOnClient(PacketListener listener, byte[] data) {
        var receiver = clientReceiver;
        if (receiver == null) {
            return;
        }

        try {
            receiver.receive(listener, data);
        } catch (RuntimeException e) {
            AtlantisLogger.debug("Dropped a frame from the server: {}", e.toString());
        }
    }

    /**
     * Reads a frame that came to the client, and runs its handler on the client main thread: at once if the caller is on
     * it, otherwise as a task of it, so that the handler runs between the vanilla packets that came before and after the
     * frame. The client receiver calls it on the thread that the loader delivers the frame on.
     *
     * @param listener the client listener of the connection
     * @param state the frame state of the connection
     * @param access the registries of the connection
     * @param data the bytes of the frame
     * @param mainThread the client main thread
     */
    public static void acceptOnClient(PacketListener listener, ConnectionFrames state, RegistryAccess access, byte[] data, BlockableEventLoop<?> mainThread) {
        FrameReader.Frame frame;
        try {
            frame = FrameReader.read(data, access, state.parts());
        } catch (RuntimeException e) {
            Frames.badOnClient(state, e);
            return;
        }

        if (frame == null) {
            return;
        }

        var handler = CLIENT_HANDLERS.get(frame.kind());
        if (handler == null) {
            Frames.badOnClient(state, new BadFrameException("The client has no handler for " + frame.kind() + " frames"));
            return;
        }

        if (mainThread.isSameThread()) {
            Frames.dispatchOnClient(listener, state, handler, frame);
        } else {
            mainThread.execute(() -> Frames.dispatchOnClient(listener, state, handler, frame));
        }
    }

    /**
     * Drops the message parts that waited too long on each connection of the server, and the rates of players who left
     * ({@link ReceiveRate#expire(long)}), once a second. The server tick calls it.
     *
     * @param server the server that ticks
     */
    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % EXPIRE_INTERVAL_TICKS != 0) {
            return;
        }

        ReceiveRate.expire(System.nanoTime());

        var listener = server.getConnection();
        if (listener == null) {
            return;
        }

        var connections = listener.getConnections();
        synchronized (connections) {
            for (var connection : connections) {
                Frames.expire(((FrameConnection) connection).atlantis$existingFrames());
            }
        }
    }

    /**
     * Drops the message parts of a connection that waited too long.
     *
     * @param state the frame state of the connection, or {@code null} if it has none
     */
    public static void expire(@Nullable ConnectionFrames state) {
        if (state == null) {
            return;
        }

        var dropped = state.parts().expire();
        if (dropped > 0) {
            AtlantisLogger.debug("Dropped {} messages whose parts did not all come in time", dropped);
        }
    }

    /**
     * Gives the frame state of the connection of a server listener.
     *
     * @param listener the server listener
     * @return the state, or {@code null} after the connection handled its disconnection
     */
    public static @Nullable ConnectionFrames frames(ServerCommonPacketListenerImpl listener) {
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) listener).atlantis$getConnection();
        return ((FrameConnection) connection).atlantis$frames();
    }

    /**
     * Runs the handler of a frame on the server thread. A frame, read or decode error of the handler makes the frame
     * bad. Any other exception of the handler is a fault of the handler, not of the client: it does not count toward
     * the bad frames of the player, and is logged as {@link #handlerFailed} says.
     *
     * @param listener the server listener of the connection
     * @param server the server
     * @param state the frame state of the connection
     * @param handler the handler of the kind of the frame
     * @param frame the frame
     */
    private static void dispatchOnServer(ServerCommonPacketListenerImpl listener, MinecraftServer server, ConnectionFrames state, ServerFrameHandler handler, FrameReader.Frame frame) {
        if (state.closed()) {
            return;
        }

        try {
            handler.handle(listener, state, frame);
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            if (Frames.isBadFrame(e)) {
                Frames.badOnServer(listener, server, state, e);
            } else {
                Frames.handlerFailed(state, "The server handler of " + frame.kind() + " frames failed for " + listener.getOwner().getName(), e);
            }
        }
    }

    /**
     * Runs the handler of a frame on the client main thread. A frame, read or decode error of the handler makes the frame
     * bad. Any other exception of the handler is a fault of the handler.
     *
     * @param listener the client listener of the connection
     * @param state the frame state of the connection
     * @param handler the handler of the kind of the frame
     * @param frame the frame
     */
    private static void dispatchOnClient(PacketListener listener, ConnectionFrames state, ClientFrameHandler handler, FrameReader.Frame frame) {
        if (state.closed()) {
            return;
        }

        try {
            handler.handle(listener, state, frame);
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            if (Frames.isBadFrame(e)) {
                Frames.badOnClient(state, e);
            } else {
                Frames.handlerFailed(state, "The client handler of " + frame.kind() + " frames failed", e);
            }
        }
    }

    /**
     * Throws an error that no handler may catch: a {@link VirtualMachineError} other than a
     * {@link StackOverflowError}, such as an {@link OutOfMemoryError}. Every other throwable of a handler, checked
     * exceptions and other errors included, is a bad frame or a fault of the handler.
     *
     * @param error the throwable of a handler
     * @throws VirtualMachineError if the throwable is one, other than a {@link StackOverflowError}
     */
    public static void rethrowIfFatal(Throwable error) {
        if (error instanceof VirtualMachineError fatal && !(error instanceof StackOverflowError)) {
            throw fatal;
        }
    }

    /**
     * Checks if an error of a handler is a fault of the peer: a bad frame, a decode that failed, a read past the end of
     * the body, or a decode that nests deeper than the stack allows.
     *
     * @param error the error of the handler
     * @return {@code true} if the error makes the frame bad
     */
    private static boolean isBadFrame(Throwable error) {
        return error instanceof BadFrameException || error instanceof DecoderException || error instanceof IndexOutOfBoundsException
            || error instanceof StackOverflowError;
    }

    /**
     * Logs a fault of a handler at the warn level with its stack, if the {@link HandlerFaults} of the connection allow
     * it, and otherwise at the debug level without its stack. The warn line tells how many faults of the connection
     * were not logged at the warn level since the last one.
     *
     * @param state the frame state of the connection
     * @param message what failed
     * @param error the error of the handler
     */
    private static void handlerFailed(ConnectionFrames state, String message, Throwable error) {
        var skipped = state.handlerFaults().record(Frames.nowMillis());
        if (skipped < 0) {
            AtlantisLogger.debug("{}: {}", message, HandlerFaults.describe(error));
            return;
        }

        var line = switch (skipped) {
            case 0 -> message;
            case 1 -> message + ". 1 more fault of handlers on this connection since the last warn line was logged only at the debug level";
            default -> message + ". " + skipped + " more faults of handlers on this connection since the last warn line were logged only at the debug level";
        };
        AtlantisLogger.warn(line, error);
    }

    /**
     * Drops a bad frame from a client: logs it, counts it, and disconnects the player at the limit.
     *
     * @param listener the server listener of the connection
     * @param server the server
     * @param state the frame state of the connection
     * @param problem what is wrong with the frame
     */
    private static void badOnServer(ServerCommonPacketListenerImpl listener, MinecraftServer server, ConnectionFrames state, Throwable problem) {
        var name = listener.getOwner().getName();
        AtlantisLogger.debug("Dropped a bad frame from {}: {}", name, HandlerFaults.describe(problem));
        if (!state.badFrames().record(Frames.nowMillis()) || !state.startDisconnect()) {
            return;
        }

        AtlantisLogger.warn("{}", Frames.disconnectLine(name, problem));
        Frames.onServerThread(server, () -> listener.disconnect(Strings.Network.TooManyBadMessages.format().compile()));
    }

    /**
     * Gives the log line for a player who is disconnected for bad frames.
     *
     * @param name the name of the player
     * @param problem what is wrong with the last bad frame. Its message can hold text of the client.
     * @return the line
     */
    static String disconnectLine(String name, Throwable problem) {
        var last = problem.getMessage() == null ? problem.toString() : problem.getMessage();
        return "Disconnected " + name + ": " + BadFrames.LIMIT + " bad frames within " + BadFrames.WINDOW_MILLIS / 1000 + " seconds. The last one: " + HandlerFaults.line(last);
    }

    /**
     * Drops a bad frame from the server: logs it and counts it. A client never disconnects for bad frames.
     *
     * @param state the frame state of the connection
     * @param problem what is wrong with the frame
     */
    private static void badOnClient(ConnectionFrames state, Throwable problem) {
        state.badFrames().record(Frames.nowMillis());
        AtlantisLogger.debug("Dropped a bad frame from the server: {}", HandlerFaults.describe(problem));
    }

    /**
     * Runs a task on the server thread: at once if the caller is on it, otherwise as a task of the server. Nothing runs
     * after the server stopped.
     *
     * @param server the server
     * @param task the task
     */
    public static void onServerThread(MinecraftServer server, Runnable task) {
        if (server.isSameThread()) {
            task.run();
        } else if (!server.isStopped()) {
            server.execute(task);
        }
    }

    /**
     * @param kind the kind of a handler
     * @throws IllegalArgumentException if the kind is {@link FrameKind#PART}, which never reaches a handler
     */
    private static void requireWholeKind(FrameKind kind) {
        if (kind == FrameKind.PART) {
            throw new IllegalArgumentException("Part frames have no handler");
        }
    }

    /**
     * @return the time in milliseconds from a fixed origin, as {@link PartAssembler} counts it
     */
    private static long nowMillis() {
        return System.nanoTime() / 1_000_000;
    }
}

package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.AtlantisLogger;
import net.minecraft.network.protocol.PacketFlow;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The frame state of one side of one connection. Each {@code Connection} holds at most one, through
 * {@link FrameConnection}: it is made when the connection gets or sends its first frame, and dropped when the
 * connection handles its disconnection, in each phase. Thus no global state keeps a player after they leave.
 * <p>
 * It holds the {@link PartAssembler} of the direction that this side gets, the {@link BadFrames} of the peer, the
 * {@link FrameRate} that limits the frames of the peer and the one that limits the frames that this side sends, the
 * {@link HandlerFaults} that limit the warn lines of failed handlers, the lock that keeps the frames of one message
 * together on the wire, the count of the frames that this side sent, and the attachments of the tasks that use the
 * channel, such as the state of the handshake or the requests that wait for a reply. When the connection drops it,
 * each attachment that is {@link AutoCloseable} is closed.
 */
public final class ConnectionFrames {

    private final PartAssembler parts;
    private final BadFrames badFrames = new BadFrames();
    private final HandlerFaults handlerFaults = new HandlerFaults();
    private final FrameRate frameRate = FrameRate.forReceiving();
    private final FrameRate sendRate = FrameRate.forSending();
    private final Object sendLock = new Object();
    private final Object attachmentLock = new Object();
    private final Map<Class<?>, Object> attachments = new HashMap<>();
    private final AtomicBoolean disconnecting = new AtomicBoolean();
    private volatile long sentFrames;
    private volatile boolean closed;

    /**
     * Creates the state of one connection side.
     *
     * @param receiving the direction of the frames that this side gets
     */
    public ConnectionFrames(PacketFlow receiving) {
        this.parts = new PartAssembler(receiving);
    }

    /**
     * @return the direction of the frames that this side gets
     */
    public PacketFlow receiving() {
        return this.parts.flow();
    }

    /**
     * @return the assembler of the parts that this side gets
     */
    public PartAssembler parts() {
        return this.parts;
    }

    /**
     * @return the counter of the bad frames that this side got
     */
    public BadFrames badFrames() {
        return this.badFrames;
    }

    /**
     * @return the limiter of the warn lines for the handler faults of this connection
     */
    public HandlerFaults handlerFaults() {
        return this.handlerFaults;
    }

    /**
     * @return the limit of the rate of the frames that this side gets
     */
    public FrameRate frameRate() {
        return this.frameRate;
    }

    /**
     * @return the limit of the rate of the frames that this side sends
     */
    public FrameRate sendRate() {
        return this.sendRate;
    }

    /**
     * @return {@code true} after the connection dropped this state
     */
    public boolean closed() {
        return this.closed;
    }

    /**
     * Gives the number of frames that {@link #sendAll} handed to its sender on this connection side. A frame counts
     * when it goes to the sender, also if the sender then throws. The join checks read it to make sure that Atlantis
     * sends nothing to a peer without the channel.
     *
     * @return the number of frames, {@code 0} before the first send
     */
    public long sentFrames() {
        return this.sentFrames;
    }

    /**
     * Sends frames as one unit: no frame of another unit of this connection goes between them. Each loader sends the
     * packets of one connection in the order of the calls, so the parts of one message never mix with the parts of
     * another. Each frame adds one to {@link #sentFrames()}.
     *
     * @param frames the data of the frames, in the order to send them
     * @param send sends the data of one frame
     */
    public void sendAll(List<byte[]> frames, Consumer<byte[]> send) {
        synchronized (this.sendLock) {
            for (var frame : frames) {
                this.sentFrames++;
                send.accept(frame);
            }
        }
    }

    /**
     * Gives the attachment of a type, and makes it first if there is none. Tasks that use the channel keep their state
     * of the connection here. An attachment that is {@link AutoCloseable} is closed when the connection drops this
     * state. An add and the close never overlap, so no attachment is added after the close and left open.
     * <p>
     * On a closed state the method still makes a new attachment, but does not keep it: it closes the attachment at once
     * if it is {@link AutoCloseable}, and then returns it. For example, a request that waits for a reply then fails at
     * once, because the connection is gone.
     *
     * @param type the type of the attachment, which is its key
     * @param create makes the attachment. It runs while the state is locked, so it must not use this state, and it must
     *     not block or wait for another thread: {@code close()} takes the same lock, on the server thread while it
     *     holds the lock of the connection list.
     * @param <T> the type of the attachment
     * @return the attachment
     */
    public <T> T attachment(Class<T> type, Supplier<? extends T> create) {
        T orphan;
        synchronized (this.attachmentLock) {
            if (!this.closed) {
                return type.cast(this.attachments.computeIfAbsent(type, __ -> create.get()));
            }

            orphan = create.get();
        }

        ConnectionFrames.closeAttachment(orphan);
        return orphan;
    }

    /**
     * Gives the attachment of a type, if there is one.
     *
     * @param type the type of the attachment, which is its key
     * @param <T> the type of the attachment
     * @return the attachment, or {@code null} if there is none or the state is closed
     */
    public <T> @Nullable T attached(Class<T> type) {
        synchronized (this.attachmentLock) {
            return type.cast(this.attachments.get(type));
        }
    }

    /**
     * Marks that a disconnect of the peer started, so that it starts once.
     *
     * @return {@code true} the first time, {@code false} after that
     */
    boolean startDisconnect() {
        return this.disconnecting.compareAndSet(false, true);
    }

    /**
     * Closes the state when the connection drops it: removes the attachments, then closes each attachment that is
     * {@link AutoCloseable}, outside the lock. An error of one attachment is logged and does not stop the others. A
     * second close does nothing.
     */
    void close() {
        List<Object> closing;
        synchronized (this.attachmentLock) {
            if (this.closed) {
                return;
            }

            this.closed = true;
            closing = List.copyOf(this.attachments.values());
            this.attachments.clear();
        }

        for (var attachment : closing) {
            ConnectionFrames.closeAttachment(attachment);
        }
    }

    /**
     * Closes an attachment if it is {@link AutoCloseable}, and logs an error of the close.
     *
     * @param attachment the attachment
     */
    private static void closeAttachment(Object attachment) {
        if (!(attachment instanceof AutoCloseable closeable)) {
            return;
        }

        try {
            closeable.close();
        } catch (Exception e) {
            AtlantisLogger.error("An attachment of a connection did not close", e);
        }
    }
}

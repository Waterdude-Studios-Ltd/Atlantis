package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.AtlantisLogger;
import net.minecraft.network.protocol.PacketFlow;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The frame state of one side of one connection. Each {@code Connection} holds at most one, through
 * {@link FrameConnection}: it is made when the connection gets or sends its first frame, and dropped when the
 * connection handles its disconnection, in each phase. Thus no global state keeps a player after they leave.
 * <p>
 * It holds the {@link PartAssembler} of the direction that this side gets, the {@link BadFrames} of the peer, the lock
 * that keeps the frames of one message together on the wire, and the attachments of the tasks that use the channel,
 * such as the state of the handshake or the requests that wait for a reply. When the connection drops it, each
 * attachment that is {@link AutoCloseable} is closed.
 */
public final class ConnectionFrames {

    private final PartAssembler parts;
    private final BadFrames badFrames = new BadFrames();
    private final Object sendLock = new Object();
    private final Map<Class<?>, Object> attachments = new ConcurrentHashMap<>();
    private final AtomicBoolean disconnecting = new AtomicBoolean();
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
     * @return {@code true} after the connection dropped this state
     */
    public boolean closed() {
        return this.closed;
    }

    /**
     * Sends frames as one unit: no frame of another unit of this connection goes between them. Each loader sends the
     * packets of one connection in the order of the calls, so the parts of one message never mix with the parts of
     * another.
     *
     * @param frames the data of the frames, in the order to send them
     * @param send sends the data of one frame
     */
    public void sendAll(List<byte[]> frames, Consumer<byte[]> send) {
        synchronized (this.sendLock) {
            for (var frame : frames) {
                send.accept(frame);
            }
        }
    }

    /**
     * Gives the attachment of a type, and makes it first if there is none. Tasks that use the channel keep their state
     * of the connection here. An attachment that is {@link AutoCloseable} is closed when the connection drops this
     * state.
     *
     * @param type the type of the attachment, which is its key
     * @param create makes the attachment
     * @param <T> the type of the attachment
     * @return the attachment
     */
    public <T> T attachment(Class<T> type, Supplier<? extends T> create) {
        return type.cast(this.attachments.computeIfAbsent(type, __ -> create.get()));
    }

    /**
     * Gives the attachment of a type, if there is one.
     *
     * @param type the type of the attachment, which is its key
     * @param <T> the type of the attachment
     * @return the attachment, or {@code null} if there is none
     */
    public <T> @Nullable T attached(Class<T> type) {
        return type.cast(this.attachments.get(type));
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
     * Closes the state when the connection drops it: closes each attachment that is {@link AutoCloseable}, and then
     * removes the attachments. An error of one attachment is logged and does not stop the others.
     */
    void close() {
        this.closed = true;
        for (var attachment : this.attachments.values()) {
            if (attachment instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception e) {
                    AtlantisLogger.error("An attachment of a connection did not close", e);
                }
            }
        }

        this.attachments.clear();
    }
}

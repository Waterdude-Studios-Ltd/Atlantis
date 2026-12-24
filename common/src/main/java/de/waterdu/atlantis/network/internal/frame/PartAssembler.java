package de.waterdu.atlantis.network.internal.frame;

import net.minecraft.network.protocol.PacketFlow;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Joins the {@link FrameKind#PART} frames that one side of a connection gets in one direction. It holds one partial
 * message per sequence ID, at most {@link #MAX_PENDING} at once. All the part bytes that it holds together are at most
 * the message cap of the direction, so a peer that starts messages and never ends them holds at most one message cap.
 * A message whose parts do not all come within {@link #TIMEOUT_MILLIS} is dropped when the next part comes or when
 * {@link #expire()} runs. Parts that pass a cap or do not agree with each other are bad; the message they belong to is
 * dropped. A message that lost a part above the rate of the connection is dropped too ({@link #abandon(int)}), so that
 * its bytes do not take the room of the next message.
 */
public final class PartAssembler {

    /**
     * The most partial messages that one assembler holds at once.
     */
    public static final int MAX_PENDING = 4;

    /**
     * How long, in milliseconds, a partial message waits for its other parts before it is dropped.
     */
    public static final long TIMEOUT_MILLIS = 30_000;

    private final PacketFlow flow;
    private final LongSupplier clock;
    private final Map<Integer, Pending> pending = new LinkedHashMap<>();
    private long held;
    private @Nullable Integer abandoned;

    /**
     * Creates an assembler that uses the system clock.
     *
     * @param flow the direction of the frames that the assembler gets
     */
    public PartAssembler(PacketFlow flow) {
        this(flow, () -> System.nanoTime() / 1_000_000);
    }

    /**
     * Creates an assembler.
     *
     * @param flow the direction of the frames that the assembler gets
     * @param clock gives the time in milliseconds, from any fixed origin
     */
    PartAssembler(PacketFlow flow, LongSupplier clock) {
        this.flow = flow;
        this.clock = clock;
    }

    /**
     * @return the direction of the frames that the assembler gets
     */
    public PacketFlow flow() {
        return this.flow;
    }

    /**
     * Gives the most parts that a message can have in a direction: the message cap over the body bytes of the
     * largest part frame, rounded up.
     *
     * @param flow the direction of the message
     * @return the most parts
     */
    static int maxParts(PacketFlow flow) {
        return Math.ceilDiv(AtlantisFrame.maxMessageSize(flow), AtlantisFrame.maxFrameSize(flow) - FrameWriter.MAX_PART_HEADER_SIZE);
    }

    /**
     * Adds a part.
     *
     * @param part the part
     * @return the whole body of the message when this part completes it, or {@code null} while parts are missing
     *     or if the message was abandoned
     * @throws BadFrameException if the part passes a cap, does not agree with the earlier parts of its message,
     *     starts a message when {@link #MAX_PENDING} messages wait, or makes the bytes that the assembler holds pass the
     *     message cap
     */
    synchronized byte @Nullable [] accept(Part part) {
        dropStale();
        check(part);

        if (this.abandoned != null && this.abandoned == part.sequence()) {
            return null;
        }

        var message = this.pending.get(part.sequence());
        if (message == null) {
            if (this.pending.size() >= MAX_PENDING) {
                throw new BadFrameException("A part starts message " + part.sequence() + " while " + MAX_PENDING + " messages wait for parts");
            }

            message = new Pending(part.kind(), part.count(), part.length(), this.clock.getAsLong());
            this.pending.put(part.sequence(), message);
        }

        var budget = AtlantisFrame.maxMessageSize(this.flow);
        if (this.held + part.chunk().length > budget) {
            throw bad(part, "makes the held part bytes pass the budget of " + budget);
        }

        byte @Nullable [] body;
        try {
            body = message.add(part);
        } catch (BadFrameException e) {
            drop(part.sequence());
            throw e;
        }

        this.held += part.chunk().length;
        if (body != null) {
            drop(part.sequence());
        }

        return body;
    }

    /**
     * Drops a message that lost a part, and ignores its parts that come later. The sender sends the parts of one
     * message together, so only the last abandoned message can still get parts.
     *
     * @param sequence the sequence ID of the message
     */
    synchronized void abandon(int sequence) {
        this.drop(sequence);
        this.abandoned = sequence;
    }

    /**
     * Drops the messages that waited longer than {@link #TIMEOUT_MILLIS}. Call it from time to time, for example from
     * a tick, so that a peer that stops sending parts does not keep them.
     *
     * @return the number of messages that it dropped
     */
    public synchronized int expire() {
        return dropStale();
    }

    /**
     * @return the number of partial messages that the assembler holds
     */
    public synchronized int pending() {
        return this.pending.size();
    }

    /**
     * @return the number of part bytes that the assembler holds
     */
    synchronized long held() {
        return this.held;
    }

    /**
     * Checks the header of a part against the caps of the direction.
     *
     * @param part the part
     * @throws BadFrameException if the header passes a cap or is not valid
     */
    private void check(Part part) {
        var maxParts = maxParts(this.flow);
        if (part.count() < 2 || part.count() > maxParts) {
            throw bad(part, "has " + part.count() + " parts, not 2 to " + maxParts);
        }

        if (part.index() < 0 || part.index() >= part.count()) {
            throw bad(part, "has part index " + part.index() + " of " + part.count());
        }

        var maxMessageSize = AtlantisFrame.maxMessageSize(this.flow);
        if (part.length() < 1 || part.length() > maxMessageSize) {
            throw bad(part, "has a length of " + part.length() + " bytes, not 1 to " + maxMessageSize);
        }

        if (part.chunk().length == 0) {
            throw bad(part, "has an empty part");
        }
    }

    /**
     * Drops the messages that waited longer than {@link #TIMEOUT_MILLIS}.
     *
     * @return the number of messages that it dropped
     */
    private int dropStale() {
        var now = this.clock.getAsLong();
        var dropped = 0;
        var iterator = this.pending.values().iterator();
        while (iterator.hasNext()) {
            var message = iterator.next();
            if (now - message.started >= TIMEOUT_MILLIS) {
                this.held -= message.size;
                iterator.remove();
                dropped++;
            }
        }

        return dropped;
    }

    /**
     * Drops a message and its bytes.
     *
     * @param sequence the sequence ID of the message
     */
    private void drop(int sequence) {
        var message = this.pending.remove(sequence);
        if (message != null) {
            this.held -= message.size;
        }
    }

    /**
     * Makes the exception for a bad part, and drops the message that it belongs to.
     *
     * @param part the part
     * @param problem what is wrong, after the message name
     * @return the exception
     */
    private BadFrameException bad(Part part, String problem) {
        drop(part.sequence());
        return new BadFrameException("Message " + part.sequence() + " " + problem);
    }

    /**
     * One part frame, after its header is read.
     *
     * @param sequence the sequence ID of the message
     * @param kind the kind of the message, never {@link FrameKind#PART}
     * @param index the index of the part
     * @param count the number of parts of the message
     * @param length the length of the whole body of the message
     * @param chunk the body bytes in this part
     */
    record Part(int sequence, FrameKind kind, int index, int count, int length, byte[] chunk) {}

    /**
     * A message that waits for parts.
     */
    private static final class Pending {

        private final FrameKind kind;
        private final int length;
        private final long started;
        private final byte[][] chunks;
        private int received;
        private int size;

        /**
         * Creates a message from the header of its first part.
         *
         * @param kind the kind of the message
         * @param count the number of parts
         * @param length the length of the whole body
         * @param started when the first part came, in milliseconds
         */
        Pending(FrameKind kind, int count, int length, long started) {
            this.kind = kind;
            this.length = length;
            this.started = started;
            this.chunks = new byte[count][];
        }

        /**
         * Adds a part.
         *
         * @param part the part, whose header is checked against the caps
         * @return the whole body when this part completes it, or {@code null} while parts are missing
         * @throws BadFrameException if the part does not agree with the earlier parts, or the body passes its length
         *     or does not fill it; the message is then not changed
         */
        byte @Nullable [] add(Part part) {
            if (part.kind() != this.kind || part.count() != this.chunks.length || part.length() != this.length) {
                throw new BadFrameException("Message " + part.sequence() + " has parts with different headers");
            }

            if (this.chunks[part.index()] != null) {
                throw new BadFrameException("Message " + part.sequence() + " has part " + part.index() + " twice");
            }

            if (this.size + part.chunk().length > this.length) {
                throw new BadFrameException("Message " + part.sequence() + " has more than its length of " + this.length + " bytes");
            }

            var size = this.size + part.chunk().length;
            if (this.received + 1 == this.chunks.length && size != this.length) {
                throw new BadFrameException("Message " + part.sequence() + " has " + size + " of its " + this.length + " bytes");
            }

            this.chunks[part.index()] = part.chunk();
            this.size = size;
            this.received++;
            return this.received < this.chunks.length ? null : join();
        }

        /**
         * @return the chunks joined in order
         */
        private byte[] join() {
            var body = new byte[this.length];
            var offset = 0;
            for (var chunk : this.chunks) {
                System.arraycopy(chunk, 0, body, offset, chunk.length);
                offset += chunk.length;
            }

            return body;
        }
    }
}

package de.waterdu.atlantis.network.internal;

import net.minecraft.network.protocol.PacketFlow;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Joins the {@link FrameKind#PART} frames that one side of a connection gets in one direction. It holds one partial
 * message per sequence ID, at most {@link #MAX_PENDING} at once, so a peer that starts many messages and never ends
 * them holds at most {@link #MAX_PENDING} times the message cap. It drops a message whose parts do not all come within
 * {@link #TIMEOUT_MILLIS}. Parts that pass a cap or do not agree with each other are bad; the message they belong to is
 * dropped.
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
     * @throws BadFrameException if the part passes a cap, does not agree with the earlier parts of its message, or
     *     starts a message when {@link #MAX_PENDING} messages wait
     */
    synchronized byte @Nullable [] accept(Part part) {
        dropStale();
        check(part);

        var message = this.pending.get(part.sequence());
        if (message == null) {
            if (this.pending.size() >= MAX_PENDING) {
                throw new BadFrameException("A part starts message " + part.sequence() + " while " + MAX_PENDING + " messages wait for parts");
            }

            message = new Pending(part.kind(), part.count(), part.length(), this.clock.getAsLong());
            this.pending.put(part.sequence(), message);
        }

        byte @Nullable [] body;
        try {
            body = message.add(part);
        } catch (BadFrameException e) {
            this.pending.remove(part.sequence());
            throw e;
        }

        if (body != null) {
            this.pending.remove(part.sequence());
        }

        return body;
    }

    /**
     * @return the number of partial messages that the assembler holds
     */
    synchronized int pending() {
        return this.pending.size();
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
     */
    private void dropStale() {
        var now = this.clock.getAsLong();
        this.pending.values().removeIf(message -> now - message.started >= TIMEOUT_MILLIS);
    }

    /**
     * Makes the exception for a bad part, and drops the message that it belongs to.
     *
     * @param part the part
     * @param problem what is wrong, after the message name
     * @return the exception
     */
    private BadFrameException bad(Part part, String problem) {
        this.pending.remove(part.sequence());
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
    record Part(int sequence, FrameKind kind, int index, int count, int length, byte[] chunk) {
    }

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

            this.chunks[part.index()] = part.chunk();
            this.size += part.chunk().length;
            this.received++;
            if (this.received < this.chunks.length) {
                return null;
            }

            if (this.size != this.length) {
                throw new BadFrameException("Message " + part.sequence() + " has " + this.size + " of its " + this.length + " bytes");
            }

            return join();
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

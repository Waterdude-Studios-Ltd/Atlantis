package de.waterdu.atlantis.network.internal;

/**
 * Limits the rate of the frames of one side of a connection, and the rate of their bytes. The server decodes each
 * message of a client on its thread. A valid message can cost up to the text budget of {@link RecordCodec#decode},
 * and a large message with many item stacks costs about 100 ms for each MiB, so a client that sends many small
 * messages or some large ones could keep the server thread busy. Each limit is a token bucket:
 * {@link #FRAMES_PER_SECOND} frames and {@link #BYTES_PER_SECOND} bytes each second, after a burst. A frame must be
 * within both limits, and takes nothing from either if it is above one.
 * <p>
 * A client sends at most {@link #SEND_BURST} frames and {@link #SEND_BYTE_BURST} bytes at once
 * ({@link #forSending()}). The server counts each frame at the time when it came on the network thread
 * ({@link AtlantisFrame#receivedNanos()}), so a server thread that stalls costs the client nothing. But frames that the
 * client sent apart can come together after a delay of the network. Thus the server allows a larger burst, of
 * {@link #RECEIVE_BURST} frames and {@link #RECEIVE_BYTE_BURST} bytes ({@link #forReceiving()}). The difference is the
 * frames of two seconds and the bytes of three seconds at the rate. So the server never drops a frame of an honest
 * client, also when two seconds of its frames come together. The difference also holds the hello of the client, which
 * the client sends one time in each configuration without a check of its limit, so that a large message just before a
 * reconfiguration does not stop the hello.
 * <p>
 * Both sides keep the limits across connections: the server for each player ({@link ReceiveRate}), so that a client that
 * joins again and again does not get a new burst each time, and the client for itself, so that it stays below the server
 * also then.
 * <p>
 * The server drops a frame above a limit, and counts at most one bad frame for each second in which frames went above
 * it. Thus only a client that stays above the limit for {@link BadFrames#LIMIT} seconds is disconnected. A message that
 * loses a part this way is dropped as a whole ({@link FrameReader#abandon}). A client checks its limits before it sends,
 * and does not send a unit of frames that would go above one.
 * <p>
 * An honest client stays far below the limits: a client part that sends one message each client tick sends 20 frames
 * each second, and the byte burst of a client holds one message of the largest size, which comes in 33 parts, and
 * 256 KiB of other messages.
 */
public final class FrameRate {

    /**
     * The number of frames that a side can send each second, after the burst.
     */
    public static final int FRAMES_PER_SECOND = 100;

    /**
     * The number of frames that a client sends at once, at most.
     */
    public static final int SEND_BURST = 200;

    /**
     * The number of frames that the server takes from one client at once, twice {@link #SEND_BURST}.
     */
    public static final int RECEIVE_BURST = 2 * SEND_BURST;

    /**
     * The number of bytes that a side can send each second, after the burst: 256 KiB.
     */
    public static final int BYTES_PER_SECOND = 256 * 1024;

    /**
     * The number of bytes that a client sends at once, at most: 1.25 MiB, which is one message of
     * {@link AtlantisFrame#MAX_SERVERBOUND_MESSAGE_SIZE} and the bytes of one second.
     */
    public static final int SEND_BYTE_BURST = AtlantisFrame.MAX_SERVERBOUND_MESSAGE_SIZE + BYTES_PER_SECOND;

    /**
     * The number of bytes that the server takes from one client at once: 2 MiB, which is {@link #SEND_BYTE_BURST} and
     * the bytes of three seconds.
     */
    public static final int RECEIVE_BYTE_BURST = SEND_BYTE_BURST + 3 * BYTES_PER_SECOND;

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final Bucket frames;
    private final Bucket bytes;
    private boolean counted;
    private long lastCountedNanos;

    /**
     * Creates full buckets.
     *
     * @param frameBurst the number of frames that the frame bucket holds
     * @param byteBurst the number of bytes that the byte bucket holds
     */
    private FrameRate(int frameBurst, int byteBurst) {
        this.frames = new Bucket(frameBurst, FRAMES_PER_SECOND);
        this.bytes = new Bucket(byteBurst, BYTES_PER_SECOND);
    }

    /**
     * @return the limits of the frames that a client sends, with bursts of {@link #SEND_BURST} frames and
     *     {@link #SEND_BYTE_BURST} bytes
     */
    public static FrameRate forSending() {
        return new FrameRate(SEND_BURST, SEND_BYTE_BURST);
    }

    /**
     * @return the limits of the frames that a server gets from one client, with bursts of {@link #RECEIVE_BURST}
     *     frames and {@link #RECEIVE_BYTE_BURST} bytes
     */
    public static FrameRate forReceiving() {
        return new FrameRate(RECEIVE_BURST, RECEIVE_BYTE_BURST);
    }

    /**
     * Takes one frame that this side got from the buckets.
     *
     * @param size the number of bytes of the frame
     * @param nowNanos the time of the frame in nanoseconds, from any fixed origin
     * @return whether the frame is within the limits, or is dropped, and if so whether it counts as a bad frame
     */
    public synchronized Result acquire(int size, long nowNanos) {
        if (this.take(1, size, nowNanos)) {
            return Result.PASS;
        }

        if (this.counted && nowNanos - this.lastCountedNanos < NANOS_PER_SECOND) {
            return Result.DROP;
        }

        this.counted = true;
        this.lastCountedNanos = nowNanos;
        return Result.DROP_AND_COUNT;
    }

    /**
     * Takes the frames of one unit that this side sends from the buckets, all or none.
     *
     * @param count the number of frames of the unit
     * @param size the number of bytes of all frames of the unit
     * @param nowNanos the time of the send in nanoseconds, from any fixed origin
     * @return {@code true} if the unit is within the limits, {@code false} if it is not to be sent
     */
    public synchronized boolean tryAcquire(int count, long size, long nowNanos) {
        return this.take(count, size, nowNanos);
    }

    /**
     * Refills the buckets for the time that passed, then takes frames and bytes if there are enough of both.
     *
     * @param count the number of frames to take
     * @param size the number of bytes to take
     * @param nowNanos the time in nanoseconds, from any fixed origin
     * @return {@code true} if the frames and bytes were taken
     */
    private boolean take(int count, long size, long nowNanos) {
        this.frames.refill(nowNanos);
        this.bytes.refill(nowNanos);
        if (!this.frames.holds(count) || !this.bytes.holds(size)) {
            return false;
        }

        this.frames.take(count);
        this.bytes.take(size);
        return true;
    }

    /**
     * Checks if the limits are as if nothing was taken, so that a new one can replace this one.
     *
     * @param nowNanos the time in nanoseconds, from the origin of the other calls
     * @return {@code true} if both buckets are full
     */
    public synchronized boolean isFull(long nowNanos) {
        this.frames.refill(nowNanos);
        this.bytes.refill(nowNanos);
        return this.frames.isFull() && this.bytes.isFull();
    }

    /**
     * What happens to a frame that a side got.
     */
    public enum Result {

        /**
         * The frame is within the limits.
         */
        PASS,

        /**
         * The frame is above a limit and is dropped. It does not count, because a frame above a limit already counted
         * in the last second.
         */
        DROP,

        /**
         * The frame is above a limit, is dropped and counts as a bad frame.
         */
        DROP_AND_COUNT
    }

    /**
     * A token bucket. It counts in billionths of a token, so that a refill for a short time loses nothing.
     */
    private static final class Bucket {

        private final long capacity;
        private final long perSecond;
        private final long nanosToFill;
        private long level;
        private long lastNanos;
        private boolean started;

        /**
         * Creates a full bucket.
         *
         * @param capacity the number of tokens that the bucket holds
         * @param perSecond the number of tokens that come each second
         */
        Bucket(long capacity, long perSecond) {
            this.capacity = capacity * NANOS_PER_SECOND;
            this.perSecond = perSecond;
            this.nanosToFill = Math.ceilDiv(this.capacity, perSecond);
            this.level = this.capacity;
        }

        /**
         * Adds the tokens of the time that passed since the last refill, up to the capacity.
         *
         * @param nowNanos the time in nanoseconds, from any fixed origin
         */
        void refill(long nowNanos) {
            if (!this.started) {
                this.started = true;
                this.lastNanos = nowNanos;
                return;
            }

            var elapsed = nowNanos - this.lastNanos;
            if (elapsed <= 0) {
                return;
            }

            this.level = Math.min(this.capacity, this.level + Math.min(elapsed, this.nanosToFill) * this.perSecond);
            this.lastNanos = nowNanos;
        }

        /**
         * @param tokens a number of tokens
         * @return {@code true} if the bucket holds at least the tokens
         */
        boolean holds(long tokens) {
            return this.level >= tokens * NANOS_PER_SECOND;
        }

        /**
         * @return {@code true} if the bucket holds its capacity
         */
        boolean isFull() {
            return this.level == this.capacity;
        }

        /**
         * Removes tokens that the bucket {@link #holds}.
         *
         * @param tokens the number of tokens
         */
        void take(long tokens) {
            this.level -= tokens * NANOS_PER_SECOND;
        }
    }
}

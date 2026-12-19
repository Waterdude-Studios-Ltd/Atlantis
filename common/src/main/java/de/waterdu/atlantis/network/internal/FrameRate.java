package de.waterdu.atlantis.network.internal;

/**
 * Limits the rate of the frames of one side of a connection. Each valid message can cost the server up to the text
 * budget of {@link RecordCodec#decode} to read, so a client that sends many small valid messages could keep the
 * server thread busy. The limit is a token bucket: {@link #FRAMES_PER_SECOND} frames each second, after a burst.
 * <p>
 * A client sends at most {@link #SEND_BURST} frames at once ({@link #forSending()}). The server checks the frames
 * when its thread handles them, so frames that the client sent apart can reach the check together, for example after
 * a tick that took long. Thus the server allows a burst of {@link #RECEIVE_BURST}, twice the burst of the client
 * ({@link #forReceiving()}): a client that keeps to its own limit sends at most {@link #SEND_BURST} frames plus the
 * frames of the time that passed, and the server takes up to {@link #SEND_BURST} more frames at once, the frames of two
 * seconds at the rate. So the server never drops a frame of an honest client, also when two seconds of its frames come
 * together, and never drops one part of a message that the client sent whole.
 * <p>
 * The server drops a frame above the limit, and counts at most one bad frame for each second in which frames went
 * above it. A server that stalled can get the frames of the stall at once, such as on Fabric, which hands frames to
 * the server thread: such a burst costs the client at most one bad frame, and only a client that stays above the limit
 * for {@link BadFrames#LIMIT} seconds is disconnected. A client checks the same limit before it sends, and does not
 * send a unit of frames that would go above it.
 * <p>
 * An honest client stays far below the limit: a client part that sends one message each client tick sends 20 frames
 * each second, and the largest serverbound message comes in 33 parts.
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

    private static final long NANOS_PER_FRAME = 1_000_000_000L / FRAMES_PER_SECOND;
    private static final long COUNT_INTERVAL_NANOS = 1_000_000_000L;

    private final int burst;
    private long tokens;
    private long lastNanos;
    private boolean started;
    private boolean counted;
    private long lastCountedNanos;

    /**
     * Creates a full bucket.
     *
     * @param burst the number of frames that the bucket holds
     */
    private FrameRate(int burst) {
        this.burst = burst;
        this.tokens = burst;
    }

    /**
     * @return a bucket for the frames that a client sends, with a burst of {@link #SEND_BURST}
     */
    public static FrameRate forSending() {
        return new FrameRate(SEND_BURST);
    }

    /**
     * @return a bucket for the frames that a server gets from one client, with a burst of {@link #RECEIVE_BURST}
     */
    public static FrameRate forReceiving() {
        return new FrameRate(RECEIVE_BURST);
    }

    /**
     * Takes one frame that this side got from the bucket.
     *
     * @param nowNanos the time of the frame in nanoseconds, from any fixed origin
     * @return whether the frame is within the limit, or is dropped, and if so whether it counts as a bad frame
     */
    public synchronized Result acquire(long nowNanos) {
        if (this.take(1, nowNanos)) {
            return Result.PASS;
        }

        if (this.counted && nowNanos - this.lastCountedNanos < COUNT_INTERVAL_NANOS) {
            return Result.DROP;
        }

        this.counted = true;
        this.lastCountedNanos = nowNanos;
        return Result.DROP_AND_COUNT;
    }

    /**
     * Takes the frames of one unit that this side sends from the bucket, all or none.
     *
     * @param count the number of frames of the unit
     * @param nowNanos the time of the send in nanoseconds, from any fixed origin
     * @return {@code true} if the unit is within the limit, {@code false} if it is not to be sent
     */
    public synchronized boolean tryAcquire(int count, long nowNanos) {
        return this.take(count, nowNanos);
    }

    /**
     * Refills the bucket for the time that passed, then takes tokens if there are enough.
     *
     * @param count the number of tokens to take
     * @param nowNanos the time in nanoseconds, from any fixed origin
     * @return {@code true} if the tokens were taken
     */
    private boolean take(int count, long nowNanos) {
        if (!this.started) {
            this.started = true;
            this.lastNanos = nowNanos;
        }

        var elapsed = nowNanos - this.lastNanos;
        if (elapsed >= NANOS_PER_FRAME) {
            var refill = elapsed / NANOS_PER_FRAME;
            this.tokens = Math.min(this.burst, this.tokens + refill);
            this.lastNanos += refill * NANOS_PER_FRAME;
        }

        if (this.tokens < count) {
            return false;
        }

        this.tokens -= count;
        return true;
    }

    /**
     * What happens to a frame that a side got.
     */
    public enum Result {

        /**
         * The frame is within the limit.
         */
        PASS,

        /**
         * The frame is above the limit and is dropped. It does not count, because a frame above the limit already
         * counted in the last second.
         */
        DROP,

        /**
         * The frame is above the limit, is dropped and counts as a bad frame.
         */
        DROP_AND_COUNT
    }
}

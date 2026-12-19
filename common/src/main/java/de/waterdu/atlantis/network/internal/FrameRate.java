package de.waterdu.atlantis.network.internal;

/**
 * Limits the rate of the frames that a server gets from one client. Each valid message can cost the server up to the
 * text budget of {@link RecordCodec#decode} to read, so a client that sends many small valid messages could keep the
 * server thread busy. The limit is a token bucket: the client can send {@link #BURST} frames at once, and after that
 * {@link #FRAMES_PER_SECOND} frames each second. A frame above the limit is dropped and counts as a bad frame, so a
 * client that keeps above it is disconnected at the bad frame limit.
 * <p>
 * An honest client stays far below the limit: a client part that sends one message each client tick sends 20 frames
 * each second, and the largest serverbound message comes in 33 parts.
 */
public final class FrameRate {

    /**
     * The number of frames that a client can send each second, after the burst.
     */
    public static final int FRAMES_PER_SECOND = 100;

    /**
     * The number of frames that a client can send at once.
     */
    public static final int BURST = 200;

    private static final long NANOS_PER_FRAME = 1_000_000_000L / FRAMES_PER_SECOND;

    private long tokens = BURST;
    private long lastNanos;
    private boolean started;

    /**
     * Takes one frame from the bucket.
     *
     * @param nowNanos the time of the frame in nanoseconds, from any fixed origin
     * @return {@code true} if the frame is within the limit, {@code false} if it is to be dropped
     */
    public synchronized boolean tryAcquire(long nowNanos) {
        if (!this.started) {
            this.started = true;
            this.lastNanos = nowNanos;
        }

        var elapsed = nowNanos - this.lastNanos;
        if (elapsed >= NANOS_PER_FRAME) {
            var refill = elapsed / NANOS_PER_FRAME;
            this.tokens = Math.min(BURST, this.tokens + refill);
            this.lastNanos += refill * NANOS_PER_FRAME;
        }

        if (this.tokens <= 0) {
            return false;
        }

        this.tokens--;
        return true;
    }
}

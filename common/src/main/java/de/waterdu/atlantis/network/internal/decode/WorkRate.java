package de.waterdu.atlantis.network.internal.decode;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.network.internal.frame.FrameRate;
import de.waterdu.atlantis.network.internal.frame.HandlerFaults;
import de.waterdu.atlantis.network.internal.frame.ReceiveRate;
import org.jetbrains.annotations.VisibleForTesting;

import java.lang.management.ManagementFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Limits the time that the server takes to decode the messages of one player. The bytes of a message do not show how long
 * its decode takes, so {@link FrameRate} cannot limit it. The limit is a time for each second and a burst, which are
 * settings ({@link Settings#getNetworkDecodeMillisPerSecond()} and {@link Settings#getNetworkDecodeBurstMillis()}), as
 * the longest time of one decode is ({@link Settings#getNetworkDecodeMessageMillis()}). A second limit of each player is
 * for the packets of vanilla with item stacks ({@link #forItemPackets()}).
 * <p>
 * The time is the CPU time of the thread, so a pause of the garbage collector or another process does not count. On a JVM
 * that does not give it, it is the time that passed.
 * <p>
 * A decode starts only if the player has at least the longest time of one decode left. So no decode stops in the middle
 * because of the messages before it, a message that is refused costs nothing, and a client that tries again in the
 * meantime does not make the wait longer. The time that a decode took counts also if it fails.
 * <p>
 * All open connections of a player share one limit ({@link ReceiveRate}). A decode does not hold the lock of the limit,
 * so decodes on other threads and the server tick do not wait for it.
 */
public final class WorkRate {

    private static final long NANOS_PER_SECOND = TimeUnit.SECONDS.toNanos(1);

    /**
     * The seconds of the share that one packet with item stacks can take.
     */
    static final long PACKET_SECONDS = 5L;

    /**
     * The seconds of the share that the packets with item stacks can take at once.
     */
    static final long BURST_SECONDS = 20L;

    private static final int MIN_ITEM_PACKET_MILLIS = 20;

    private static final int LOOKUPS_PER_SECOND = 10;

    private static final int LOOKUPS_AT_ONCE = 200;

    private static final LongSupplier CPU_TIME = cpuTime();

    private final DecodeKind kind;
    private final LongSupplier clock;
    private final LongSupplier burst;
    private final LongSupplier share;
    private final LongSupplier message;
    private final HandlerFaults drops = new HandlerFaults();
    private boolean started;
    private long lastNanos;
    private long left;

    /**
     * Creates a limit of messages with the CPU time of the thread and the values of the settings.
     */
    public WorkRate() {
        this(CPU_TIME, () -> TimeUnit.MILLISECONDS.toNanos(Settings.get().getNetworkDecodeBurstMillis()),
            () -> TimeUnit.MILLISECONDS.toNanos(Settings.get().getNetworkDecodeMillisPerSecond()),
            () -> TimeUnit.MILLISECONDS.toNanos(Settings.get().getNetworkDecodeMessageMillis()));
    }

    /**
     * Creates a limit of messages.
     *
     * @param clock gives the time of a decode in nanoseconds, from any fixed origin
     * @param burst gives the time that the player can use at once, in nanoseconds
     * @param share gives the time that the player gets each second, in nanoseconds
     * @param message gives the longest time of one decode, in nanoseconds, at most the burst
     */
    WorkRate(LongSupplier clock, LongSupplier burst, LongSupplier share, LongSupplier message) {
        this(DecodeKind.MESSAGE, clock, burst, share, message);
    }

    /**
     * Creates a limit.
     *
     * @param kind what the decodes read
     * @param clock gives the time of a decode in nanoseconds, from any fixed origin
     * @param burst gives the time that the player can use at once, in nanoseconds
     * @param share gives the time that the player gets each second, in nanoseconds
     * @param message gives the longest time of one decode, in nanoseconds, at most the burst
     */
    WorkRate(DecodeKind kind, LongSupplier clock, LongSupplier burst, LongSupplier share, LongSupplier message) {
        this.kind = kind;
        this.clock = clock;
        this.burst = burst;
        this.share = share;
        this.message = message;
    }

    /**
     * Creates a limit of the packets of vanilla with item stacks. One setting gives all three times
     * ({@link Settings#getNetworkItemPacketMillisPerSecond()}): one packet can take {@link #PACKET_SECONDS} seconds of the
     * share, and all packets at once can take {@link #BURST_SECONDS} seconds of it.
     *
     * @return the limit
     */
    public static WorkRate forItemPackets() {
        return forItemPackets(CPU_TIME, () -> {
            var millis = Settings.get().getNetworkItemPacketMillisPerSecond();
            return TimeUnit.MILLISECONDS.toNanos(Math.max(millis, MIN_ITEM_PACKET_MILLIS));
        });
    }

    /**
     * Creates a limit of the packets of vanilla with item stacks.
     *
     * @param clock gives the time of a decode in nanoseconds, from any fixed origin
     * @param share gives the time that the player gets each second, in nanoseconds
     * @return the limit
     */
    static WorkRate forItemPackets(LongSupplier clock, LongSupplier share) {
        return new WorkRate(DecodeKind.ITEM_PACKET, clock, () -> BURST_SECONDS * share.getAsLong(), share, () -> PACKET_SECONDS * share.getAsLong());
    }

    /**
     * Runs a decode, and takes its time from the player, also if it fails.
     *
     * @param bytes the bytes that the decode can read
     * @param nowNanos the time in nanoseconds, from any fixed origin
     * @param decode the decode
     * @param <T> the type of the result
     * @return the result
     * @throws OverworkException if the player has too little time left, or the decode takes too long
     */
    public <T> T run(int bytes, long nowNanos, Function<DecodeWork, T> decode) {
        return this.run(this.kind, bytes, nowNanos, decode);
    }

    /**
     * Runs a decode of another kind in this limit, and takes its time from the player, also if it fails.
     *
     * @param kind what the decode reads
     * @param bytes the bytes that the decode can read
     * @param nowNanos the time in nanoseconds, from any fixed origin
     * @param decode the decode
     * @param <T> the type of the result
     * @return the result
     * @throws OverworkException if the player has too little time left, or the decode takes too long
     */
    <T> T run(DecodeKind kind, int bytes, long nowNanos, Function<DecodeWork, T> decode) {
        var longest = this.message.getAsLong();
        this.start(kind, nowNanos, longest);
        var work = new DecodeWork(this.clock, bytes, longest, kind, this.lookupNanos());
        try {
            return decode.apply(work);
        } finally {
            this.take(work.nanos());
        }
    }

    /**
     * Gives the price of a player head without a complete profile. It follows the time of the player, so a higher setting does
     * not buy more lookups: a player can start {@link #LOOKUPS_PER_SECOND} each second, which is what one thread can do, and
     * {@link #LOOKUPS_AT_ONCE} at once.
     *
     * @return the time in nanoseconds
     */
    private long lookupNanos() {
        return Math.max(this.share.getAsLong() / LOOKUPS_PER_SECOND, this.burst.getAsLong() / LOOKUPS_AT_ONCE);
    }

    /**
     * Takes time from the player without a decode.
     *
     * @param nowNanos the time in nanoseconds, from any fixed origin
     * @param nanos the time to take, in nanoseconds
     */
    @VisibleForTesting
    synchronized void take(long nowNanos, long nanos) {
        this.refill(nowNanos);
        this.take(nanos);
    }

    /**
     * Records a message that was dropped, and tells if the log gets a line for it, which is at most one each minute.
     *
     * @param nowNanos the time in nanoseconds, from any fixed origin
     * @return {@code -1} if there is no line; otherwise the number of messages that were dropped since the last line
     */
    public int recordDrop(long nowNanos) {
        return this.drops.record(TimeUnit.NANOSECONDS.toMillis(nowNanos));
    }

    /**
     * Checks if the limit is as if nothing was used, so that a new one can replace this one.
     *
     * @param nowNanos the time in nanoseconds, from the origin of the other calls
     * @return {@code true} if the player has the whole burst
     */
    public synchronized boolean isFull(long nowNanos) {
        this.refill(nowNanos);
        return this.left >= this.burst.getAsLong();
    }

    /**
     * Checks that the player has the time for one decode.
     *
     * @param kind what the decode reads
     * @param nowNanos the time in nanoseconds, from any fixed origin
     * @param longest the longest time of the decode, in nanoseconds
     * @throws OverworkException if it does not. Its message tells the wait.
     */
    private synchronized void start(DecodeKind kind, long nowNanos, long longest) {
        this.refill(nowNanos);
        if (this.left >= longest) {
            return;
        }

        var seconds = Math.ceilDiv(longest - this.left, this.share.getAsLong());
        throw kind.noTimeLeft(seconds);
    }

    /**
     * Takes time. The debt is at most one burst, so the wait of the player has an end that is near.
     *
     * @param nanos the time in nanoseconds
     */
    private synchronized void take(long nanos) {
        this.left = Math.max(this.left - Math.max(0L, nanos), -this.burst.getAsLong());
    }

    /**
     * Adds the time that the player got since the last call.
     *
     * @param nowNanos the time in nanoseconds, from any fixed origin
     */
    private void refill(long nowNanos) {
        var burst = this.burst.getAsLong();
        if (!this.started) {
            this.started = true;
            this.lastNanos = nowNanos;
            this.left = burst;
            return;
        }

        var elapsed = nowNanos - this.lastNanos;
        if (elapsed <= 0L) {
            return;
        }

        var gained = (double) elapsed * this.share.getAsLong() / NANOS_PER_SECOND;
        this.left = (long) Math.min(burst, this.left + gained);
        this.lastNanos = nowNanos;
    }

    /**
     * @return the CPU time of the current thread, or the time that passes if the JVM does not give it
     */
    private static LongSupplier cpuTime() {
        var threads = ManagementFactory.getThreadMXBean();
        try {
            threads.setThreadCpuTimeEnabled(true);
        } catch (UnsupportedOperationException | SecurityException e) {
            AtlantisLogger.debug("The CPU time of threads cannot be turned on: {}", e.toString());
        }

        return withFallback(threads.isCurrentThreadCpuTimeSupported() ? threads::getCurrentThreadCpuTime : () -> -1L, System::nanoTime);
    }

    /**
     * Gives a clock that changes to another one for good when the first gives a negative time, and then logs one line.
     *
     * @param cpu gives the CPU time, or a negative number if the JVM does not give it
     * @param passed gives the time that passes
     * @return the clock
     */
    static LongSupplier withFallback(LongSupplier cpu, LongSupplier passed) {
        var fallback = new AtomicBoolean();
        return () -> {
            var nanos = fallback.get() ? -1L : cpu.getAsLong();
            if (nanos >= 0L) {
                return nanos;
            }

            if (fallback.compareAndSet(false, true)) {
                AtlantisLogger.warn("The JVM does not give the CPU time of threads. "
                    + "The limits of the decode time of messages use the time that passes, so a pause of the server counts too.");
            }

            return passed.getAsLong();
        };
    }
}

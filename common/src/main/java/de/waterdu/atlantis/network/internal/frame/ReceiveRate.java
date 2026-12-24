package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.network.internal.decode.ItemPackets;
import de.waterdu.atlantis.network.internal.decode.WorkRate;
import de.waterdu.atlantis.network.internal.handshake.Handshake;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The part of one connection in the limits of what the server takes from one player: the {@link FrameRate} of its frames
 * and the {@link WorkRate} of the decode of its messages, and another one for the packets of vanilla with item stacks
 * ({@link ItemPackets}). It is an attachment of the {@link ConnectionFrames} of the connection. All open connections of the
 * player share the limits, because vanilla lets two connections of one account be in the configuration phase at the same
 * time.
 * <p>
 * The rate stays under the UUID of the player after the last connection closed, so that the next one goes on with it. It
 * stays only until its limits are full again, with the default settings at most about 40 seconds: {@link #expire(long)}
 * removes it then, and {@link #clear()} removes every rate when the server stopped. So a player who does not come back leaves
 * nothing.
 */
public final class ReceiveRate implements AutoCloseable {

    private static final Map<UUID, Shared> RATES = new ConcurrentHashMap<>();

    private final UUID player;
    private final Shared shared;
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * Joins the rate of a player, and makes it first if there is none.
     *
     * @param player the UUID of the player
     */
    private ReceiveRate(UUID player) {
        this.player = player;
        this.shared = RATES.compute(player, (uuid, known) -> {
            var shared = known == null ? new Shared() : known;
            shared.open++;
            return shared;
        });
    }

    /**
     * Gives the rate of a connection, and joins the rate of its player first if the connection did not.
     *
     * @param connection the frame state of the connection
     * @param player the UUID of the player of the connection
     * @return the rate
     */
    static FrameRate of(ConnectionFrames connection, UUID player) {
        return connection.attachment(ReceiveRate.class, () -> new ReceiveRate(player)).shared.rate;
    }

    /**
     * Gives the limit of the decode time of a connection, and joins the limits of its player first if the connection did not.
     *
     * @param connection the frame state of the connection
     * @param player the UUID of the player of the connection
     * @return the limit
     */
    public static WorkRate workOf(ConnectionFrames connection, UUID player) {
        return connection.attachment(ReceiveRate.class, () -> new ReceiveRate(player)).shared.work;
    }

    /**
     * Gives the limit of the decode time of the packets of vanilla with item stacks, and joins the limits of the player of
     * the connection first if the connection did not.
     *
     * @param connection the frame state of the connection
     * @param player the UUID of the player of the connection
     * @return the limit
     */
    public static WorkRate itemsOf(ConnectionFrames connection, UUID player) {
        return connection.attachment(ReceiveRate.class, () -> new ReceiveRate(player)).shared.items;
    }

    /**
     * Forgets each rate that no open connection uses and whose limits are full again. The server tick calls it once a
     * second.
     *
     * @param nowNanos the time in nanoseconds, from the origin of {@link System#nanoTime()}
     */
    static void expire(long nowNanos) {
        for (var player : RATES.keySet()) {
            RATES.computeIfPresent(player, (uuid, shared) -> shared.isUnused(nowNanos) ? null : shared);
        }
    }

    /**
     * Forgets every rate. {@link Handshake#onServerStopped()} calls it. A connection that closes later brings none back.
     */
    public static void clear() {
        RATES.clear();
    }

    /**
     * @param player the UUID of a player
     * @return {@code true} if a rate of the player is kept or used by an open connection
     */
    static boolean knows(UUID player) {
        return RATES.containsKey(player);
    }

    /**
     * Leaves the rate of the player, and forgets it if no other connection uses it and its limits are full. A second
     * close does nothing.
     */
    @Override
    public void close() {
        if (!this.closed.compareAndSet(false, true)) {
            return;
        }

        RATES.computeIfPresent(this.player, (uuid, known) -> {
            if (known != this.shared) {
                return known;
            }

            known.open--;
            return known.isUnused(System.nanoTime()) ? null : known;
        });
    }

    /**
     * The limits of one player, and the number of open connections that use it. The number changes only inside an atomic
     * change of {@link #RATES}.
     */
    private static final class Shared {

        private final FrameRate rate = FrameRate.forReceiving();
        private final WorkRate work = new WorkRate();
        private final WorkRate items = WorkRate.forItemPackets();
        private int open;

        /**
         * @param nowNanos the time in nanoseconds, from the origin of {@link System#nanoTime()}
         * @return {@code true} if no open connection uses the rate and a new one can replace it
         */
        private boolean isUnused(long nowNanos) {
            return this.open == 0 && this.rate.isFull(nowNanos) && this.work.isFull(nowNanos) && this.items.isFull(nowNanos);
        }
    }
}

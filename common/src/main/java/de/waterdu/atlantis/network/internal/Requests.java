package de.waterdu.atlantis.network.internal;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.network.AddonRequestException;
import de.waterdu.atlantis.network.AddonRequestException.Reason;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * The requests that a client sent on one connection and that wait for their reply. It is an attachment of the
 * {@link ConnectionFrames} of the connection, so the connection closes it when it handles its disconnection, and each
 * request that still waits then fails at once. A request that comes after the close fails at once too.
 * <p>
 * Each request has a number, which its reply carries back. A request that gets no reply within {@link #TIMEOUT} fails
 * when {@link #expireAll(long)} runs, which the client tick calls. A table whose connection is no longer connected is
 * closed there too, for a connection that never handles its disconnection. The futures complete outside the lock of
 * the table. A teardown of an addon completes them on the client main thread. The start of a configuration fails each
 * request that waits ({@link #onConfigurationStart()}).
 */
public final class Requests implements AutoCloseable {

    /**
     * How long a request waits for its reply.
     */
    public static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final Set<Requests> OPEN = ConcurrentHashMap.newKeySet();

    private final BooleanSupplier connected;
    private final Executor executor;
    private final Map<Integer, Pending> pending = new HashMap<>();
    private int next = 1;
    private boolean closed;

    /**
     * Creates the table of a connection.
     *
     * @param connected tells if the connection is still connected
     * @param executor runs a task on the client main thread
     */
    public Requests(BooleanSupplier connected, Executor executor) {
        this.connected = connected;
        this.executor = executor;
        OPEN.add(this);
    }

    /**
     * Fails the requests of every open table that waited longer than {@link #TIMEOUT}, and closes each table whose
     * connection is no longer connected.
     *
     * @param nowNanos the time in nanoseconds, from the origin of {@link System#nanoTime()}
     */
    public static void expireAll(long nowNanos) {
        for (var requests : List.copyOf(OPEN)) {
            if (requests.connected.getAsBoolean()) {
                requests.expire(nowNanos);
            } else {
                requests.close();
            }
        }
    }

    /**
     * Fails the requests of an addon in every open table, when the addon is torn down. The teardown can run on another
     * thread, such as the thread of an integrated server, so each table fails the requests on the client main thread.
     *
     * @param addonId the ID of the addon
     */
    public static void failAddon(String addonId) {
        for (var requests : List.copyOf(OPEN)) {
            requests.executor.execute(() -> requests.failAll(pending -> pending.addonId().equals(addonId), "Addon " + addonId + " was unloaded"));
        }
    }

    /**
     * Closes every open table. Use only in tests.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        for (var requests : List.copyOf(OPEN)) {
            requests.close();
        }
    }

    /**
     * Adds a request that waits for its reply. On a closed table it fails the future at once.
     *
     * @param pending the request
     * @return the number of the request, or {@code 0} if the table is closed
     */
    public int add(Pending pending) {
        synchronized (this) {
            if (!this.closed) {
                var number = this.next;
                this.next = this.next == Integer.MAX_VALUE ? 1 : this.next + 1;
                this.pending.put(number, pending);
                return number;
            }
        }

        pending.future().completeExceptionally(new AddonRequestException("The connection to the server closed", Reason.NOT_HANDLED));
        return 0;
    }

    /**
     * Removes a request, for example when its reply comes.
     *
     * @param number the number of the request
     * @return the request, or {@code null} if no request with the number waits
     */
    public synchronized @Nullable Pending remove(int number) {
        return this.pending.remove(number);
    }

    /**
     * Fails one request that this client could not send, with {@link Reason#NOT_HANDLED}.
     *
     * @param number the number of the request
     * @param message why the request failed
     * @return {@code true} if the request waited
     */
    public boolean fail(int number, String message) {
        var removed = this.remove(number);
        if (removed == null) {
            return false;
        }

        removed.future().completeExceptionally(new AddonRequestException(message, Reason.NOT_HANDLED));
        return true;
    }

    /**
     * Fails each request of this table that waited longer than {@link #TIMEOUT}.
     *
     * @param nowNanos the time in nanoseconds, from the origin of {@link System#nanoTime()}
     * @return the number of failed requests
     */
    public int expire(long nowNanos) {
        return this.failAll(pending -> nowNanos - pending.sentNanos() >= TIMEOUT.toNanos(), "The request timed out after " + TIMEOUT.toSeconds() + " seconds");
    }

    /**
     * Fails each request that waits, when the connection goes back into configuration. The server drops a request that
     * comes after the start, and the client drops a reply that comes in the configuration phase, so no reply can be
     * relied on. The server drops a reply that a stage gives after the next login, because it belongs to the old listener of the
     * player. The table stays open, and the numbers go on, so a late reply never completes a request of the next login.
     *
     * @return the number of failed requests
     */
    public int onConfigurationStart() {
        return this.failAll(pending -> true, "The player is reconfigured, so the reply is lost");
    }

    /**
     * @return the number of requests that wait
     */
    public synchronized int size() {
        return this.pending.size();
    }

    /**
     * Closes the table: fails each request that waits, and fails each later request at once. A second close does
     * nothing.
     */
    @Override
    public void close() {
        List<Pending> closing;
        synchronized (this) {
            if (this.closed) {
                return;
            }

            this.closed = true;
            closing = new ArrayList<>(this.pending.values());
            this.pending.clear();
        }

        OPEN.remove(this);
        for (var request : closing) {
            request.future().completeExceptionally(new AddonRequestException("The connection to the server closed", Reason.UNKNOWN));
        }
    }

    /**
     * Fails each request that matches, with {@link Reason#UNKNOWN}: the server got it and possibly handled it.
     *
     * @param filter selects the requests to fail
     * @param message why the requests failed
     * @return the number of failed requests
     */
    private int failAll(Predicate<Pending> filter, String message) {
        var failed = new ArrayList<Pending>();
        synchronized (this) {
            var iterator = this.pending.values().iterator();
            while (iterator.hasNext()) {
                var request = iterator.next();
                if (filter.test(request)) {
                    iterator.remove();
                    failed.add(request);
                }
            }
        }

        for (var request : failed) {
            request.future().completeExceptionally(new AddonRequestException(message, Reason.UNKNOWN));
        }

        return failed.size();
    }

    /**
     * A request that waits for its reply.
     *
     * @param addonId the ID of the addon of the request
     * @param id the message ID of the request
     * @param reply the codec of the reply
     * @param future the future of the reply
     * @param sentNanos when the client sent the request, in nanoseconds from the origin of {@link System#nanoTime()}
     */
    public record Pending(String addonId, String id, RecordCodec<Object> reply, CompletableFuture<Object> future, long sentNanos) {}
}

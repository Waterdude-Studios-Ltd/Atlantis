package de.waterdu.atlantis.mod.proxy.delegate;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Holds the state of the server that runs now for the hooks of {@link ModLoaderDelegate}: the players that logged in
 * and did not log out, whether the server stops, and a future that completes when the server stopped.
 */
@ApiStatus.Internal
public final class ServerSession {

    private static final long SHUTDOWN_HOOK_MARGIN_SECONDS = 10;

    private static final Set<UUID> ONLINE = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean STOPPING = new AtomicBoolean(false);
    private static volatile CompletableFuture<Void> stopped = CompletableFuture.completedFuture(null);

    private ServerSession() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Marks the start of a server. The server is not stopping, no player is online, and the shutdown hook waits for
     * {@link #markStopped()}.
     */
    static void markStarting() {
        STOPPING.set(false);
        ONLINE.clear();

        if (ServerSession.stopped.isDone()) {
            ServerSession.stopped = new CompletableFuture<>();
        }
    }

    /**
     * Marks the start of the stop of the server. Only the first call after a start returns {@code true}, so the stop
     * hooks run once, even if two hooks of the loader call them.
     *
     * @return {@code true} if this call starts the stop
     */
    static boolean beginStopping() {
        return STOPPING.compareAndSet(false, true);
    }

    /**
     * Checks if the server stops: the stop hooks started, and the server did not start again.
     *
     * @return {@code true} if the server stops
     */
    public static boolean isStopping() {
        return STOPPING.get();
    }

    /**
     * Marks the end of the stop of the server. No player is online, and the shutdown hook no longer waits.
     */
    static void markStopped() {
        ONLINE.clear();
        ServerSession.stopped.complete(null);
    }

    /**
     * Adds the player to the players that are online.
     *
     * @param uuid the UUID of the player that logged in
     */
    static void login(UUID uuid) {
        ONLINE.add(uuid);
    }

    /**
     * Removes the player from the players that are online.
     *
     * @param uuid the UUID of the player that logs out
     * @return {@code true} if the player was online, so its logout must run
     */
    static boolean logout(UUID uuid) {
        return ONLINE.remove(uuid);
    }

    /**
     * Resets the state to that of a game in which no server ran yet.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        STOPPING.set(false);
        ONLINE.clear();
        ServerSession.stopped = CompletableFuture.completedFuture(null);
    }

    /**
     * Releases the storages of every config when the JVM stops. If a server runs, it first waits until the server
     * stopped, so that the shutdown save of the server can use the storages. It waits at most
     * {@link Settings#getShutdownSaveTimeout()} seconds plus a margin.
     */
    static void onJvmShutdown() {
        var timeout = Settings.get().getShutdownSaveTimeout() + SHUTDOWN_HOOK_MARGIN_SECONDS;
        try {
            ServerSession.stopped.get(timeout, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            AtlantisLogger.error("The server did not stop within {} seconds. The storages are released now, and data that is not saved yet is lost.", timeout);
        } catch (ExecutionException e) {
            AtlantisLogger.error("The server failed to stop: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        AtlantisConfig.destructAll();
    }
}

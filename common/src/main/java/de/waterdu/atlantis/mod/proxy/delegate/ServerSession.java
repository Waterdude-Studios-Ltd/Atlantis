package de.waterdu.atlantis.mod.proxy.delegate;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.ApiStatus;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Holds the state of the server that runs now for the hooks of {@link ModLoaderDelegate}: the players that logged in
 * and did not log out, whether the server stops, and a future that completes when the server stopped. Each player that
 * is online is recorded with the connection that it logged in on, so that the logout of an old connection of the same
 * account does not act for a newer login.
 */
@ApiStatus.Internal
public final class ServerSession {

    private static final long SHUTDOWN_HOOK_MARGIN_SECONDS = 10;

    private static final Map<UUID, Object> ONLINE = new ConcurrentHashMap<>();
    private static final AtomicBoolean STOPPING = new AtomicBoolean(false);
    private static volatile long saveBudget;
    private static volatile boolean saveTimedOut;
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
        if (!STOPPING.compareAndSet(false, true)) {
            return false;
        }

        ServerSession.saveBudget = TimeUnit.SECONDS.toNanos(Settings.get().getShutdownSaveTimeout());
        ServerSession.saveTimedOut = false;
        return true;
    }

    /**
     * Writes the queued data of every config and waits for all writes with {@link AtlantisConfig#flushAll()}. All calls
     * of one stop together wait at most {@link Settings#getShutdownSaveTimeout()} seconds. A failure is logged and never
     * thrown, so that the rest of the stop runs. The end of the time limit is logged once.
     */
    static void saveData() {
        var start = System.nanoTime();
        try {
            if (!AtlantisConfig.flushAll().get(ServerSession.saveBudget, TimeUnit.NANOSECONDS)) {
                AtlantisLogger.error("Some data failed to save while the server stopped");
            }
        } catch (TimeoutException e) {
            if (!ServerSession.saveTimedOut) {
                AtlantisLogger.error("Stopped waiting for data to save after {} seconds. Some data may not be saved.", Settings.get().getShutdownSaveTimeout());
            }

            ServerSession.saveTimedOut = true;
        } catch (ExecutionException | RuntimeException e) {
            AtlantisLogger.error("Some data failed to save while the server stopped: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            ServerSession.saveBudget = Math.max(0, ServerSession.saveBudget - (System.nanoTime() - start));
        }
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
     * Adds the player to the players that are online, with the connection that it logged in on. A login replaces an
     * earlier login of the same UUID.
     *
     * @param player the player that logged in
     */
    static void login(ServerPlayer player) {
        ONLINE.put(player.getUUID(), ServerSession.owner(player));
    }

    /**
     * Removes the player from the players that are online, if it is the login that is recorded for its UUID. The
     * logout of an old connection of the same account, such as a connection that a reconfiguration took out of the
     * player list while a second login of the account joined, does not remove the second login.
     *
     * @param player the player that logs out
     * @return {@code true} if the player was online on this connection, so its logout must run
     */
    static boolean logout(ServerPlayer player) {
        return ONLINE.remove(player.getUUID(), ServerSession.owner(player));
    }

    /**
     * Gets what identifies a login of a player: its network connection, which stays the same when the player respawns
     * or changes dimension, or the player itself if it has no connection, such as a player of a test.
     *
     * @param player the player
     * @return the connection of the player, or the player
     */
    private static Object owner(ServerPlayer player) {
        var listener = player.connection;
        if (listener == null) {
            return player;
        }
        return ((MixinServerCommonPacketListenerImpl) (Object) listener).atlantis$getConnection();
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

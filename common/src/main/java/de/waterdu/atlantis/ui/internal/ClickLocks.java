package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Holds the click that locks each player in {@link AtlantisUI#LOCKED}. Call the methods on the server thread. A lock is
 * in one of these states:
 * <ul>
 *     <li>{@link State#RUNNING}: the handlers of the click run. {@link #end} moves it to {@link State#ENDED}. These
 *     remove it: another page object that opens, a logout, a teardown of the addon of the page, and the next click after
 *     {@link #MAX_AGE_NANOS}. A close alone keeps it, because a page that refuses to close opens again.</li>
 *     <li>{@link State#ENDED}: the handlers ended, but the client still shows the page as it was before. These remove it:
 *     the send of a display update that started after the end, the close of the page, any page that opens, a logout and a
 *     teardown.</li>
 *     <li>Removed: the player can click. The handlers of a click whose lock was removed can still run, but their
 *     {@link #end} finds another lock or none, and changes nothing.</li>
 * </ul>
 */
@ApiStatus.Internal
public final class ClickLocks {

    /**
     * The time after which a click no longer waits for the handlers of the click before it.
     */
    static final long MAX_AGE_NANOS = TimeUnit.SECONDS.toNanos(30);

    private static final Map<UUID, ClickLock> LOCKS = new ConcurrentHashMap<>();

    private ClickLocks() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if the player is locked. A lock whose handlers run for too long is removed first, with one warning.
     *
     * @param uuid the UUID of the player
     * @param now the current time, from {@link System#nanoTime()}
     * @return {@code true} if a click of the player must have no effect
     */
    static boolean isLocked(UUID uuid, long now) {
        var lock = LOCKS.get(uuid);
        if (lock != null && lock.state == State.RUNNING && now - lock.startedAt >= MAX_AGE_NANOS) {
            AtlantisLogger.warn("A click handler of the page {} (addon: {}) still runs after {} seconds. The page takes clicks of the player again.", lock.page.getClass().getName(), lock.owner == null ? "none" : lock.owner, TimeUnit.NANOSECONDS.toSeconds(MAX_AGE_NANOS));
            ClickLocks.release(uuid);
        }

        return AtlantisUI.LOCKED.contains(uuid);
    }

    /**
     * Locks the player for a click. Call it only if {@link #isLocked} gives {@code false}.
     *
     * @param uuid the UUID of the player
     * @param page the page of the click
     * @param owner the ID of the addon that the page belongs to, or {@code null}
     * @param now the current time, from {@link System#nanoTime()}
     * @return the lock
     */
    static ClickLock lock(UUID uuid, Page page, @Nullable String owner, long now) {
        var lock = new ClickLock(uuid, page, owner, now);
        LOCKS.put(uuid, lock);
        AtlantisUI.LOCKED.add(uuid);
        return lock;
    }

    /**
     * Ends a lock when the handlers of its click ended, or when the click runs no handler. It does nothing if the lock
     * was removed before.
     *
     * @param lock the lock
     * @param open {@code true} if the page of the click is open, so that a display update follows
     */
    static void end(ClickLock lock, boolean open) {
        if (LOCKS.get(lock.uuid) != lock) {
            return;
        }

        lock.state = State.ENDED;
        if (!open) {
            ClickLocks.release(lock.uuid);
        }
    }

    /**
     * Starts a display update.
     *
     * @param uuid the UUID of the player
     * @return the action that releases the player when the update was sent. It does nothing if a click runs now, or
     *     if a click locks the player before the update was sent.
     */
    static Runnable startUpdate(UUID uuid) {
        var lock = LOCKS.get(uuid);
        if (lock != null && lock.state == State.RUNNING) {
            return () -> {};
        }
        return () -> {
            if (LOCKS.get(uuid) == lock) {
                ClickLocks.release(uuid);
            }
        };
    }

    /**
     * Releases the player for a page that opens. A click that still runs on the same page object keeps its lock, because
     * the page only shows new contents.
     *
     * @param uuid the UUID of the player
     * @param page the page that opens
     */
    public static void releaseFor(UUID uuid, Page page) {
        var lock = LOCKS.get(uuid);
        if (lock == null || lock.state == State.ENDED || lock.page != page) {
            ClickLocks.release(uuid);
        }
    }

    /**
     * Releases the player if no click runs, for example when a page closes.
     *
     * @param uuid the UUID of the player
     */
    public static void releaseEnded(UUID uuid) {
        ClickLocks.startUpdate(uuid).run();
    }

    /**
     * Releases each player whose lock belongs to a page of the addon, so that no lock keeps a page after the teardown.
     *
     * @param addonId the ID of the addon
     */
    public static void releaseOwnedBy(String addonId) {
        for (var lock : LOCKS.values()) {
            if (addonId.equals(lock.owner)) {
                ClickLocks.release(lock.uuid);
            }
        }
    }

    /**
     * Releases the player, also if a click still runs.
     *
     * @param uuid the UUID of the player
     */
    public static void release(UUID uuid) {
        LOCKS.remove(uuid);
        AtlantisUI.LOCKED.remove(uuid);
    }

    /**
     * The state of a lock that was not removed.
     */
    private enum State {
        /**
         * The handlers of the click run.
         */
        RUNNING,
        /**
         * The handlers ended, and the client waits for an update.
         */
        ENDED
    }

    /**
     * The lock of one click.
     */
    static final class ClickLock {

        private final UUID uuid;
        private final Page page;
        private final @Nullable String owner;
        private final long startedAt;
        private State state = State.RUNNING;

        /**
         * Creates the lock of a click that runs.
         *
         * @param uuid the UUID of the player
         * @param page the page of the click
         * @param owner the ID of the addon that the page belongs to, or {@code null}
         * @param startedAt the time of the click, from {@link System#nanoTime()}
         */
        private ClickLock(UUID uuid, Page page, @Nullable String owner, long startedAt) {
            this.uuid = uuid;
            this.page = page;
            this.owner = owner;
            this.startedAt = startedAt;
        }
    }
}

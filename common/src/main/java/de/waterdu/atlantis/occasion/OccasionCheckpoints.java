package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.server.WorldFiles;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Keeps the checkpoints of the occasions of an {@link OccasionType} in {@code world/atlantis/occasion_checkpoints.json}.
 * Every write is on the server thread, as the saves of the players are. The write at the change of a moment and at the end
 * of an occasion is before the callback of the addon, so no {@code onStart} and no {@code onComplete} runs again after a
 * crash. Without an occasion of a type there is no file and no write.
 */
final class OccasionCheckpoints {

    static final String FILE_NAME = "occasion_checkpoints.json";
    private static final int WRITE_TICKS = 200;

    private static volatile boolean dirty;
    private static boolean failed;
    private static boolean stored;
    private static int ticks;
    private static boolean crashed;
    private static volatile @Nullable Map<UUID, OccasionCheckpoint> stopped;

    private OccasionCheckpoints() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Reads the checkpoints of the world.
     *
     * @param server the server that starts
     * @return the checkpoints
     */
    static List<OccasionCheckpoint> load(MinecraftServer server) {
        var checkpoints = WorldFiles.read(server, FILE_NAME, Content.class, () -> new Content(List.of())).occasions();
        stored = !checkpoints.isEmpty();
        return checkpoints;
    }

    /**
     * Requests a write at the end of this tick.
     */
    static void markDirty() {
        dirty = true;
    }

    /**
     * Writes the checkpoints if something changed in this tick, and every {@value #WRITE_TICKS} ticks while an occasion of a
     * type runs, so that a crash loses at most that much time. A write that failed is tried again after as many ticks.
     */
    static void tick() {
        ticks++;
        var due = ticks >= WRITE_TICKS;
        if (due) {
            ticks = 0;
        }

        if (dirty || due && (failed || OccasionManager.runsTyped())) {
            OccasionCheckpoints.write();
        }
    }

    /**
     * Checks if the state of the stop is saved. An occasion of a type then gets no ticks and no events any more, because the file
     * would not show what its callbacks do.
     *
     * @return {@code true} from {@link #onServerStopping(boolean)} to {@link #onServerStopped()}
     */
    static boolean isStopped() {
        return stopped != null;
    }

    /**
     * Writes the checkpoints now. After {@link #onServerStopping(boolean)} it does nothing.
     */
    static void write() {
        dirty = false;
        ticks = 0;
        if (stopped == null) {
            OccasionCheckpoints.store(OccasionCheckpoints.current());
        }
    }

    /**
     * Writes the checkpoints now, because the current moment of an occasion changed or the occasion completed. This also works
     * after {@link #onServerStopping(boolean)}, for example when a listener of the addon removes a member at a logout of the
     * stop, but then only the checkpoint of this occasion changes.
     *
     * @param occasion the occasion
     */
    static void write(Occasion occasion) {
        var checkpoints = stopped;
        if (checkpoints == null) {
            OccasionCheckpoints.write();
            return;
        }

        if (!occasion.active()) {
            OccasionCheckpoints.remove(occasion);
            return;
        }

        checkpoints.put(occasion.uuid(), OccasionCheckpoints.atStop(occasion.snapshot()));
        OccasionCheckpoints.store(checkpoints.values());
    }

    /**
     * Writes the checkpoints now without an occasion that is over, also after {@link #onServerStopping(boolean)}.
     *
     * @param occasion the occasion, which does not run any more
     */
    static void remove(Occasion occasion) {
        var checkpoints = stopped;
        if (checkpoints == null) {
            OccasionCheckpoints.write();
            return;
        }

        checkpoints.remove(occasion.uuid());
        OccasionCheckpoints.store(checkpoints.values());
    }

    /**
     * Makes the checkpoint of a stop. After a normal stop, an occasion that resumed a short time ago can resume again.
     *
     * @param checkpoint the checkpoint
     * @return the checkpoint for the file
     */
    private static OccasionCheckpoint atStop(OccasionCheckpoint checkpoint) {
        return crashed ? checkpoint : checkpoint.withResumed(false);
    }

    /**
     * Writes the exact state at the stop of the server. The logouts of the stop do not reach the occasions any more, so only
     * a listener of the addon itself can still change it.
     *
     * @param byError {@code true} if an error stops the server. Then an occasion that resumed a short time ago does not resume
     *     again, because it can be the cause.
     */
    static void onServerStopping(boolean byError) {
        crashed = byError;
        var checkpoints = new LinkedHashMap<UUID, OccasionCheckpoint>();
        for (var checkpoint : OccasionCheckpoints.current()) {
            checkpoints.put(checkpoint.uuid(), OccasionCheckpoints.atStop(checkpoint));
        }

        stopped = checkpoints;
        OccasionCheckpoints.store(checkpoints.values());
    }

    /**
     * Forgets the state of the world. It does not change the file.
     */
    static void onServerStopped() {
        dirty = false;
        failed = false;
        stored = false;
        crashed = false;
        ticks = 0;
        stopped = null;
    }

    /**
     * Collects the checkpoints of the occasions that run and of those that wait.
     *
     * @return the checkpoints
     */
    private static List<OccasionCheckpoint> current() {
        var checkpoints = new ArrayList<OccasionCheckpoint>();
        OccasionManager.collectCheckpoints(checkpoints);
        OccasionResumes.collectCheckpoints(checkpoints);
        return checkpoints;
    }

    /**
     * Writes the file, unless there are no checkpoints and the file has none. After a failure, the file can still have an
     * occasion that is over, so {@link #tick()} tries again.
     *
     * @param checkpoints the checkpoints
     */
    private static void store(Collection<OccasionCheckpoint> checkpoints) {
        var server = ServerUtils.server();
        if (server == null || checkpoints.isEmpty() && !stored) {
            return;
        }

        failed = !WorldFiles.write(server, FILE_NAME, new Content(List.copyOf(checkpoints)));
        if (!failed) {
            stored = !checkpoints.isEmpty();
        }
    }

    /**
     * The content of the file.
     *
     * @param occasions the checkpoints
     */
    record Content(List<OccasionCheckpoint> occasions) {

        /**
         * Reads a file without a list as an empty one.
         */
        Content {
            occasions = occasions == null ? List.of() : occasions;
        }
    }
}

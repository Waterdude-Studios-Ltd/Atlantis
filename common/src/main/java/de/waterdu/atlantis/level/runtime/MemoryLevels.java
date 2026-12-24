package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.spec.StorageMode;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.level.RuntimeLevelEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.storage.DimensionDataStorage;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps in-memory levels in memory. Mixins ask it which IO to block: every write of chunks, entities, POI and saved
 * data of a {@link StorageMode#MEMORY} level, and also every read of one that is not a copy, because reading a region
 * creates its file. It also pins each chunk of such a level that becomes fully loaded with a ticket, so that its
 * entities are never stored, which would lose them.
 */
public final class MemoryLevels {

    /**
     * The ticket that keeps a chunk of an in-memory level fully loaded.
     */
    static final TicketType<ChunkPos> PIN = TicketType.create("atlantis:memory_pin", Comparator.comparingLong(ChunkPos::toLong));

    private static final Map<ResourceKey<Level>, State> LEVELS = new ConcurrentHashMap<>();
    private static final Set<DimensionDataStorage> DATA = ConcurrentHashMap.newKeySet();

    private MemoryLevels() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * The state of one in-memory level.
     */
    private static final class State {

        private final RuntimeLevel runtime;
        private final boolean blockReads;
        private final int cap;
        private final Set<Long> pending = ConcurrentHashMap.newKeySet();
        private final Set<Long> pinned = ConcurrentHashMap.newKeySet();
        private volatile boolean capReached;

        /**
         * Creates the state.
         *
         * @param runtime the runtime level
         * @param blockReads {@code true} to block reads as well as writes
         * @param cap the number of pinned chunks at which the owner is told
         */
        private State(RuntimeLevel runtime, boolean blockReads, int cap) {
            this.runtime = runtime;
            this.blockReads = blockReads;
            this.cap = cap;
        }
    }

    /**
     * Starts to block the IO of a level. Call this before the level is built, because building it already reads.
     *
     * @param runtime the runtime level
     * @param blockReads {@code true} to block reads as well as writes, for a level that is not a copy
     * @param cap the number of pinned chunks at which {@link UEvent#RUNTIME_LEVEL_CAP_REACHED} fires
     */
    static void register(RuntimeLevel runtime, boolean blockReads, int cap) {
        LEVELS.put(runtime.key(), new State(runtime, blockReads, cap));
    }

    /**
     * Starts to block the saved data of a level.
     *
     * @param storage the saved data storage of the level
     */
    static void registerData(DimensionDataStorage storage) {
        DATA.add(storage);
    }

    /**
     * Stops blocking the IO of a level. Call this after the level is closed, because closing it still writes.
     *
     * @param key the key of the level
     * @param storage the saved data storage of the level, or {@code null}
     */
    static void unregister(ResourceKey<Level> key, @Nullable DimensionDataStorage storage) {
        LEVELS.remove(key);

        if (storage != null) {
            DATA.remove(storage);
        }
    }

    /**
     * Checks if a storage belongs to an in-memory level, so its writes are dropped.
     *
     * @param info the storage info of an IO worker
     * @return {@code true} if writes must be dropped
     */
    public static boolean blocksWrites(RegionStorageInfo info) {
        return !LEVELS.isEmpty() && LEVELS.containsKey(info.dimension());
    }

    /**
     * Checks if a storage belongs to an in-memory level that is not a copy, so its reads return nothing.
     *
     * @param info the storage info of an IO worker
     * @return {@code true} if reads must return nothing
     */
    public static boolean blocksReads(RegionStorageInfo info) {
        if (LEVELS.isEmpty()) {
            return false;
        }

        var state = LEVELS.get(info.dimension());
        return state != null && state.blockReads;
    }

    /**
     * Checks if a saved data storage belongs to an in-memory level, so it is not saved.
     *
     * @param storage the saved data storage
     * @return {@code true} if the save must be skipped
     */
    public static boolean blocksData(DimensionDataStorage storage) {
        return !DATA.isEmpty() && DATA.contains(storage);
    }

    /**
     * Queues a chunk of an in-memory level that became fully loaded, so that it is pinned at the next tick boundary.
     * A mixin calls this from {@code ChunkMap.onFullChunkStatusChange}, where adding a ticket at once is not safe.
     *
     * @param level the level of the chunk
     * @param pos the position of the chunk
     * @param status the new full status of the chunk
     */
    public static void onFullChunkStatus(ServerLevel level, ChunkPos pos, FullChunkStatus status) {
        if (LEVELS.isEmpty() || !status.isOrAfter(FullChunkStatus.FULL)) {
            return;
        }

        var state = LEVELS.get(level.dimension());
        if (state != null && !state.pinned.contains(pos.toLong())) {
            state.pending.add(pos.toLong());
        }
    }

    /**
     * Pins the queued chunks of every in-memory level. When a level has more pinned chunks than its cap, it logs an
     * error once and fires {@link UEvent#RUNTIME_LEVEL_CAP_REACHED}. It keeps pinning after that, because an unpinned
     * chunk would lose its entities; the owner decides what to do.
     *
     * @param server the server
     */
    static void applyPins(MinecraftServer server) {
        if (LEVELS.isEmpty()) {
            return;
        }

        for (var state : LEVELS.values()) {
            if (state.pending.isEmpty()) {
                continue;
            }

            var level = state.runtime.level();
            if (level == null || state.runtime.state() != RuntimeLevelState.LIVE) {
                state.pending.clear();
                continue;
            }

            for (var iterator = state.pending.iterator(); iterator.hasNext(); ) {
                var packed = iterator.next();
                iterator.remove();

                if (state.pinned.add(packed)) {
                    var pos = new ChunkPos(packed);
                    level.getChunkSource().addRegionTicket(PIN, pos, 0, pos);
                }
            }

            if (!state.capReached && state.pinned.size() > state.cap) {
                state.capReached = true;
                AtlantisLogger.error("The in-memory level {} has {} in memory, more than its cap of {}", state.runtime.key().location(), TextUtils.count(state.pinned.size(), "chunk", "chunks"), state.cap);

                try {
                    Mods.modLoader().event(UEvent.RUNTIME_LEVEL_CAP_REACHED).emit(new RuntimeLevelEventPayload.CapReached(state.runtime, state.pinned.size(), state.cap));
                } catch (RuntimeException e) {
                    AtlantisLogger.error("A listener of the chunk cap event failed for " + state.runtime.key().location(), e);
                }
            }
        }
    }

    /**
     * Gets the number of pinned chunks of an in-memory level.
     *
     * @param key the key of the level
     * @return the number of pinned chunks, or 0 if the level is not an in-memory level
     */
    public static int pinnedChunks(ResourceKey<Level> key) {
        var state = LEVELS.get(key);
        return state == null ? 0 : state.pinned.size();
    }

    /**
     * Estimates how many chunks an in-memory level can load: the chunks inside its border, plus the chunks that
     * players at the border load beyond it. Chunks stay loaded up to the view distance plus 2. A border that is larger
     * than the game allows counts as {@link WorldBorder#MAX_SIZE}.
     *
     * @param borderSize the diameter of the world border in blocks
     * @param viewDistance the view distance of the server in chunks
     * @return the estimated number of chunks
     */
    static long estimateChunks(double borderSize, int viewDistance) {
        var side = (long) Math.ceil(Math.min(borderSize, WorldBorder.MAX_SIZE) / 16.0) + 2L * (viewDistance + 2L) + 1L;
        return side * side;
    }

    /**
     * Forgets every in-memory level. Atlantis calls this when the server stops.
     */
    static void clear() {
        LEVELS.clear();
        DATA.clear();
    }
}

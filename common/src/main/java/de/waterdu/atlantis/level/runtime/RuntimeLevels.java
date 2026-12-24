package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.level.chunk.AtlantisChunkLoader;
import de.waterdu.atlantis.level.level.AtlantisLevel;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.level.AtlantisLevelStorage;
import de.waterdu.atlantis.level.level.InvalidAtlantisLevelException;
import de.waterdu.atlantis.level.runtime.file.LevelCopier;
import de.waterdu.atlantis.level.runtime.file.LevelFiles;
import de.waterdu.atlantis.level.runtime.file.LiveLevelCopy;
import de.waterdu.atlantis.level.runtime.spec.LevelSource;
import de.waterdu.atlantis.level.runtime.spec.RemoveOptions;
import de.waterdu.atlantis.level.runtime.spec.RemoveReason;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.level.runtime.spec.StorageMode;
import de.waterdu.atlantis.level.schematic.Schematics;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.level.RuntimeLevelEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.reload.AddonLeakDetector;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ForcedChunksSavedData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.border.BorderChangeListener;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.level.storage.DerivedLevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Creates and removes levels while the server runs. Every change to the level map of the server runs on the server
 * thread between two ticks. File work runs on a separate thread.
 * <p>
 * A runtime level must use a dimension type that is in the dimension type registry, because clients receive that
 * registry when they join. Declare new dimension types with {@link AtlantisLevelRegistry#declareDimensionType} or in
 * {@code dimension_types.json}.
 */
public final class RuntimeLevels {

    /**
     * The folder in the world folder that holds the files of Atlantis' runtime levels.
     */
    public static final String WORLD_FOLDER = "atlantis";

    private static final Map<ResourceKey<Level>, RuntimeLevel> LEVELS = new ConcurrentHashMap<>();
    private static final List<WeakReference<ServerLevel>> CLOSED = new CopyOnWriteArrayList<>();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(runnable -> {
        var thread = new Thread(runnable, "Atlantis Runtime Levels IO");
        thread.setDaemon(true);
        return thread;
    });

    private static volatile @Nullable RuntimeLevelStore store;
    private static volatile boolean stopping;
    private static final AtomicInteger STOPS = new AtomicInteger();
    private static volatile boolean insideTick;
    private static final Queue<Runnable> DEFERRED = new ConcurrentLinkedQueue<>();
    private static final Set<CompletableFuture<?>> OPERATIONS = ConcurrentHashMap.newKeySet();
    private static final Queue<FutureTask<Void>> TRASH_MOVES = new ConcurrentLinkedQueue<>();
    private static final Queue<CompletableFuture<Void>> FINISHED_REMOVALS = new ConcurrentLinkedQueue<>();

    private static final long DRAIN_NOW_LIMIT_MILLIS = 2000L;

    private RuntimeLevels() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Creates a level and adds it to the running server. The checks run on the server thread before anything
     * changes. The files are prepared on a separate thread, and the level is added on the server thread between two
     * ticks. Do not wait for the future on the server thread, because that blocks the server.
     *
     * @param spec the spec of the level
     * @return a future that completes on the server thread with the live level, or fails with a
     *     {@link RuntimeLevelException}
     */
    public static CompletableFuture<RuntimeLevel> create(RuntimeLevelSpec spec) {
        var callerAddon = AddonOwnership.callerAddon();
        var owner = spec.owner() != null ? spec.owner() : callerAddon != null ? callerAddon : Atlantis.ID;
        var addonOwner = spec.owner() != null ? RuntimeLevels.addonWithId(spec.owner()) : callerAddon;
        var future = new CompletableFuture<RuntimeLevel>();
        var server = ServerUtils.server();
        if (server == null) {
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_NOT_RUNNING, "No server runs"));
            return future;
        }

        RuntimeLevels.track(future);
        var runtime = new RuntimeLevel(spec, owner, addonOwner);
        runtime.recordTeardown(() -> RuntimeLevels.cancelForOwner(runtime));

        if (!RuntimeLevels.queue(server, () -> RuntimeLevels.beginCreate(server, runtime, future))) {
            runtime.forgetTeardown();
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_STOPPING, "The server stops"));
        }

        return future;
    }

    /**
     * Remembers the future of an operation until it is done, so that {@link #onServerStopped()} fails it if the
     * operation cannot finish.
     *
     * @param future the future
     */
    static void track(CompletableFuture<?> future) {
        OPERATIONS.add(future);
        future.whenComplete((result, error) -> OPERATIONS.remove(future));
    }

    /**
     * Removes a runtime level. Players in it are moved out, its chunks unload over several ticks, then it closes. The
     * files of a transient level are deleted. The files of a persistent level are kept, and it is not created again
     * at the next start.
     *
     * @param key the key of the level
     * @return a future that completes on the server thread when the level is removed, or fails with a
     *     {@link RuntimeLevelException}
     */
    public static CompletableFuture<Void> remove(ResourceKey<Level> key) {
        return RuntimeLevels.remove(key, RemoveOptions.defaults());
    }

    /**
     * Removes a runtime level with options. With {@link RemoveOptions#deleteFiles()}, the folder of a persistent level
     * moves to the trash in {@code <world>/atlantis/trash}, which {@link #purgeTrash()} empties.
     *
     * @param key the key of the level
     * @param options the options of the removal
     * @return a future that completes on the server thread when the level is removed, or fails with a
     *     {@link RuntimeLevelException}
     */
    public static CompletableFuture<Void> remove(ResourceKey<Level> key, RemoveOptions options) {
        return RuntimeLevels.remove(key, RemoveReason.REQUESTED, options);
    }

    /**
     * Removes a runtime level with a reason.
     *
     * @param key the key of the level
     * @param reason the reason of the removal
     * @param options the options of the removal
     * @return a future that completes on the server thread when the level is removed
     */
    static CompletableFuture<Void> remove(ResourceKey<Level> key, RemoveReason reason, RemoveOptions options) {
        var future = new CompletableFuture<Void>();
        var server = ServerUtils.server();
        if (server == null) {
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_NOT_RUNNING, "No server runs"));
            return future;
        }

        RuntimeLevels.track(future);

        if (!RuntimeLevels.queue(server, () -> RuntimeLevels.beginRemove(server, key, reason, options, future))) {
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_STOPPING, "The server stops"));
        }

        return future;
    }

    /**
     * Moves every player out of a live runtime level, to its exit target or the world spawn, without removing the
     * level. Respawn points in the level are kept.
     *
     * @param key the key of the level
     * @return a future that completes on the server thread with the number of players that were moved, or fails
     *     with a {@link RuntimeLevelException}
     */
    public static CompletableFuture<Integer> evacuate(ResourceKey<Level> key) {
        var future = new CompletableFuture<Integer>();
        var server = ServerUtils.server();
        if (server == null) {
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_NOT_RUNNING, "No server runs"));
            return future;
        }

        RuntimeLevels.track(future);
        var queued = RuntimeLevels.queue(server, () -> {
            var runtime = LEVELS.get(key);
            var level = runtime == null ? null : runtime.level();
            if (runtime == null || level == null || runtime.state() != RuntimeLevelState.LIVE) {
                var message = runtime != null ? "The runtime level " + key.location() + " is " + runtime.state().name().toLowerCase(Locale.ROOT) : server.getLevel(key) != null ? "The level " + key.location() + " is not a runtime level" : "There is no runtime level " + key.location();
                future.completeExceptionally(new RuntimeLevelException(runtime != null ? RuntimeLevelException.Reason.BUSY : RuntimeLevelException.Reason.NOT_RUNTIME, message));
                return;
            }

            try {
                future.complete(LevelEvacuator.evacuate(runtime, level, false));
            } catch (RuntimeException e) {
                future.completeExceptionally(e);
            }
        });
        if (!queued) {
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_STOPPING, "The server stops"));
        }

        return future;
    }

    /**
     * Gets a runtime level.
     *
     * @param key the key of the level
     * @return the runtime level, or {@code null} if no runtime level with this key exists or it is removed
     */
    public static @Nullable RuntimeLevel get(ResourceKey<Level> key) {
        return LEVELS.get(key);
    }

    /**
     * Gets all runtime levels that are not removed.
     *
     * @return a copy of the runtime levels
     */
    public static Collection<RuntimeLevel> all() {
        return List.copyOf(LEVELS.values());
    }

    /**
     * Checks if a level is a runtime level.
     *
     * @param key the key of the level
     * @return {@code true} if a runtime level with this key exists and is not removed
     */
    public static boolean isRuntime(ResourceKey<Level> key) {
        return LEVELS.containsKey(key);
    }

    /**
     * Checks if players can enter a level. Levels that are not runtime levels always accept players.
     *
     * @param key the key of the level
     * @return {@code false} if the level is a runtime level that is not live
     */
    public static boolean acceptsPlayers(ResourceKey<Level> key) {
        var runtime = LEVELS.get(key);
        return runtime == null || runtime.state().acceptsPlayers();
    }

    /**
     * Replaces a transition of a player into a runtime level that does not accept players with a transition to the
     * exit target of that level. Other transitions are returned as they are.
     *
     * @param player the player who changes level
     * @param transition the original transition
     * @return the original transition, or the transition to the exit target
     */
    public static DimensionTransition redirectRefusedEntry(ServerPlayer player, DimensionTransition transition) {
        var key = transition.newLevel().dimension();
        if (RuntimeLevels.acceptsPlayers(key)) {
            return transition;
        }

        var target = RuntimeLevels.refusedEntryTarget(key, player);
        return new DimensionTransition(target.level(), target.position(), Vec3.ZERO, target.yRot(), target.xRot(), transition.postDimensionTransition());
    }

    /**
     * Changes the saved data of a player who logs in, if the player logged out in a removed runtime level, or in a
     * persistent one that is stored but not loaded, for example because its generator is missing. The saved level
     * becomes the overworld and the player is moved to the world spawn. The vehicle it rode stays behind in a removed
     * level, and comes along from a stored level. A respawn point in a removed runtime level is cleared.
     *
     * @param player the player who logs in, with its saved data already loaded
     * @param saved the saved data of the player, or {@code null} if the player has none
     * @return the saved data to use, or {@code null} if the player has none
     */
    public static @Nullable CompoundTag placeLoggingInPlayer(ServerPlayer player, @Nullable CompoundTag saved) {
        if (RuntimeLevels.isRemovedLevel(player.getRespawnDimension())) {
            player.setRespawnPosition(Level.OVERWORLD, null, 0.0F, false, false);
        }

        var pending = RuntimeDimensionTypes.takePending(player.getUUID());
        if (pending != null && saved != null) {
            player.moveTo(pending.position(), pending.yRot(), pending.xRot());
            var changed = saved.copy();
            changed.putString("Dimension", pending.target().location().toString());
            return changed;
        }

        if (saved == null || !saved.contains("Dimension", Tag.TAG_STRING)) {
            return saved;
        }

        var location = ResourceLocation.tryParse(saved.getString("Dimension"));
        if (location == null) {
            return saved;
        }

        var key = ResourceKey.create(Registries.DIMENSION, location);
        var removed = RuntimeLevels.isRemovedLevel(key);
        if (!removed && !RuntimeLevels.isStoredPersistent(key)) {
            return saved;
        }

        var target = LevelEvacuator.spawnTarget(player);
        player.moveTo(target.position(), target.yRot(), target.xRot());
        var changed = saved.copy();
        changed.putString("Dimension", Level.OVERWORLD.location().toString());

        if (removed) {
            changed.remove("RootVehicle");
        } else if (changed.contains("RootVehicle", Tag.TAG_COMPOUND)) {
            RuntimeLevels.moveSavedEntity(changed.getCompound("RootVehicle").getCompound("Entity"), target.position());
        }

        AtlantisLogger.info("{} logged out in the runtime level {}, which is {}, and logs in at the world spawn", player.getScoreboardName(), location, removed ? "removed" : "stored but not loaded");

        return changed;
    }

    /**
     * Changes the position of a saved entity and of every passenger of it, at any depth.
     *
     * @param entity the saved entity
     * @param position the new position
     */
    private static void moveSavedEntity(CompoundTag entity, Vec3 position) {
        var saved = new ListTag();
        saved.add(DoubleTag.valueOf(position.x));
        saved.add(DoubleTag.valueOf(position.y));
        saved.add(DoubleTag.valueOf(position.z));
        entity.put("Pos", saved);

        for (var passenger : entity.getList(Entity.PASSENGERS_TAG, Tag.TAG_COMPOUND)) {
            RuntimeLevels.moveSavedEntity((CompoundTag) passenger, position);
        }
    }

    /**
     * Gets the target for a player who must not enter a runtime level, for example because it is being removed.
     *
     * @param key the key of the runtime level
     * @param player the player
     * @return the exit target of the level, or the world spawn
     */
    static LevelEvacuator.Target refusedEntryTarget(ResourceKey<Level> key, ServerPlayer player) {
        var runtime = LEVELS.get(key);
        return runtime == null ? LevelEvacuator.spawnTarget(player) : LevelEvacuator.exitTarget(runtime, player);
    }

    /**
     * Checks if a player who logged out in a level should log in at the world spawn, because the level was a runtime
     * level that has been removed. A persistent level that is only unloaded, for example with its addon, is not removed: it
     * keeps its definition ({@link #isStoredPersistent}) and can come back.
     *
     * @param key the key of the level where the player logged out
     * @return {@code true} if no level with this key is loaded and the key belongs to a removed runtime level
     */
    public static boolean isRemovedLevel(ResourceKey<Level> key) {
        var current = store;
        var server = ServerUtils.server();
        var id = key.location().toString();
        return current != null && server != null && server.getLevel(key) == null && current.isRemoved(id) && current.definition(id) == null;
    }

    /**
     * Runs the garbage collector, then lists the removed levels that are still in memory. A level that stays in
     * memory long after its removal shows a leak.
     *
     * @return the descriptions of the removed levels that are still reachable
     */
    public static List<String> reachableRemovedLevels() {
        System.gc();
        var reachable = new ArrayList<String>();
        CLOSED.removeIf(reference -> reference.get() == null);

        for (var reference : CLOSED) {
            var level = reference.get();
            if (level != null) {
                reachable.add(level.dimension().location().toString());
            }
        }

        return reachable;
    }

    /**
     * Queues a task that runs on the server thread between two ticks. A task that the server runs inside a tick, for
     * example while a command blocks the server thread with {@code managedBlock}, waits until the end of that tick.
     *
     * @param server the server
     * @param task the task
     * @return {@code false} if the server stops, so the task was not queued
     */
    private static boolean queue(MinecraftServer server, Runnable task) {
        if (stopping || !server.isRunning()) {
            return false;
        }

        RuntimeLevels.betweenTicks(server, task);
        return true;
    }

    /**
     * Runs a task on the server thread between two ticks. If the server runs it inside a tick, it waits until the
     * end of that tick.
     *
     * @param server the server
     * @param task the task
     */
    static void betweenTicks(MinecraftServer server, Runnable task) {
        server.tell(new TickTask(server.getTickCount(), () -> {
            if (insideTick) {
                DEFERRED.add(task);
            } else {
                task.run();
            }
        }));
    }

    /**
     * Runs the tasks that waited for the end of a tick.
     */
    private static void runDeferred() {
        Runnable task;
        while ((task = DEFERRED.poll()) != null) {
            try {
                task.run();
            } catch (RuntimeException e) {
                AtlantisLogger.error("A runtime level task failed", e);
            }
        }
    }

    /**
     * Checks the spec, records the level as busy and starts preparing its files. If a cancelled creation of the same
     * level still prepares its files, this creation starts again when that one has ended.
     *
     * @param server the server
     * @param runtime the runtime level to create
     * @param future the future of the creation
     */
    private static void beginCreate(MinecraftServer server, RuntimeLevel runtime, CompletableFuture<RuntimeLevel> future) {
        var spec = runtime.spec();
        var existing = LEVELS.get(spec.key());
        if (existing != null && existing.isCancelled() && !runtime.isCancelled()) {
            existing.whenFailed(() -> RuntimeLevels.queue(server, () -> RuntimeLevels.beginCreate(server, runtime, future)));
            return;
        }

        Prepared prepared;
        try {
            RuntimeLevels.requireNotCancelled(runtime);
            prepared = RuntimeLevels.snapshotLiveSource(server, spec, RuntimeLevels.validate(server, spec));

            if (LEVELS.putIfAbsent(spec.key(), runtime) != null) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.BUSY, "Another operation for " + spec.key().location() + " is in progress");
            }

            RuntimeLevels.inheritStoredExpiry(runtime, prepared);
        } catch (RuntimeLevelException e) {
            AtlantisLogger.warn("Refused to create the runtime level {}: {} ({})", spec.key().location(), e.getMessage(), e.reason());
            runtime.forgetTeardown();
            future.completeExceptionally(e);
            return;
        }

        CompletableFuture.runAsync(() -> RuntimeLevels.prepareFiles(server, runtime, prepared), IO).whenComplete((ignored, error) -> {
            if (error != null) {
                var exception = RuntimeLevels.asException(error, RuntimeLevelException.Reason.IO_FAILED, "Cannot prepare the files of " + spec.key().location());
                if (!RuntimeLevels.queue(server, () -> RuntimeLevels.failCreation(runtime, future, exception))) {
                    RuntimeLevels.failCreation(runtime, new CompletableFuture<>(), exception);
                }
                return;
            }

            if (!RuntimeLevels.queue(server, () -> RuntimeLevels.load(server, runtime, prepared, future))) {
                RuntimeLevels.failCreation(runtime, new CompletableFuture<>(), new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_STOPPING, "The server stops"));
            }
        });
    }

    /**
     * Checks that the addon that creates a level was not torn down since the creation was requested.
     *
     * @param runtime the runtime level
     * @throws RuntimeLevelException if the creation was cancelled
     */
    private static void requireNotCancelled(RuntimeLevel runtime) throws RuntimeLevelException {
        if (runtime.isCancelled()) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.OWNER_TORN_DOWN, "The addon " + runtime.addonOwner() + " was torn down before " + runtime.key().location() + " was added");
        }
    }

    /**
     * The values that the checks resolved.
     *
     * @param dimensionType the holder of the dimension type
     * @param generator the chunk generator
     * @param ownedFolder {@code true} if the store has a definition for the level, so its folder belongs to it
     * @param live the saved state of a loaded level to copy, or {@code null} if the source is not a loaded level
     * @param stillLoaded tells if the source is still the loaded level
     */
    private record Prepared(Holder<DimensionType> dimensionType, ChunkGenerator generator, boolean ownedFolder, LiveLevelCopy.@Nullable Source live, BooleanSupplier stillLoaded) {

        /**
         * Copies these values with the saved state of a loaded level to copy.
         *
         * @param live the saved state of the loaded level
         * @param stillLoaded tells if the source is still the loaded level
         * @return the new values
         */
        Prepared withLive(LiveLevelCopy.Source live, BooleanSupplier stillLoaded) {
            return new Prepared(this.dimensionType, this.generator, this.ownedFolder, live, stillLoaded);
        }
    }

    /**
     * Saves the source of a copy if it is a loaded level and the copy will run, and adds its saved state to the
     * prepared values. Call this on the server thread between two ticks.
     *
     * @param server the server
     * @param spec the spec
     * @param prepared the prepared values
     * @return the prepared values, with the saved state of a loaded source if there is one
     * @throws RuntimeLevelException if the saved data of the source cannot be read
     */
    private static Prepared snapshotLiveSource(MinecraftServer server, RuntimeLevelSpec spec, Prepared prepared) throws RuntimeLevelException {
        if (!(spec.source() instanceof LevelSource.CopyLevel copy)) {
            return prepared;
        }

        var level = server.getLevel(copy.source());
        var copies = spec.storage() != StorageMode.PERSISTENT || !prepared.ownedFolder();
        if (level == null || !copies) {
            return prepared;
        }

        var sourceRuntime = LEVELS.get(copy.source());
        var folder = sourceRuntime != null && sourceRuntime.directory() != null ? sourceRuntime.directory() : server.storageSource.getDimensionPath(copy.source());
        try {
            return prepared.withLive(LiveLevelCopy.snapshot(level, folder, copy.options().includeData()), RuntimeLevels.whileLoaded(level, sourceRuntime));
        } catch (IOException e) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.IO_FAILED, "Cannot read the saved data of the level " + copy.source().location() + ": " + e.getMessage(), e);
        }
    }

    /**
     * Creates a check for the copy of a loaded level, which reads the level on the file thread. Call it on the server
     * thread before the copy is queued. A level of a server that stopped stays closed, also after the next start in the same
     * process, and each read of a closed level waits until its time is over.
     *
     * @param level the level to copy
     * @param runtime the runtime level of the source, or {@code null} if the source is not a runtime level
     * @return a check that is {@code true} until the server stops or the runtime level is removed
     */
    static BooleanSupplier whileLoaded(ServerLevel level, @Nullable RuntimeLevel runtime) {
        var running = RuntimeLevels.untilTheStop();
        return () -> running.getAsBoolean() && (runtime == null || runtime.level() == level);
    }

    /**
     * Checks a spec against the server. Nothing changes.
     *
     * @param server the server
     * @param spec the spec
     * @return the resolved dimension type and chunk generator
     * @throws RuntimeLevelException if the level cannot be created
     */
    private static Prepared validate(MinecraftServer server, RuntimeLevelSpec spec) throws RuntimeLevelException {
        var key = spec.key();
        var id = key.location().toString();
        if (stopping) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_STOPPING, "The server stops");
        }

        RuntimeLevels.checkKey(key);

        if (!Settings.get().isRuntimeLevelsEnabled()) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.DISABLED, "Runtime levels are turned off in the settings");
        }

        if (HybridLevels.isHybrid() && !HybridLevels.isSupportedHybrid()) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.HYBRID, "Runtime levels are only supported on the Arclight hybrid server");
        }

        if (spec.storage() == StorageMode.MEMORY) {
            if (spec.worldBorderSize() == null) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.INVALID_SPEC, "An in-memory level needs a world border, so that its chunks fit in memory");
            }

            var cap = RuntimeLevels.chunkCap(spec);
            var estimate = MemoryLevels.estimateChunks(spec.worldBorderSize(), server.getPlayerList().getViewDistance());
            if (estimate > cap) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.INVALID_SPEC, "The world border of " + spec.worldBorderSize() + " blocks and the view distance of " + server.getPlayerList().getViewDistance() + " chunks can load " + estimate + " chunks, more than the chunk cap of " + cap + ". Use a smaller border or a larger cap.");
            }
        }

        if (server.getLevel(key) != null) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.KEY_IN_USE, "A level with the key " + id + " exists");
        }

        var existing = LEVELS.get(key);
        if (existing != null) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.BUSY, "The runtime level " + id + " is " + existing.state());
        }

        if (AtlantisLevelStorage.instance().level(id) != null) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.KEY_IN_USE, "The startup level " + id + " in levels.json uses this key");
        }

        if (LEVELS.size() >= Settings.get().getRuntimeLevelsMax()) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.LIMIT_REACHED, "The maximum of " + Settings.get().getRuntimeLevelsMax() + " runtime levels is reached");
        }

        if (spec.source() instanceof LevelSource.CopyLevel copy) {
            RuntimeLevels.checkKey(copy.source());

            if (copy.source().equals(key)) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "A level cannot be a copy of itself");
            }

            var sourceRuntime = LEVELS.get(copy.source());
            if (sourceRuntime != null && sourceRuntime.spec().storage() == StorageMode.MEMORY) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "The runtime level " + copy.source().location() + " is kept in memory and has no files, so it cannot be copied");
            }

            if (sourceRuntime != null && sourceRuntime.state() != RuntimeLevelState.LIVE) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_LOADED, "The runtime level " + copy.source().location() + " is " + sourceRuntime.state().name().toLowerCase(Locale.ROOT) + ", so it cannot be copied now");
            }
        }

        if (spec.storage() == StorageMode.PERSISTENT && !spec.source().isSerializable()) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.NOT_SERIALIZABLE, "A persistent level needs a registered chunk generator, not a generator function");
        }

        if (spec.newDimensionType() != null) {
            RuntimeDimensionTypes.addNow(server, spec.dimensionType().location(), spec.newDimensionType());
        }

        var dimensionType = server.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).getHolder(spec.dimensionType())
                .orElseThrow(() -> new RuntimeLevelException(RuntimeLevelException.Reason.UNKNOWN_DIMENSION_TYPE, "The dimension type " + spec.dimensionType().location() + " is not registered. Declare it at startup with AtlantisLevelRegistry.declareDimensionType or in dimension_types.json."));
        var ownedFolder = RuntimeLevels.checkStoredDefinition(spec);
        return new Prepared(dimensionType, RuntimeLevels.makeGenerator(server, spec), ownedFolder, null, () -> false);
    }

    /**
     * Checks that the path of a level key can be part of a folder path. Each part between slashes must not be empty,
     * {@code .} or {@code ..}, so that the folder of the level stays in the folder of its namespace.
     *
     * @param key the level key
     * @throws RuntimeLevelException if the key cannot be used
     */
    static void checkKey(ResourceKey<Level> key) throws RuntimeLevelException {
        if (!RuntimeLevels.isValidKey(key.location())) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.INVALID_SPEC, "The level key " + key.location() + " has an empty, . or .. part, which cannot be used in a folder path");
        }
    }

    /**
     * Checks if a level is a persistent runtime level that is stored but not loaded now, so that it can be created
     * again later.
     *
     * @param key the level key
     * @return {@code true} if the store has a definition for the level and the server has no level with the key
     */
    public static boolean isStoredPersistent(ResourceKey<Level> key) {
        var current = store;
        var server = ServerUtils.server();
        return current != null && server != null && server.getLevel(key) == null && current.definition(key.location().toString()) != null;
    }

    /**
     * Checks if the path of a level key can be part of a folder path. See {@link #checkKey(ResourceKey)}.
     *
     * @param location the location of the level key
     * @return {@code true} if each part of the path is a plain name
     */
    static boolean isValidKey(ResourceLocation location) {
        for (var part : location.getPath().split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks that a path is inside a folder, after both are made absolute and normalized.
     *
     * @param root the folder
     * @param path the path to check
     * @throws RuntimeLevelException if the path is not inside the folder
     */
    static void requireInside(Path root, Path path) throws RuntimeLevelException {
        if (!path.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize())) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.INVALID_SPEC, "The folder " + path + " is not inside " + root);
        }
    }

    /**
     * Uses the stored time of expiry for a persistent level whose spec matches its stored definition, so that its
     * expiry counts from its first creation. Nothing changes if the spec has no expiry or replaces the definition.
     *
     * @param runtime the runtime level
     * @param prepared the resolved values of the checks
     */
    private static void inheritStoredExpiry(RuntimeLevel runtime, Prepared prepared) {
        var current = store;
        var spec = runtime.spec();
        if (current == null || !prepared.ownedFolder() || spec.replaceStoredSpec() || runtime.expiresAt() == null) {
            return;
        }

        var stored = current.definition(spec.key().location().toString());
        if (stored != null && stored.expiresAt() != null && RuntimeLevels.matchesDefinition(stored, spec)) {
            runtime.inheritExpiry(Instant.ofEpochMilli(stored.expiresAt()));
        }
    }

    /**
     * Checks a spec against the stored definition of a persistent level with the same key.
     *
     * @param spec the spec
     * @return {@code true} if a definition exists, so the folder of the level belongs to it
     * @throws RuntimeLevelException if the stored definition is different and the spec does not replace it, or if
     *     the spec is not persistent
     */
    private static boolean checkStoredDefinition(RuntimeLevelSpec spec) throws RuntimeLevelException {
        var current = store;
        var id = spec.key().location().toString();
        var stored = current == null ? null : current.definition(id);
        if (stored == null) {
            return false;
        }

        if (spec.storage() != StorageMode.PERSISTENT) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.SPEC_MISMATCH, id + " is stored as a persistent level. Use a persistent spec, or another key.");
        }

        if (!RuntimeLevels.matchesDefinition(stored, spec) && !spec.replaceStoredSpec()) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.SPEC_MISMATCH, id + " is stored with the generator " + stored.generator() + " " + stored.args() + " and the dimension type " + stored.dimensionType() + ". Use the same spec, or replaceStoredSpec() to change it.");
        }

        return true;
    }

    /**
     * Checks if a spec describes the same level as a stored definition: the same generator and arguments, the same
     * dimension type and the same world border. The owner and the expiry are not compared.
     *
     * @param definition the stored definition
     * @param spec the spec
     * @return {@code true} if they describe the same level
     */
    static boolean matchesDefinition(RuntimeLevelStore.Definition definition, RuntimeLevelSpec spec) {
        return spec.source().generatorSource() instanceof LevelSource.Generator generator
                && generator.key().toString().equals(definition.generator())
                && generator.args().equals(definition.args())
                && spec.dimensionType().location().toString().equals(definition.dimensionType())
                && Objects.equals(spec.worldBorderSize(), definition.worldBorderSize());
    }

    /**
     * Creates the stored definition of a persistent level.
     *
     * @param runtime the runtime level, whose source must be a {@link LevelSource.Generator}
     * @return the definition
     */
    private static RuntimeLevelStore.Definition definition(RuntimeLevel runtime) {
        var spec = runtime.spec();
        var generator = (LevelSource.Generator) spec.source().generatorSource();
        var expiresAt = runtime.expiresAt();
        var autoRecreate = runtime.addonOwner() == null || !spec.tiedToOwner();
        return new RuntimeLevelStore.Definition(generator.key().toString(), generator.args(), spec.dimensionType().location().toString(), spec.worldBorderSize(), runtime.owner(), expiresAt == null ? null : expiresAt.toEpochMilli(), spec.deleteFilesOnExpiry(), autoRecreate, spec.tiedToOwner());
    }

    /**
     * Creates the spec of a persistent level from its stored definition. The exit function is not stored, so players
     * in the level go to the world spawn when it is removed.
     *
     * @param key the key of the level
     * @param definition the stored definition
     * @return the spec
     */
    static RuntimeLevelSpec specFromDefinition(ResourceKey<Level> key, RuntimeLevelStore.Definition definition) {
        var builder = RuntimeLevelSpec.builder(key)
                .generator(ResourceLocation.parse(definition.generator()), definition.args().toArray(String[]::new))
                .dimensionType(definition.dimensionType())
                .storage(StorageMode.PERSISTENT)
                .owner(definition.owner())
                .tiedToOwner(definition.tiedToOwner());
        if (definition.worldBorderSize() != null) {
            builder.worldBorder(definition.worldBorderSize());
        }

        if (definition.expiresAt() != null) {
            builder.expireAt(Instant.ofEpochMilli(definition.expiresAt()));
        }

        if (definition.deleteFilesOnExpiry()) {
            builder.deleteFilesOnExpiry();
        }

        return builder.build();
    }

    /**
     * Creates the persistent levels of the store again. Atlantis calls this when the server has started, on the
     * server thread before the first tick, so that players who log in find their level. A level whose generator or
     * dimension type is missing, or that fails for another reason, is skipped and its definition and files are kept.
     * A level that expired while the server was stopped is not created, and its definition is removed, also if its
     * addon creates it. If a startup level uses the key of an expired level now, only the definition is removed. A
     * definition whose key cannot be used is logged and kept.
     *
     * @param server the server that started
     */
    public static void recreatePersistent(MinecraftServer server) {
        var current = store;
        if (current == null) {
            return;
        }

        var now = System.currentTimeMillis();
        var recreated = 0;
        for (var entry : current.definitions().entrySet()) {
            var definition = entry.getValue();
            var location = ResourceLocation.tryParse(entry.getKey());
            if (location == null || !RuntimeLevels.isValidKey(location)) {
                AtlantisLogger.error("The stored runtime level {} has a key that is not valid. It is skipped, and its definition is kept.", entry.getKey());
                continue;
            }

            var key = ResourceKey.create(Registries.DIMENSION, location);
            if (definition.expiresAt() != null && definition.expiresAt() <= now) {
                if (server.getLevel(key) != null || AtlantisLevelStorage.instance().level(entry.getKey()) != null) {
                    AtlantisLogger.warn("The stored runtime level {} expired, but a startup level uses its key now. Its definition is removed, and the level and its files are kept.", location);
                    current.removeDefinition(entry.getKey());
                    continue;
                }

                AtlantisLogger.info("The persistent runtime level {} expired while the server was stopped", location);
                current.removeDefinition(entry.getKey());
                current.markRemoved(entry.getKey());

                if (definition.deleteFilesOnExpiry()) {
                    RuntimeLevels.moveToTrash(server, key, server.storageSource.getDimensionPath(key), kept -> {});
                }

                continue;
            }

            if (!definition.autoRecreate()) {
                continue;
            }

            try {
                RuntimeLevels.createNow(server, RuntimeLevels.specFromDefinition(key, definition), definition.owner());
                recreated++;
            } catch (RuntimeLevelException | RuntimeException e) {
                AtlantisLogger.warn("Could not create the persistent runtime level {} again: {}. Its definition and files are kept.", location, e.getMessage());
            }
        }

        if (recreated > 0) {
            AtlantisLogger.info("Created {} again", TextUtils.count(recreated, "persistent runtime level", "persistent runtime levels"));
        }
    }

    /**
     * Creates a level at once on the server thread. Only call this when the server does not iterate over its levels,
     * for example when it has started and before its first tick.
     *
     * @param server the server
     * @param spec the spec
     * @param owner the ID of the owner
     * @return the live level
     * @throws RuntimeLevelException if the level cannot be created
     */
    private static RuntimeLevel createNow(MinecraftServer server, RuntimeLevelSpec spec, String owner) throws RuntimeLevelException {
        var runtime = new RuntimeLevel(spec, owner, RuntimeLevels.addonWithId(owner));
        var prepared = RuntimeLevels.snapshotLiveSource(server, spec, RuntimeLevels.validate(server, spec));
        if (LEVELS.putIfAbsent(spec.key(), runtime) != null) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.BUSY, "Another operation for " + spec.key().location() + " is in progress");
        }

        RuntimeLevels.inheritStoredExpiry(runtime, prepared);
        var future = new CompletableFuture<RuntimeLevel>();
        try {
            RuntimeLevels.prepareFiles(server, runtime, prepared);
        } catch (RuntimeException e) {
            var exception = RuntimeLevels.asException(e, RuntimeLevelException.Reason.IO_FAILED, "Cannot prepare the files of " + spec.key().location());
            RuntimeLevels.failCreation(runtime, future, exception);
            throw exception;
        }

        RuntimeLevels.load(server, runtime, prepared, future);

        try {
            return future.join();
        } catch (CompletionException e) {
            throw RuntimeLevels.asException(e, RuntimeLevelException.Reason.LOAD_FAILED, "Cannot add the level " + spec.key().location());
        }
    }

    /**
     * Creates the chunk generator of a spec.
     *
     * @param server the server
     * @param spec the spec
     * @return the chunk generator
     * @throws RuntimeLevelException if the generator is not registered, or its function fails or gives nothing
     */
    private static ChunkGenerator makeGenerator(MinecraftServer server, RuntimeLevelSpec spec) throws RuntimeLevelException {
        ChunkGenerator generator;
        try {
            if (spec.source().generatorSource() instanceof LevelSource.Generator source) {
                if (!AtlantisLevelRegistry.hasChunkGenerator(source.key())) {
                    throw new RuntimeLevelException(RuntimeLevelException.Reason.UNKNOWN_GENERATOR, "The chunk generator " + source.key() + " is not registered");
                }

                var location = spec.key().location();
                var level = AtlantisLevel.builder(location.getNamespace(), location.getPath()).build(false);
                var biomes = RegistryOps.RegistryInfo.fromRegistryLookup(server.registryAccess().lookupOrThrow(Registries.BIOME));
                generator = AtlantisLevelRegistry.getChunkGenerator(source.key(), level, biomes, source.args().toArray(String[]::new));
            } else if (spec.source().generatorSource() instanceof LevelSource.GeneratorSupplier source) {
                generator = source.factory().apply(server.registryAccess());
            } else {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.NOT_SUPPORTED, "The source " + spec.source().getClass().getSimpleName() + " is not supported yet");
            }
        } catch (InvalidAtlantisLevelException | RuntimeException e) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.GENERATOR_FAILED, "The chunk generator of " + spec.key().location() + " failed: " + e.getMessage(), e);
        }

        if (generator == null) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.GENERATOR_FAILED, "The chunk generator of " + spec.key().location() + " gave nothing");
        }

        return generator;
    }

    /**
     * Prepares the folder of the level. Runs on the file thread.
     *
     * @param server the server
     * @param runtime the runtime level
     * @param prepared the resolved values of the checks. If the folder of a persistent level belongs to it, existing
     *     data is used and nothing is copied.
     * @throws RuntimeException if the folder cannot be prepared
     */
    private static void prepareFiles(MinecraftServer server, RuntimeLevel runtime, Prepared prepared) {
        var key = runtime.key();
        var ownedFolder = prepared.ownedFolder();
        var copy = runtime.spec().source() instanceof LevelSource.CopyLevel || runtime.spec().source() instanceof LevelSource.CopyArchive;
        try {
            if (runtime.spec().storage() == StorageMode.PERSISTENT) {
                var directory = server.storageSource.getDimensionPath(key);
                RuntimeLevels.requireInside(RuntimeLevels.dimensionsRoot(server), directory);
                var blockers = LevelFiles.blockers(directory);
                var unused = blockers.isEmpty();
                runtime.setCreatedFiles(unused);

                if (!unused && !ownedFolder && !runtime.spec().reuseExistingFolder()) {
                    throw new RuntimeLevelException(RuntimeLevelException.Reason.FOLDER_IN_USE, "The folder " + directory + " already contains files that no runtime level owns: " + LevelFiles.describe(blockers) + ". Move or delete only these files, or use reuseExistingFolder() to use them for the level.");
                }

                runtime.setDirectory(directory);

                if (copy && !ownedFolder) {
                    if (!unused) {
                        throw new RuntimeLevelException(RuntimeLevelException.Reason.FOLDER_IN_USE, "The folder " + directory + " already contains files, so nothing can be copied into it: " + LevelFiles.describe(blockers));
                    }

                    RuntimeLevels.copyInto(server, runtime, prepared, directory);
                }
            } else {
                var root = RuntimeLevels.transientRoot(server).resolve(key.location().getNamespace()).resolve(key.location().getPath() + "-" + UUID.randomUUID());
                RuntimeLevels.requireInside(RuntimeLevels.transientRoot(server), root);
                Files.createDirectories(root);
                var access = LevelStorageSource.createDefault(root).createAccess("level");
                runtime.setTemporaryStorage(root, access);
                var directory = access.getDimensionPath(key);
                if (copy) {
                    RuntimeLevels.copyInto(server, runtime, prepared, directory);
                }

                runtime.setDirectory(directory);
            }

            var current = store;
            if (current != null) {
                current.markLive(key.location().toString(), runtime.spec().storage(), runtime.directory());
            }
        } catch (IOException | RuntimeLevelException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Copies the chunk data of the source of a level into a staging folder in {@code world/atlantis/staging}, checks
     * it, and then moves it to the target. It runs on the file thread, so it reads the runtime levels and never the
     * levels of the server. If any step fails, the staging folder is deleted, and {@link #failCreation} deletes what
     * the last move brought to the target. Staging folders that a crash leaves behind are deleted at the next start.
     *
     * @param server the server
     * @param runtime the runtime level, whose source is a copy
     * @param prepared the resolved dimension type of the level
     * @param target the folder of the level data, which must not contain data of the level
     * @throws RuntimeLevelException if the source cannot be used
     * @throws IOException if the files cannot be copied
     */
    private static void copyInto(MinecraftServer server, RuntimeLevel runtime, Prepared prepared, Path target) throws RuntimeLevelException, IOException {
        var staging = RuntimeLevels.stagingRoot(server).resolve(UUID.randomUUID().toString());
        Files.createDirectories(staging.getParent());
        var started = System.nanoTime();
        try {
            String description;
            boolean allowHeightMismatch;
            if (runtime.spec().source() instanceof LevelSource.CopyLevel copy && prepared.live() != null) {
                var live = prepared.live();
                description = "The loaded level " + copy.source().location();
                allowHeightMismatch = copy.options().allowHeightMismatch();
                LiveLevelCopy.copy(live, staging, prepared.stillLoaded());
            } else if (runtime.spec().source() instanceof LevelSource.CopyLevel copy) {
                var from = server.storageSource.getDimensionPath(copy.source());
                var sourceRuntime = LEVELS.get(copy.source());
                if (sourceRuntime != null && sourceRuntime.state().isLoaded()) {
                    throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_LOADED, "The level " + copy.source().location() + " was loaded while the copy was prepared");
                }

                if (!Files.isDirectory(from.resolve("region"))) {
                    throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "The level " + copy.source().location() + " has no region folder at " + from);
                }

                description = "The level " + copy.source().location();
                allowHeightMismatch = copy.options().allowHeightMismatch();
                LevelCopier.copyFolder(from, staging, copy.options().includeData());
            } else if (runtime.spec().source() instanceof LevelSource.CopyArchive archive) {
                if (!Files.isRegularFile(archive.archive())) {
                    throw new RuntimeLevelException(RuntimeLevelException.Reason.SOURCE_INVALID, "The archive " + archive.archive() + " does not exist");
                }

                description = "The archive " + archive.archive().getFileName();
                allowHeightMismatch = archive.options().allowHeightMismatch();
                var limits = new LevelCopier.Limits(Settings.get().getRuntimeLevelsArchiveMaxEntries(), Settings.get().getRuntimeLevelsArchiveMaxBytes());
                LevelCopier.extractArchive(archive.archive(), archive.dimension(), staging, archive.options().includeData(), limits);
            } else {
                return;
            }

            var type = prepared.dimensionType().value();
            LevelCopier.check(staging, type.minY(), type.height(), allowHeightMismatch, description);

            LevelFiles.place(staging, target);
            AtlantisLogger.info("Copied {} into the runtime level {} in {} ms", description.substring(4), runtime.key().location(), (System.nanoTime() - started) / 1_000_000);
        } catch (RuntimeLevelException | IOException | RuntimeException e) {
            RuntimeLevels.deleteRecursively(staging);
            throw e;
        }
    }

    /**
     * Builds the level and adds it to the server. Runs on the server thread between two ticks. If any step fails,
     * every earlier step is undone.
     *
     * @param server the server
     * @param runtime the runtime level
     * @param prepared the resolved dimension type and chunk generator
     * @param future the future of the creation
     */
    private static void load(MinecraftServer server, RuntimeLevel runtime, Prepared prepared, CompletableFuture<RuntimeLevel> future) {
        var key = runtime.key();
        var loadFired = false;
        runtime.setState(RuntimeLevelState.LOADING);

        try {
            if (stopping) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_STOPPING, "The server stops");
            }

            RuntimeLevels.requireNotCancelled(runtime);

            if (server.getLevel(key) != null) {
                throw new RuntimeLevelException(RuntimeLevelException.Reason.KEY_IN_USE, "A level with the key " + key.location() + " was added in the meantime");
            }

            var access = runtime.temporaryAccess() != null ? runtime.temporaryAccess() : server.storageSource;
            var worldData = server.getWorldData();
            if (runtime.spec().storage() == StorageMode.MEMORY) {
                var copy = runtime.spec().source() instanceof LevelSource.CopyLevel || runtime.spec().source() instanceof LevelSource.CopyArchive;
                MemoryLevels.register(runtime, !copy, RuntimeLevels.chunkCap(runtime.spec()));
            }

            var level = new ServerLevel(server, server.executor, access, new DerivedLevelData(worldData, worldData.overworldData()), key, new LevelStem(prepared.dimensionType(), prepared.generator()), new NoProgress(), worldData.isDebugWorld(), BiomeManager.obfuscateSeed(worldData.worldGenOptions().seed()), List.of(), false, server.overworld().getRandomSequences());
            runtime.setServerLevel(level);

            if (runtime.spec().storage() == StorageMode.MEMORY) {
                MemoryLevels.registerData(level.getDataStorage());
                level.noSave = true;
            }

            var borderSize = runtime.spec().worldBorderSize();
            if (borderSize == null) {
                var listener = new BorderChangeListener.DelegateBorderChangeListener(level.getWorldBorder());
                server.overworld().getWorldBorder().addListener(listener);
                runtime.setBorderListener(listener);
                level.getWorldBorder().applySettings(server.overworld().getWorldBorder().createSettings());
            } else {
                runtime.setBorderListener(RuntimeLevelBorders.setUp(level, borderSize));
            }

            server.levels.put(key, level);
            Mods.modLoader().onLevelsChanged(server);
            level.setSpawnSettings(server.isSpawningMonsters(), server.isSpawningAnimals());
            loadFired = true;
            Mods.modLoader().fireLevelLoad(level);
            HybridLevels.onAdded(level);

            if (runtime.spec().storage() == StorageMode.PERSISTENT) {
                RuntimeLevels.reinstateForcedChunks(level);
            }

            AtlantisChunkLoader.loadPermanentChunks(key);
            var current = store;
            if (runtime.spec().storage() == StorageMode.PERSISTENT && current != null) {
                current.putDefinition(key.location().toString(), RuntimeLevels.definition(runtime));
            }

            if (current != null) {
                current.markCreated(key.location().toString());
            }

            runtime.setState(RuntimeLevelState.LIVE);
            RuntimeLevels.attachToOwner(runtime, prepared.generator());
        } catch (Throwable e) {
            RuntimeLevels.rollback(server, runtime, loadFired);
            RuntimeLevels.failCreation(runtime, future, RuntimeLevels.asException(e, RuntimeLevelException.Reason.LOAD_FAILED, "Cannot add the level " + key.location()));
            return;
        }

        AtlantisLogger.info("Created the runtime level {} ({}, owner {})", key.location(), runtime.spec().storage(), runtime.owner());
        RuntimeLevels.emit(UEvent.RUNTIME_LEVEL_CREATED, new RuntimeLevelEventPayload.Created(runtime));
        future.complete(runtime);
    }

    /**
     * Forces the chunks again that the forced chunk data of a persistent level lists, as the server does for its
     * levels at startup.
     *
     * @param level the level
     */
    private static void reinstateForcedChunks(ServerLevel level) {
        var data = level.getDataStorage().get(ForcedChunksSavedData.factory(), "chunks");
        if (data == null) {
            return;
        }

        for (var chunk : data.getChunks()) {
            level.getChunkSource().updateChunkForced(new ChunkPos(chunk), true);
        }

        Mods.modLoader().reinstateLoaderForcedChunks(level, data);
    }

    /**
     * Undoes a creation that failed while loading. It fires the loader's unload event if the load event was fired,
     * removes the level from the server and closes it. {@link #failCreation} then closes the storage and deletes the
     * folder of a level that is not persistent.
     *
     * @param server the server
     * @param runtime the runtime level
     * @param loadFired {@code true} if the loader's level load event was fired
     */
    private static void rollback(MinecraftServer server, RuntimeLevel runtime, boolean loadFired) {
        var level = runtime.serverLevel();
        if (level != null) {
            if (!HybridLevels.removeLevel(server, level)) {
                if (loadFired) {
                    try {
                        Mods.modLoader().fireLevelUnload(level);
                    } catch (RuntimeException e) {
                        AtlantisLogger.error("A listener failed while the runtime level " + runtime.key().location() + " unloaded after its creation failed", e);
                    }
                }

                if (server.levels.get(runtime.key()) == level) {
                    server.levels.remove(runtime.key());
                    Mods.modLoader().onLevelsChanged(server);
                }
            }

            var listener = runtime.borderListener();
            if (listener != null) {
                server.overworld().getWorldBorder().removeListener(listener);
            }

            try {
                level.close();
            } catch (Exception e) {
                AtlantisLogger.error("Cannot close the level " + runtime.key().location() + " after its creation failed", e);
            }

            MemoryLevels.unregister(runtime.key(), level.getDataStorage());
            CLOSED.add(new WeakReference<>(level));
            runtime.setServerLevel(null);
        }
    }

    /**
     * Marks a creation as failed. It closes the temporary storage, deletes the temporary folder, deletes the files of
     * a persistent level if the creation made them, forgets the level in the store and fails the future.
     *
     * @param runtime the runtime level
     * @param future the future of the creation
     * @param error the reason of the failure
     */
    private static void failCreation(RuntimeLevel runtime, CompletableFuture<RuntimeLevel> future, RuntimeLevelException error) {
        runtime.setState(RuntimeLevelState.FAILED);

        if (runtime.serverLevel() == null) {
            MemoryLevels.unregister(runtime.key(), null);
        }

        RuntimeLevels.closeTemporaryStorage(runtime, false);

        if (runtime.spec().storage() == StorageMode.PERSISTENT && runtime.createdFiles() && runtime.directory() != null) {
            LevelFiles.delete(runtime.directory());
        }

        var current = store;
        if (current != null && runtime.directory() != null) {
            current.forget(runtime.key().location().toString());
        }

        LEVELS.remove(runtime.key(), runtime);
        runtime.forgetTeardown();
        AtlantisLogger.warn("Could not create the runtime level {}: {}", runtime.key().location(), error.getMessage());
        future.completeExceptionally(error);
        runtime.markFailed();
    }

    /**
     * Starts the removal of a level. Runs on the server thread between two ticks.
     *
     * @param server the server
     * @param key the key of the level
     * @param reason the reason of the removal
     * @param options the options of the removal
     * @param future the future of the removal
     */
    private static void beginRemove(MinecraftServer server, ResourceKey<Level> key, RemoveReason reason, RemoveOptions options, CompletableFuture<Void> future) {
        var runtime = LEVELS.get(key);
        if (runtime == null) {
            var message = server.getLevel(key) != null ? "The level " + key.location() + " is not a runtime level" : "There is no runtime level " + key.location();
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.NOT_RUNTIME, message));
            return;
        }

        if (runtime.state() != RuntimeLevelState.LIVE) {
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.BUSY, "The runtime level " + key.location() + " is " + runtime.state()));
            return;
        }

        RuntimeLevels.startRemoval(server, runtime, reason, options, future);
    }

    /**
     * Moves the players out of a live level and releases what Atlantis holds of it. A removal at shutdown finishes at
     * once. Other removals drain the level over several ticks first.
     *
     * @param server the server
     * @param runtime the runtime level
     * @param reason the reason of the removal
     * @param options the options of the removal
     * @param future the future of the removal
     */
    private static void startRemoval(MinecraftServer server, RuntimeLevel runtime, RemoveReason reason, RemoveOptions options, CompletableFuture<Void> future) {
        var level = runtime.serverLevel();
        runtime.startRemoval(reason, options, future);
        runtime.setState(RuntimeLevelState.REMOVING);
        RuntimeLevels.emit(UEvent.RUNTIME_LEVEL_REMOVING, new RuntimeLevelEventPayload.Removing(runtime, reason));

        if (level == null) {
            RuntimeLevels.finishRemoval(server, runtime);
            return;
        }

        var moved = LevelEvacuator.evacuate(runtime, level);
        if (moved > 0) {
            AtlantisLogger.info("Moved {} out of the runtime level {}", TextUtils.count(moved, "player", "players"), runtime.key().location());
        }

        try {
            AtlantisChunkLoader.releaseChunks(runtime.key(), runtime.spec().storage().isTemporary());
            Schematics.forgetHistory(runtime.key());
        } catch (RuntimeException e) {
            AtlantisLogger.error("Cannot release the references of Atlantis to the runtime level " + runtime.key().location(), e);
        }

        level.noSave = false;
        level.getChunkSource().removeTicketsOnClosing();

        if (reason == RemoveReason.SHUTDOWN || reason == RemoveReason.OWNER_TEARDOWN) {
            RuntimeLevels.drainNow(runtime, level);
            RuntimeLevels.finishRemoval(server, runtime);
            return;
        }

        runtime.setState(RuntimeLevelState.DRAINING);
    }

    /**
     * Unloads the chunks of a level at once on the server thread, as the server does when it stops. The drain stops
     * after {@value #DRAIN_NOW_LIMIT_MILLIS} milliseconds, so that a level that does not unload cannot block the
     * server. The entities that are still loaded then are unloaded by hand.
     *
     * @param runtime the runtime level
     * @param level the server level, whose tickets are already removed
     */
    private static void drainNow(RuntimeLevel runtime, ServerLevel level) {
        runtime.setState(RuntimeLevelState.DRAINING);
        var chunks = level.getChunkSource();
        var deadline = System.nanoTime() + DRAIN_NOW_LIMIT_MILLIS * 1_000_000L;
        while ((chunks.chunkMap.hasWork() || chunks.getLoadedChunksCount() > 0) && System.nanoTime() < deadline) {
            chunks.tick(() -> true, false);

            if (!chunks.pollTask()) {
                LockSupport.parkNanos(1_000_000L);
            }
        }

        if (chunks.getLoadedChunksCount() > 0) {
            RuntimeLevels.unloadRemainingEntities(runtime, level);
        }

        runtime.setState(RuntimeLevelState.REMOVING);
    }

    /**
     * Records the removal of a level in the context of the addon that owns it, if the level is tied to its owner. If
     * an untied level uses classes of its addon, the addon is marked to need a restart, because the level would keep
     * those classes in memory after a reload. The context forgets an untied level, because a teardown does not remove
     * it.
     *
     * @param runtime the runtime level
     * @param generator the chunk generator of the level
     */
    private static void attachToOwner(RuntimeLevel runtime, ChunkGenerator generator) {
        var addon = runtime.addonOwner();
        if (addon == null) {
            return;
        }

        if (runtime.spec().tiedToOwner()) {
            runtime.recordTeardown(() -> RuntimeLevels.removeForOwner(runtime));
            return;
        }

        runtime.forgetTeardown();
        var usesAddonClasses = addon.equals(AddonOwnership.ownerOfObject(generator))
                || (runtime.spec().source() instanceof LevelSource.GeneratorSupplier supplier && addon.equals(AddonOwnership.ownerOfObject(supplier.factory())));
        if (usesAddonClasses) {
            AddonRegistries.markRestartRequired(addon, "keeps the runtime level " + runtime.key().location() + ", which uses its classes");
        }
    }

    /**
     * Runs when the addon that creates or owns a level is torn down. A creation that has not finished is cancelled, so
     * that it fails with {@link RuntimeLevelException.Reason#OWNER_TORN_DOWN} and nothing is added. A live level that
     * is tied to the addon is removed with {@link #removeForOwner(RuntimeLevel)}.
     *
     * @param runtime the runtime level
     */
    private static void cancelForOwner(RuntimeLevel runtime) {
        var state = runtime.state();
        if (state == RuntimeLevelState.PREPARING || state == RuntimeLevelState.LOADING) {
            runtime.cancel();
            return;
        }

        if (runtime.spec().tiedToOwner()) {
            RuntimeLevels.removeForOwner(runtime);
        }
    }

    /**
     * Removes a level because the addon that owns it is torn down. Between two ticks, the removal finishes before this
     * method returns, so that the addon can create the level again when it is set up. Inside a tick, the removal is
     * queued instead, because the server iterates over its levels then.
     *
     * @param runtime the runtime level
     */
    private static void removeForOwner(RuntimeLevel runtime) {
        var server = ServerUtils.server();
        if (server == null || LEVELS.get(runtime.key()) != runtime) {
            return;
        }

        if (!server.isSameThread() || insideTick) {
            if (runtime.state() == RuntimeLevelState.LIVE) {
                RuntimeLevels.remove(runtime.key(), RemoveReason.OWNER_TEARDOWN, RemoveOptions.defaults());
            }
            return;
        }

        switch (runtime.state()) {
            case LIVE -> RuntimeLevels.startRemoval(server, runtime, RemoveReason.OWNER_TEARDOWN, RemoveOptions.defaults(), new CompletableFuture<>());
            case DRAINING -> {
                var level = runtime.serverLevel();
                if (level != null) {
                    RuntimeLevels.drainNow(runtime, level);
                }

                RuntimeLevels.finishRemoval(server, runtime);
            }
            case REMOVING -> RuntimeLevels.finishRemoval(server, runtime);
            default -> {
            }
        }
    }

    /**
     * Finds the addon with an ID.
     *
     * @param id the ID of a mod or addon
     * @return the ID if an addon with it is loaded, otherwise {@code null}
     */
    private static @Nullable String addonWithId(String id) {
        return Trident.container(id) != null ? id : null;
    }

    /**
     * Marks the start of a server tick, so that removals for an addon teardown inside the tick are queued. Atlantis
     * calls this at the start of each server tick.
     *
     * @param server the server that ticks
     */
    public static void onServerTickPre(MinecraftServer server) {
        insideTick = true;
        MemoryLevels.applyPins(server);
    }

    /**
     * Advances the draining levels. Atlantis calls this at the end of each server tick. A level that has no loaded
     * chunks and no chunk work left, or that ran out of time, is queued to close.
     *
     * @param server the server
     */
    public static void onServerTickPost(MinecraftServer server) {
        insideTick = false;
        RuntimeLevels.runDeferred();
        MemoryLevels.applyPins(server);

        if (server.getTickCount() % 20 == 0) {
            RuntimeLevels.removeExpired(server);
            RuntimeDimensionTypes.expire();
        }

        for (var runtime : LEVELS.values()) {
            if (runtime.state() != RuntimeLevelState.DRAINING) {
                continue;
            }

            var level = runtime.serverLevel();
            if (level == null) {
                continue;
            }

            if (!LevelEvacuator.playersIn(level).isEmpty()) {
                LevelEvacuator.evacuate(runtime, level);
            }

            var ticks = runtime.tickDrain();
            var idle = level.getChunkSource().getLoadedChunksCount() == 0 && !level.getChunkSource().chunkMap.hasWork();
            var timedOut = ticks >= Settings.get().getRuntimeLevelsDrainTimeoutTicks();
            if (!idle && !timedOut) {
                continue;
            }

            if (!idle) {
                RuntimeLevels.unloadRemainingEntities(runtime, level);
            }

            runtime.setState(RuntimeLevelState.REMOVING);

            if (!RuntimeLevels.queue(server, () -> RuntimeLevels.finishRemoval(server, runtime))) {
                RuntimeLevels.finishRemoval(server, runtime);
            }
        }
    }

    /**
     * Starts the removal of every live level whose time ran out.
     *
     * @param server the server
     */
    private static void removeExpired(MinecraftServer server) {
        var now = Instant.now();
        for (var runtime : LEVELS.values()) {
            var expiresAt = runtime.expiresAt();
            if (runtime.state() == RuntimeLevelState.LIVE && expiresAt != null && !now.isBefore(expiresAt)) {
                AtlantisLogger.info("The runtime level {} expired", runtime.key().location());
                RuntimeLevels.remove(runtime.key(), RemoveReason.EXPIRED, RemoveOptions.defaults());
            }
        }
    }

    /**
     * Unloads the entities that are still in a level after its drain ran out of time, so that mods see them leave.
     *
     * @param runtime the runtime level
     * @param level the server level
     */
    private static void unloadRemainingEntities(RuntimeLevel runtime, ServerLevel level) {
        var entities = new ArrayList<Entity>();
        level.getAllEntities().forEach(entities::add);
        AtlantisLogger.warn("The runtime level {} did not unload in time: {} and {} are still loaded. Atlantis unloads the entities itself.", runtime.key().location(), TextUtils.count(level.getChunkSource().getLoadedChunksCount(), "chunk", "chunks"), TextUtils.count(entities.size(), "entity", "entities"));

        for (var entity : entities) {
            if (!(entity instanceof ServerPlayer) && !entity.isRemoved()) {
                entity.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
            }
        }
    }

    /**
     * Closes a level that is being removed, removes it from the server and deletes the files of a level that is not
     * persistent. A failure to close is logged, and the removal still finishes, because the level is out of the map.
     *
     * @param server the server
     * @param runtime the runtime level
     */
    private static void finishRemoval(MinecraftServer server, RuntimeLevel runtime) {
        if (runtime.state() == RuntimeLevelState.REMOVED) {
            return;
        }

        var key = runtime.key();
        var level = runtime.serverLevel();
        var reason = runtime.removeReason() == null ? RemoveReason.REQUESTED : runtime.removeReason();
        if (level != null) {
            RuntimeLevels.disconnectRemainingPlayers(runtime, level);
            HybridLevels.beforeRemoval(level);
            var listener = runtime.borderListener();
            if (listener != null) {
                server.overworld().getWorldBorder().removeListener(listener);
            }

            if (!HybridLevels.removeLevel(server, level)) {
                try {
                    Mods.modLoader().fireLevelUnload(level);
                } catch (RuntimeException e) {
                    AtlantisLogger.error("A listener failed while the runtime level " + key.location() + " unloaded", e);
                }

                if (server.levels.get(key) == level) {
                    server.levels.remove(key);
                    Mods.modLoader().onLevelsChanged(server);
                }
            }

            try {
                if (runtime.spec().storage() == StorageMode.PERSISTENT) {
                    level.save(null, true, false);
                }

                level.close();
            } catch (Exception e) {
                AtlantisLogger.error("Cannot close the runtime level " + key.location(), e);
            }

            MemoryLevels.unregister(key, level.getDataStorage());
            CLOSED.add(new WeakReference<>(level));

            if (reason == RemoveReason.OWNER_TEARDOWN && runtime.addonOwner() != null) {
                AddonLeakDetector.watch(runtime.addonOwner(), List.of(), level, List.of());
            }

            runtime.setServerLevel(null);
        }

        RuntimeLevels.closeTemporaryStorage(runtime, reason == RemoveReason.SHUTDOWN);
        var current = store;
        if (current != null) {
            current.markRemoved(key.location().toString());

            if (runtime.spec().storage() == StorageMode.PERSISTENT && (reason == RemoveReason.REQUESTED || reason == RemoveReason.EXPIRED)) {
                current.removeDefinition(key.location().toString());
            }
        }

        var trash = runtime.spec().storage() == StorageMode.PERSISTENT && runtime.directory() != null
                && ((reason == RemoveReason.REQUESTED && runtime.removeOptions().deleteFiles()) || (reason == RemoveReason.EXPIRED && runtime.spec().deleteFilesOnExpiry()));
        runtime.setState(RuntimeLevelState.REMOVED);
        LEVELS.remove(key, runtime);
        runtime.forgetTeardown();
        AtlantisLogger.info("Removed the runtime level {} ({})", key.location(), reason);
        RuntimeLevels.emit(UEvent.RUNTIME_LEVEL_REMOVED, new RuntimeLevelEventPayload.Removed(runtime, reason));
        var removal = runtime.removal();
        if (trash) {
            var directory = runtime.directory();
            RuntimeLevels.runTrashMove(server, () -> {
                try {
                    runtime.setTrashedTo(RuntimeLevels.moveToTrash(server, key, directory, runtime::setKeptFiles));
                } finally {
                    if (removal != null) {
                        FINISHED_REMOVALS.add(removal);
                    }
                }
            });
        } else if (removal != null) {
            removal.complete(null);
        }
    }

    /**
     * Runs a move to the trash on the file thread, then completes the finished removals on the server thread. While the
     * server stops, it runs the move at once, because the game can end before the file thread is free.
     *
     * @param server the server
     * @param move the move
     */
    static void runTrashMove(MinecraftServer server, Runnable move) {
        var task = new FutureTask<Void>(move, null);
        if (stopping) {
            task.run();
            RuntimeLevels.completeFinishedRemovals();
            return;
        }

        TRASH_MOVES.add(task);
        IO.execute(() -> {
            task.run();
            TRASH_MOVES.remove(task);
            RuntimeLevels.betweenTicks(server, RuntimeLevels::completeFinishedRemovals);
        });
    }

    /**
     * Runs the moves to the trash that still wait for the file thread, and waits for a move that runs. Atlantis calls
     * this on the server thread while the server stops.
     */
    static void finishTrashMoves() {
        FutureTask<Void> task;
        while ((task = TRASH_MOVES.poll()) != null) {
            task.run();

            try {
                task.get();
            } catch (ExecutionException e) {
                AtlantisLogger.error("A move to the trash failed", e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Completes the removals whose files are in the trash. Runs on the server thread, because the callers of
     * {@link #remove(ResourceKey, RemoveOptions)} expect their callbacks there.
     */
    private static void completeFinishedRemovals() {
        CompletableFuture<Void> removal;
        while ((removal = FINISHED_REMOVALS.poll()) != null) {
            removal.complete(null);
        }
    }

    /**
     * Moves out the players that are still in a level just before it closes, and disconnects those that cannot be
     * moved, for example because a plugin cancelled their teleport. A disconnected player logs in at the world spawn,
     * because the level is then a removed runtime level.
     *
     * @param runtime the runtime level
     * @param level the server level
     */
    private static void disconnectRemainingPlayers(RuntimeLevel runtime, ServerLevel level) {
        LevelEvacuator.evacuate(runtime, level);

        for (var player : LevelEvacuator.playersIn(level)) {
            AtlantisLogger.warn("{} could not be moved out of the runtime level {}, so it is disconnected", player.getScoreboardName(), runtime.key().location());

            try {
                LevelEvacuator.disconnect(player, TextUtils.asComponent(Strings.Level.Removed.format()));
            } catch (RuntimeException e) {
                AtlantisLogger.error("Cannot disconnect " + player.getScoreboardName() + " from the runtime level " + runtime.key().location(), e);
            }
        }
    }

    /**
     * Closes the storage of a level that is not persistent and deletes its temporary folder.
     *
     * @param runtime the runtime level
     * @param now {@code true} to delete the folder on the current thread, {@code false} to delete it on the file
     *     thread
     */
    private static void closeTemporaryStorage(RuntimeLevel runtime, boolean now) {
        var access = runtime.temporaryAccess();
        if (access != null) {
            try {
                access.close();
            } catch (IOException e) {
                AtlantisLogger.error("Cannot release the folder lock of the runtime level " + runtime.key().location(), e);
            }
        }

        var root = runtime.temporaryRoot();
        if (root == null) {
            return;
        }

        Runnable delete = () -> {
            RuntimeLevels.deleteRecursively(root);
            RuntimeLevels.deleteIfEmpty(root.getParent());
        };
        if (now) {
            delete.run();
        } else {
            IO.execute(delete);
        }
    }

    /**
     * Deletes a folder if it is empty. A folder that is not empty, or that cannot be deleted, stays.
     *
     * @param folder the folder
     */
    private static void deleteIfEmpty(@Nullable Path folder) {
        if (folder == null) {
            return;
        }

        try {
            Files.deleteIfExists(folder);
        } catch (IOException e) {
            // noop
        }
    }

    /**
     * Sets up the runtime levels of a server. Atlantis calls this when the server starts, before any runtime level
     * exists. It loads the store of the world, moves the levels that are still recorded as live (after a crash) to the
     * removed levels, forgets old removed levels and deletes every temporary and staging folder.
     *
     * @param server the server that starts
     */
    public static void onServerStarting(MinecraftServer server) {
        stopping = false;
        LEVELS.clear();
        CLOSED.clear();
        var folder = server.getWorldPath(LevelResource.ROOT).resolve(WORLD_FOLDER);
        var loaded = RuntimeLevelStore.load(folder.resolve(RuntimeLevelStore.FILE_NAME));
        var leftovers = loaded.markLeftoversRemoved();
        if (leftovers > 0) {
            AtlantisLogger.warn("{} still live when the server last stopped, so it did not stop normally. Players who logged out in them go to the spawn when they log in.", TextUtils.count(leftovers, "temporary runtime level was", "temporary runtime levels were"));
        }

        loaded.pruneRemoved(Duration.ofDays(Math.max(0, Settings.get().getRuntimeLevelsRemovedKeyRetentionDays())));
        store = loaded;
        var transientRoot = RuntimeLevels.transientRoot(server);
        if (Files.exists(transientRoot)) {
            AtlantisLogger.info("Deleting the temporary folders of runtime levels in {}", transientRoot);
            RuntimeLevels.deleteRecursively(transientRoot);
        }

        RuntimeLevels.deleteRecursively(RuntimeLevels.stagingRoot(server));
        LevelFiles.deleteOldStaging(RuntimeLevels.dimensionsRoot(server), location -> RuntimeLevels.isKnownLevel(server, loaded, location));
    }

    /**
     * Checks if a key belongs to a level: a level of the world, of {@code levels.json} or of a data pack, or a runtime
     * level that is stored or was removed. Each key counts if the store could not be read, because the store then does
     * not know its levels.
     *
     * @param server the server, whose levels do not have to be loaded yet
     * @param store the store of the runtime levels
     * @param location the location of the level key
     * @return {@code true} if the key belongs to a level
     */
    private static boolean isKnownLevel(MinecraftServer server, RuntimeLevelStore store, ResourceLocation location) {
        var id = location.toString();
        return store.wasBroken()
                || server.getLevel(ResourceKey.create(Registries.DIMENSION, location)) != null
                || server.registryAccess().registry(Registries.LEVEL_STEM).map(stems -> stems.containsKey(location)).orElse(false)
                || AtlantisLevelStorage.instance().level(id) != null
                || store.definition(id) != null
                || store.isRemoved(id);
    }

    /**
     * Removes the runtime levels that are not persistent before the server saves and closes its levels. Atlantis
     * calls this when the server starts to stop. Players in them are moved out first, so that they are saved at
     * their new position. Persistent levels stay, and the server saves and closes them with its other levels. The moves
     * to the trash that still wait are finished too.
     *
     * @param server the server that stops
     */
    public static void onServerStopping(MinecraftServer server) {
        stopping = true;
        STOPS.incrementAndGet();

        for (var runtime : List.copyOf(LEVELS.values())) {
            try {
                switch (runtime.state()) {
                    case LIVE -> {
                        if (runtime.spec().storage().isTemporary()) {
                            RuntimeLevels.startRemoval(server, runtime, RemoveReason.SHUTDOWN, RemoveOptions.defaults(), new CompletableFuture<>());
                        }
                    }
                    case REMOVING, DRAINING -> RuntimeLevels.finishRemoval(server, runtime);
                    default -> {
                    }
                }
            } catch (RuntimeException e) {
                AtlantisLogger.error("Cannot remove the runtime level " + runtime.key().location() + " while the server stops", e);
            }
        }

        RuntimeLevels.finishTrashMoves();
        RuntimeLevels.completeFinishedRemovals();
    }

    /**
     * Fails the creations, removals and evacuations that could not finish before the server stopped, and forgets the
     * store. Atlantis calls this after the server stopped.
     */
    public static void onServerStopped() {
        for (var operation : List.copyOf(OPERATIONS)) {
            operation.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_STOPPING, "The server stopped"));
        }

        OPERATIONS.clear();
        DEFERRED.clear();

        for (var runtime : List.copyOf(LEVELS.values())) {
            if (runtime.state() == RuntimeLevelState.PREPARING || runtime.state() == RuntimeLevelState.LOADING) {
                RuntimeLevels.closeTemporaryStorage(runtime, true);
            }
        }

        LEVELS.clear();
        MemoryLevels.clear();
        RuntimeDimensionTypes.clear();
        store = null;
    }

    /**
     * Empties the trash of the world, where the folders of removed persistent levels are kept. The files are deleted
     * on a separate thread. The files of another level, which an older version moved to the trash with the level above
     * its key, and folders that Atlantis did not make stay in the trash. While the server stops, nothing is deleted.
     *
     * @return a future with the number of folders that were deleted
     */
    public static CompletableFuture<Integer> purgeTrash() {
        return RuntimeLevels.emptyTrash().thenApply(LevelFiles.Purged::deleted);
    }

    /**
     * Empties the trash, as {@link #purgeTrash()} does, and also tells what stays in it.
     *
     * @return a future with what was deleted and what stays
     */
    static CompletableFuture<LevelFiles.Purged> emptyTrash() {
        var server = ServerUtils.server();
        if (server == null) {
            return CompletableFuture.failedFuture(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_NOT_RUNNING, "No server runs"));
        }

        var root = RuntimeLevels.trashRoot(server);
        var goOn = RuntimeLevels.untilTheStop();
        return CompletableFuture.supplyAsync(() -> LevelFiles.purge(root, goOn), IO);
    }

    /**
     * Creates a check for file work that must end when the server stops. It also ends the work after the next start in
     * the same process, so that work of the last world does not hold up the next one in single player. Call it when the work
     * is requested, not on the file thread, because work that waits there can start after the next start. Work that is
     * requested while the server stops, or after the stop, never runs.
     *
     * @return a check that is {@code true} until the server stops
     */
    static BooleanSupplier untilTheStop() {
        var stops = STOPS.get();
        if (stopping) {
            return () -> false;
        }
        return () -> !stopping && stops == STOPS.get();
    }

    /**
     * Checks if the server stops.
     *
     * @return {@code true} from the stop of the server until the next start
     */
    static boolean isStopping() {
        return stopping;
    }

    /**
     * Moves the files of a removed persistent level to a folder in the trash, whose name has the time and a random
     * part. The files of the levels below its key, and files that Atlantis does not know, stay. A failure is logged,
     * and the files stay where they were.
     *
     * @param server the server
     * @param key the key of the level
     * @param directory the folder of the level
     * @param kept receives the relative paths of what stays in the folder of the level
     * @return the folder in the trash, or {@code null} if nothing was moved
     */
    private static @Nullable Path moveToTrash(MinecraftServer server, ResourceKey<Level> key, Path directory, Consumer<List<String>> kept) {
        if (!Files.exists(directory)) {
            return null;
        }

        try {
            RuntimeLevels.requireInside(RuntimeLevels.dimensionsRoot(server), directory);
        } catch (RuntimeLevelException e) {
            AtlantisLogger.error("The files of the runtime level {} are not moved to the trash: {}", key.location(), e.getMessage());
            return null;
        }

        var name = key.location().getPath() + "-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + UUID.randomUUID().toString().substring(0, 8);
        var target = RuntimeLevels.trashRoot(server).resolve(key.location().getNamespace()).resolve(name);
        try {
            kept.accept(LevelFiles.trash(directory, target));
            AtlantisLogger.info("Moved the files of the runtime level {} to {}", key.location(), target);
            return target;
        } catch (IOException e) {
            AtlantisLogger.error("Cannot move the files of the runtime level " + key.location() + " from " + directory + " to the trash", e);
            return null;
        }
    }

    /**
     * Gets the folder that holds the folders of removed persistent levels.
     *
     * @param server the server
     * @return the folder in the world folder
     */
    static Path trashRoot(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(WORLD_FOLDER).resolve("trash");
    }

    /**
     * Gets the chunk cap of an in-memory level.
     *
     * @param spec the spec of the level
     * @return the cap of the spec, or the default from the settings
     */
    private static int chunkCap(RuntimeLevelSpec spec) {
        return spec.chunkCap() != null ? spec.chunkCap() : Settings.get().getRuntimeLevelsMemoryDefaultChunkCap();
    }

    /**
     * Gets the folder from which commands read archives of levels. Commands only accept a file name in it.
     *
     * @return the folder in the Atlantis config folder
     */
    public static Path archiveFolder() {
        return Mods.modLoader().configDir().resolve(Atlantis.ID).resolve("levels").resolve("archives");
    }

    /**
     * Lists the levels in the dimensions folder of the world that are not loaded, so they can be copied.
     *
     * @param server the server
     * @return the keys of the levels that have a region folder and are not loaded
     */
    public static List<ResourceKey<Level>> copyableLevels(MinecraftServer server) {
        var result = new ArrayList<ResourceKey<Level>>();
        var dimensions = RuntimeLevels.dimensionsRoot(server);
        if (!Files.isDirectory(dimensions)) {
            return result;
        }

        try (var namespaces = Files.list(dimensions)) {
            for (var namespace : namespaces.filter(Files::isDirectory).toList()) {
                try (var paths = Files.walk(namespace, 4)) {
                    for (var region : paths.filter(path -> path.getFileName().toString().equals("region") && Files.isDirectory(path)).toList()) {
                        var path = namespace.relativize(region.getParent()).toString().replace('\\', '/');
                        var location = ResourceLocation.tryBuild(namespace.getFileName().toString(), path);
                        if (location == null || !RuntimeLevels.isValidKey(location)) {
                            continue;
                        }

                        var key = ResourceKey.create(Registries.DIMENSION, location);
                        if (server.getLevel(key) == null && !LEVELS.containsKey(key)) {
                            result.add(key);
                        }
                    }
                }
            }
        } catch (IOException e) {
            AtlantisLogger.error("Cannot list the dimensions folder " + dimensions, e);
        }

        return result;
    }

    /**
     * Gets the dimensions folder of the world, which holds the folders of the levels that are not vanilla.
     *
     * @param server the server
     * @return the folder in the world folder
     */
    static Path dimensionsRoot(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("dimensions");
    }

    /**
     * Gets the folder that holds the staging folders of copies.
     *
     * @param server the server
     * @return the folder in the world folder
     */
    static Path stagingRoot(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(WORLD_FOLDER).resolve("staging");
    }

    /**
     * Gets the folder that holds the temporary folders of runtime levels.
     *
     * @param server the server
     * @return the folder in the world folder
     */
    static Path transientRoot(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(WORLD_FOLDER).resolve("transient");
    }

    /**
     * Deletes a folder and everything in it. Failures are logged.
     *
     * @param root the folder to delete
     */
    @ApiStatus.Internal
    public static void deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return;
        }

        try (var walk = Files.walk(root)) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Cannot delete " + root, e);
        }
    }

    /**
     * Converts an error to a {@link RuntimeLevelException}. A {@link RuntimeLevelException} in the cause chain is
     * returned as it is.
     *
     * @param error the error
     * @param reason the reason to use if the error is not a {@link RuntimeLevelException}
     * @param message the message to use if the error is not a {@link RuntimeLevelException}
     * @return the exception
     */
    private static RuntimeLevelException asException(Throwable error, RuntimeLevelException.Reason reason, String message) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof RuntimeLevelException exception) {
                return exception;
            }
        }
        return new RuntimeLevelException(reason, message + ": " + error, error);
    }

    /**
     * Fires an event. A failing listener is logged and does not stop the operation.
     *
     * @param key the key of the event
     * @param payload the payload
     * @param <P> the type of the payload
     */
    private static <P extends RuntimeLevelEventPayload> void emit(Key<UEvent<P>> key, P payload) {
        try {
            Mods.modLoader().event(key).emit(payload);
        } catch (RuntimeException e) {
            AtlantisLogger.error("A listener of " + key + " failed for " + payload.level().key().location(), e);
        }
    }

    /**
     * Ignores the chunk progress of a runtime level.
     */
    private static final class NoProgress implements ChunkProgressListener {

        /**
         * Does nothing.
         *
         * @param center the center of the spawn area
         */
        @Override
        public void updateSpawnPos(ChunkPos center) {
            // noop
        }

        /**
         * Does nothing.
         *
         * @param chunkPos the position of the chunk
         * @param chunkStatus the new status of the chunk
         */
        @Override
        public void onStatusChange(ChunkPos chunkPos, @Nullable ChunkStatus chunkStatus) {
            // noop
        }

        /**
         * Does nothing.
         */
        @Override
        public void start() {
            // noop
        }

        /**
         * Does nothing.
         */
        @Override
        public void stop() {
            // noop
        }
    }
}

package de.waterdu.atlantis.file;

import com.google.common.collect.Sets;
import com.google.gson.Gson;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.auto.LoadOrder;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.file.datatypes.NamedData;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.file.storage.Storage;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.ConfigEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.Util;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.io.InvalidClassException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Holds one registered configuration type of a mod and the instances of it in memory. It reads and writes them
 * through its {@link Storage}.
 *
 * @param <T> the configuration type
 */
public class Config<T extends Configuration> {

    private final ReentrantLock lock = new ReentrantLock(true);

    private final AtlantisConfig parent;

    private final ClassHolder<T> classes;

    private final Gson gson;
    private final Storage storage;

    private final String owner;
    private final String key;
    private final ConfigurationContainer<T> cc = new ConfigurationContainer<>();

    private final Set<T> dataSet = Sets.newLinkedHashSet();
    private final Map<UUID, T> uuidDataMap = new ConcurrentHashMap<>();
    private final Map<String, T> nameDataMap = new ConcurrentHashMap<>();
    private final Map<String, T> filenameDataMap = new ConcurrentHashMap<>();
    private final Map<UUID, FileName> fileNames = new ConcurrentHashMap<>();
    private final Map<String, T> fileUsers = new ConcurrentHashMap<>();

    private final boolean forceLoad;
    private final boolean aon;

    private final LoadOrder order;

    private final PendingTasks<Collection<T>> scheduledTasks = new PendingTasks<>();

    private final Set<UUID> filesToSave = Sets.newConcurrentHashSet();
    private final Map<UUID, Integer> savesInProgress = new ConcurrentHashMap<>();
    private final Set<CompletableFuture<Boolean>> writesInFlight = ConcurrentHashMap.newKeySet();
    private final Set<Save> scheduledSaves = ConcurrentHashMap.newKeySet();
    private final Set<UUID> pendingEviction = ConcurrentHashMap.newKeySet();
    private final Set<UUID> leaving = ConcurrentHashMap.newKeySet();
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Object> joining = new ConcurrentHashMap<>();

    private final List<Predicate<T>> putListeners = new ArrayList<>();
    private final List<Runnable> afterLoadTasks = new ArrayList<>();

    private final Map<String, String> readFailures = new ConcurrentHashMap<>();
    private volatile boolean retired;
    private volatile CompletableFuture<Boolean> lastRead = CompletableFuture.completedFuture(false);

    /**
     * Creates a config and sets its configuration.
     *
     * @param parent the config registry of the mod
     * @param modId the ID of the mod that owns the config
     * @param key the canonical name of the configuration class
     * @param gson the Gson instance that serializes the configuration
     * @param configuration the default configuration instance
     * @param clazz the configuration class
     * @param storage the storage that reads and writes the configuration
     * @param forceLoad reads player data from storage when the configs of the mod load
     * @param aon writes data files in the AON format instead of JSON
     * @param order the load order relative to the other configs of the mod
     */
    public Config(
            AtlantisConfig parent,
            String modId,
            String key,
            Gson gson,
            T configuration,
            Class<T> clazz,
            Storage storage,
            boolean forceLoad,
            boolean aon,
            LoadOrder order
    ) {
        this.parent = parent;
        this.owner = modId;
        this.gson = gson;
        this.key = key;
        this.cc.set(this, configuration);
        this.classes = new ClassHolder<>(clazz);
        this.forceLoad = forceLoad;
        this.storage = storage;
        this.aon = aon;
        this.order = order;
    }

    /**
     * Initializes the storage of this config.
     *
     * @param path the path of the file or directory, relative to the config directory of the mod
     * @throws SQLException if the database storage fails to connect or to set up its table
     * @throws InvalidClassException if the storage does not support the configuration type
     * @throws NoSuchFieldException if the storage needs a field that the configuration class does not have
     */
    protected void init(String path) throws SQLException, InvalidClassException, NoSuchFieldException {
        this.storage.init(this, this.owner, this.key, path, this.gson, this.cc.get(), this.classes);
    }

    /**
     * @return the container that holds the configuration instance
     */
    public ConfigurationContainer<T> container() {
        return this.cc;
    }

    /**
     * @return the live map of the instances in memory, by UUID
     */
    public Map<UUID, T> uuidDataMap() {
        return this.uuidDataMap;
    }

    /**
     * Gets the instances in memory by file name. A save of an instance, {@link #updateIdentifier} and
     * {@link #byIdentifier} move an instance to its new file name after its identifier changed. If two instances have
     * the same file name, the map holds the instance that used the file first.
     *
     * @return the live map of the instances in memory, by file name
     */
    public Map<String, T> filenameDataMap() {
        return this.filenameDataMap;
    }

    /**
     * @return {@link FileExtensions#AON} if the config uses the AON format, or {@link FileExtensions#JSON} if not
     */
    public String dataFileExtension() {
        return this.aon ? FileExtensions.AON : FileExtensions.JSON;
    }

    /**
     * @return {@code true} if the config uses the AON format
     */
    public boolean isAON() {
        return this.aon;
    }

    /**
     * @return the load order of this config, relative to the other configs of the mod
     */
    public LoadOrder order() {
        return this.order;
    }

    /**
     * @return the live map of the named instances in memory, by name
     */
    public Map<String, T> nameDataMap() {
        return this.nameDataMap;
    }

    /**
     * @return the canonical name of the configuration class
     */
    public String key() {
        return this.key;
    }

    /**
     * @return the config registry of the mod that owns this config
     */
    public AtlantisConfig parent() {
        return this.parent;
    }

    /**
     * @return the ID of the mod that owns this config
     */
    public String owner() {
        return this.owner;
    }

    /**
     * @return the mod ID and the {@link #key()}, separated by {@code :}
     */
    public String name() {
        return this.owner + ":" + this.key;
    }

    /**
     * @return the Gson instance that serializes the configuration
     */
    public Gson gson() {
        return this.gson;
    }

    /**
     * Gets the file name of the instance, with the data file extension of this config.
     *
     * @param data the instance
     * @return the identifier of the instance followed by {@link #dataFileExtension()}
     */
    public String filename(Data data) {
        return data.identifier() + this.dataFileExtension();
    }

    /**
     * @return the storage that reads and writes this config
     */
    public Storage storage() {
        return this.storage;
    }

    /**
     * @return {@code true} if the configuration implements {@link Data}
     */
    public boolean isData() {
        return this.cc.isData();
    }

    /**
     * @return {@code true} if the configuration implements {@link PlayerData}
     */
    public boolean isPlayerData() {
        return this.cc.isPlayerData();
    }

    /**
     * Runs the task now if the configs of the mod are ready. If not, the task runs on {@link Atlantis#THREAD_POOL} when
     * they are ready. A waiting task that throws is logged and does not stop the other waiting tasks.
     *
     * @param task the task to run
     */
    public void runTask(final Runnable task) {
        this.runTask(all -> task.run());
    }

    /**
     * Every listener runs before an instance is put and before {@link ConfigurationContainer#set} replaces the
     * configuration.
     *
     * @param listener returns {@code true} to stop the change. The other listeners still run.
     */
    public void addPutListener(final Predicate<T> listener) {
        this.putListeners.add(listener);
    }

    /**
     * Adds a task that runs each time {@link #read(boolean)} completes.
     *
     * @param task the task to run
     */
    public void addAfterLoadTask(final Runnable task) {
        this.afterLoadTasks.add(task);
    }

    /**
     * @return {@code true} if a put listener stops the change
     */
    public boolean onPut(T data) {
        var result = false;
        for (var putListener : this.putListeners) {
            result |= putListener.test(data);
        }
        return result;
    }

    /**
     * Runs the task now if the configs of the mod are ready. If not, the task runs on {@link Atlantis#THREAD_POOL} when
     * they are ready. A waiting task that throws is logged and does not stop the other waiting tasks.
     *
     * @param task receives a copy of all instances
     */
    public void runTask(final Consumer<Collection<T>> task) {
        this.scheduledTasks.submit(this.parent.ready::get, this::all, task, this.name());
    }

    /**
     * Removes all instances from memory. This does not change storage.
     */
    public void clearAll() {
        this.dataSet.clear();
        this.uuidDataMap.clear();
        this.nameDataMap.clear();
        this.filenameDataMap.clear();
        this.fileNames.clear();
        this.fileUsers.clear();
    }

    /**
     * @return the configuration instance
     */
    public T get() {
        return this.cc.get();
    }

    /**
     * @return the holder of the configuration class and its related classes
     */
    public ClassHolder<T> classes() {
        return this.classes;
    }

    /**
     * Loads player data from storage if it is not in memory.
     *
     * @param uuid can be null
     * @return a future of the instance, or of {@code null} if there is none. If the read fails, the future completes
     *     with an error: a {@link ReadFailureException} if the stored instance cannot be read, or the error of the
     *     storage, such as an {@link java.sql.SQLException}. Do not make new data for the player then, because the
     *     storage refuses to save it over a stored instance that cannot be read.
     */
    public CompletableFuture<T> get(UUID uuid) {
        if (uuid == null) {
            return CompletableFuture.completedFuture(null);
        }

        var data = this.uuidDataMap.get(uuid);
        if (data == null && this.cc.isPlayerData()) {
            return this.readPlayerData(uuid);
        }

        return CompletableFuture.completedFuture(data);
    }

    /**
     * Loads player data from storage if it is not in memory, and blocks until storage returns it.
     *
     * @param uuid can be null
     * @return the instance, or {@code null} if there is none or the read failed. The storage logs a failed read and
     *     refuses to save new data over a stored instance that cannot be read.
     */
    public T now(UUID uuid) {
        if (uuid == null) {
            return null;
        }

        var data = this.uuidDataMap.get(uuid);
        if (data != null || !this.cc.isPlayerData()) {
            return data;
        }

        try {
            return this.readPlayerData(uuid).join();
        } catch (CompletionException e) {
            return null;
        }
    }

    /**
     * Gets a copy of all instances in memory. This waits for the lock of the config.
     *
     * @return a new set of the instances
     */
    public Set<T> all() {
        this.lock.lock();
        var set = new HashSet<>(this.dataSet);
        this.lock.unlock();

        return set;
    }

    /**
     * Checks only the instances in memory.
     */
    public T get(String name) {
        return this.nameDataMap.get(name);
    }

    /**
     * Checks only the instances in memory. Use {@link #get(UUID)} to load player data from storage.
     */
    public T get(Player player) {
        return this.uuidDataMap.get(player.getUUID());
    }

    /**
     * Puts the instance in memory without a type check. A put listener can stop it.
     * For player data, also adds the name to {@link UUIDNameCache}, if the cache knows neither the name nor the player.
     * <p>
     * A database and files save new data only if there is no stored data that this server did not read. While a player
     * joins, new data also does not take the place of the data that the read of the join gave.
     *
     * @param data must implement {@link Data}
     * @param force replaces an instance that has the same UUID. If not set, the existing instance stays.
     */
    public void putUnsafe(T data, boolean force) {
        this.lock.lock();
        try {
            var cast = (Data) data;
            var uuid = AtlantisConfig.copyUUID(cast.uuid());
            var previous = this.uuidDataMap.get(uuid);
            if (previous != null && (!force || !this.canReplace(previous, data, uuid))) {
                return;
            }

            if (!this.onPut(data)) {
                if (previous != null && previous != data) {
                    this.unmap(previous, uuid);
                }

                this.storage.onEnterMemory(uuid, data);
                this.map(data, uuid);
                this.cacheNames(List.of(data));
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Checks if an instance can take the place of the one in memory. Only new data for a player whose join still runs
     * cannot, if the read of the join gave the one in memory. The caller must hold the lock.
     *
     * @param previous the instance in memory
     * @param data the instance to put
     * @param uuid the UUID of both
     * @return {@code true} if the instance can be put
     */
    private boolean canReplace(T previous, T data, UUID uuid) {
        if (previous == data || !this.joining.containsKey(uuid) || this.storage.admits(uuid, data)) {
            return true;
        }

        AtlantisLogger.warn("Did not put new data of {} for the player {}, who joins now, because the stored data was read. The stored data stays, and saves of the new data are refused until code puts it again", this.name(), uuid);
        return false;
    }

    /**
     * Adds the instance to the set and the maps in memory. The caller must hold the lock.
     *
     * @param data the instance to add
     * @param uuid the UUID of the instance
     */
    private void map(T data, UUID uuid) {
        this.dataSet.add(data);
        this.uuidDataMap.put(uuid, data);
        this.mapFile(data);

        if (data instanceof NamedData namedData) {
            this.nameDataMap.put(namedData.name(), data);
        }
    }

    /**
     * Adds the names of player data to {@link UUIDNameCache}, each one only if the cache knows neither the name nor the
     * player, and saves the cache once. Does nothing for other data. Do not call it in {@link #whileLocked} or on the
     * server thread for many instances, because it goes through all names.
     *
     * @param loaded the instances
     */
    @ApiStatus.Internal
    public void cacheNames(Collection<T> loaded) {
        var names = new LinkedHashMap<UUID, String>();
        for (var data : loaded) {
            if (data instanceof PlayerData playerData && !playerData.uuid().equals(Util.NIL_UUID) && !playerData.name().isEmpty()) {
                names.put(playerData.uuid(), playerData.name());
            }
        }

        if (!names.isEmpty()) {
            UUIDNameCache.addIfUnknown(names);
        }
    }

    /**
     * Runs the task while no other thread puts, evicts or queues an instance of this config.
     *
     * @param task the task. It must not wait for another thread.
     * @param <R> the result type
     * @return the result of the task
     */
    @ApiStatus.Internal
    public <R> R whileLocked(Supplier<R> task) {
        this.lock.lock();
        try {
            return task.get();
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Checks if this thread runs in {@link #whileLocked}, or in a put listener. It must not wait for the lock of an
     * instance then, because a delete holds that lock and waits for the lock of this config.
     *
     * @return {@code true} if this thread holds the lock of this config
     */
    @ApiStatus.Internal
    public boolean isLockedByThisThread() {
        return this.lock.isHeldByCurrentThread();
    }

    /**
     * Checks if a reload must keep the instance in memory: its player is online, or a save of it waits or runs. Call it
     * in {@link #whileLocked}.
     *
     * @param uuid the UUID of the instance
     * @return {@code true} if the instance can hold changes that the storage does not have
     */
    @ApiStatus.Internal
    public boolean isInUse(UUID uuid) {
        return this.online.contains(uuid) || this.savesInProgress.containsKey(uuid) || this.filesToSave.contains(uuid);
    }

    /**
     * Checks if the player of player data is online, from {@link #login} to {@link #logout}.
     *
     * @param uuid the UUID of the player
     * @return {@code true} if the player is online
     */
    @ApiStatus.Internal
    public boolean isOnline(UUID uuid) {
        return this.online.contains(uuid);
    }

    /**
     * Exchanges many instances in memory at once, without the put listeners and without {@link #cacheNames}. A save of an
     * old instance that waits is dropped. This does not change storage.
     *
     * @param dropped the UUIDs of the instances to remove
     * @param loaded the instances to put, each in place of the instance with its UUID
     */
    @ApiStatus.Internal
    public void exchange(Collection<UUID> dropped, Collection<T> loaded) {
        this.lock.lock();
        try {
            var replaced = new HashSet<UUID>(dropped);
            loaded.forEach(data -> replaced.add(((Data) data).uuid()));
            this.dataSet.removeIf(data -> replaced.contains(((Data) data).uuid()));
            for (var uuid : dropped) {
                this.unmapLoaded(uuid);
            }

            for (var data : loaded) {
                var uuid = AtlantisConfig.copyUUID(((Data) data).uuid());
                this.unmapLoaded(uuid);
                this.filesToSave.remove(uuid);
                this.map(data, uuid);
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Removes the instance in memory for the UUID from the maps with {@link #unmapKeys}. The caller must hold the lock.
     *
     * @param uuid the UUID of the instance
     */
    private void unmapLoaded(UUID uuid) {
        var data = this.uuidDataMap.get(uuid);
        if (data != null) {
            this.unmapKeys(data, uuid);
        }
    }

    /**
     * Removes the instance from memory, if it is the instance in memory for its UUID. Another instance with the same
     * UUID, for example the instance of a later session, stays. This does not change storage.
     *
     * @param data can be null
     */
    public void evict(T data) {
        this.lock.lock();
        try {
            if (data != null) {
                var uuid = AtlantisConfig.copyUUID(((Data) data).uuid());
                if (this.uuidDataMap.get(uuid) == data) {
                    this.unmap(data, uuid);
                }
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Removes the instance in memory for the UUID, whichever instance it is. This does not change storage.
     *
     * @param uuid can be null
     * @return the removed instance, or {@code null} if no instance was in memory
     */
    public T evict(UUID uuid) {
        this.lock.lock();
        try {
            if (uuid == null) {
                return null;
            }

            var mapped = this.uuidDataMap.get(uuid);
            if (mapped != null) {
                this.unmap(mapped, uuid);
            }

            return mapped;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Removes the instance from every map in memory. Entries that point to another instance stay. The caller must hold
     * the lock.
     *
     * @param data the instance to remove
     * @param uuid the UUID of the instance
     */
    private void unmap(T data, UUID uuid) {
        this.dataSet.removeIf(element -> element == data);
        this.unmapKeys(data, uuid);
    }

    /**
     * Removes the instance from the maps in memory, but not from the set of all instances, and tells the storage. Entries
     * that point to another instance stay. The caller must hold the lock.
     *
     * @param data the instance to remove
     * @param uuid the UUID of the instance
     */
    private void unmapKeys(T data, UUID uuid) {
        this.storage.onLeaveMemory(uuid, data);
        Config.removeIfSame(this.uuidDataMap, uuid, data);
        Config.removeIfSame(this.filenameDataMap, this.filename((Data) data), data);

        var name = this.fileNames.remove(uuid);
        if (name != null) {
            Config.removeIfSame(this.filenameDataMap, name.filename(), data);
            Config.removeIfSame(this.fileUsers, name.path(), data);
        }

        if (data instanceof NamedData namedData) {
            Config.removeIfSame(this.nameDataMap, namedData.name(), data);
        }
    }

    /**
     * Removes the entry only if its value is the given object. {@link Map#remove(Object, Object)} compares with
     * {@code equals}, which is not sufficient when instances are equal by UUID.
     *
     * @param map the map to change
     * @param key the key of the entry
     * @param value the value that the entry must hold
     * @param <K> the key type
     * @param <V> the value type
     */
    private static <K, V> void removeIfSame(Map<K, V> map, K key, V value) {
        map.computeIfPresent(key, (k, current) -> current == value ? null : current);
    }

    /**
     * Removes the data of the player from memory. This does not change storage.
     *
     * @param player can be null
     */
    public void evict(Player player) {
        this.lock.lock();
        try {
            if (player != null) {
                var uuid = AtlantisConfig.copyUUID(player.getUUID());
                var removed = this.uuidDataMap.get(uuid);
                if (removed != null) {
                    this.unmap(removed, uuid);
                    Config.removeIfSame(this.nameDataMap, player.getName().getString(), removed);
                }
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Moves the instance to its new name and file name in memory. {@link NamedData#setNameAndUpdate(String)} calls
     * this.
     *
     * @param oldFilename the value of {@link #filename(Data)} before the change
     */
    public void updateName(T data, String oldName, String oldFilename) {
        this.lock.lock();
        try {
            if (data instanceof NamedData namedData) {
                this.nameDataMap.remove(oldName);
                this.nameDataMap.put(namedData.name(), data);
                Config.removeIfSame(this.filenameDataMap, oldFilename, data);
                if (this.uuidDataMap.get(namedData.uuid()) == data) {
                    this.mapFile(data);
                } else {
                    this.filenameDataMap.put(this.filename(namedData), data);
                }
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Finds the instance in memory whose {@link Data#identifier()} is the identifier. It does not read from storage.
     * It also finds an instance whose identifier changed after it was put or saved. If two instances in different
     * directories have the same identifier, it gives the instance that used the file name first.
     *
     * @param identifier the identifier, which is the file name without the extension
     * @return the instance, or {@code null} if no instance in memory has the identifier or the config is not data
     */
    public @Nullable T byIdentifier(String identifier) {
        var filename = identifier + this.dataFileExtension();
        var mapped = this.filenameDataMap.get(filename);
        if (mapped != null && this.isCurrent(mapped, identifier)) {
            return mapped;
        }

        this.lock.lock();
        try {
            if (mapped != null && this.uuidDataMap.get(((Data) mapped).uuid()) == mapped) {
                this.mapFile(mapped);
            }

            T found = null;
            for (var data : this.dataSet) {
                if (identifier.equals(((Data) data).identifier())) {
                    this.mapFile(data);
                    found = found == null ? data : found;
                }
            }

            var holder = this.filenameDataMap.get(filename);
            return holder != null && this.isCurrent(holder, identifier) ? holder : found;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Moves the instance to its current file name in memory, after its {@link Data#identifier()} or
     * {@link Data#dir()} changed. Each save of the instance calls this, so call it only where the code must find the
     * instance by its new identifier before the save.
     * Two instances with different UUIDs cannot use one file. The instance that used the file first keeps it, and the
     * storage refuses to save the other instance and logs an error until it has a free identifier.
     *
     * @param data the instance
     * @return the other instance that uses the same file, or {@code null} if this instance can use its file
     */
    public @Nullable T updateIdentifier(T data) {
        this.lock.lock();
        try {
            var cast = (Data) data;
            var uuid = AtlantisConfig.copyUUID(cast.uuid());
            if (this.uuidDataMap.get(uuid) == data) {
                this.mapFile(data);
            }

            var path = Config.path(cast, this.filename(cast));
            var user = this.fileUsers.get(path);
            if (user != null && user != data && !this.isFileUser(user, path)) {
                if (this.uuidDataMap.get(((Data) user).uuid()) == user) {
                    this.mapFile(user);
                } else {
                    Config.removeIfSame(this.fileUsers, path, user);
                }

                user = this.fileUsers.get(path);
            }

            if (user == null || user == data || ((Data) user).uuid().equals(uuid)) {
                if (this.uuidDataMap.get(uuid) == data) {
                    this.claimFile(data, this.fileNames.get(uuid));
                }

                return null;
            }

            return user;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Records the current file of the instance, and moves it away from its old file. The caller must hold the lock,
     * and the instance must be the instance in memory for its UUID.
     *
     * @param data the instance
     */
    private void mapFile(T data) {
        var cast = (Data) data;
        var uuid = AtlantisConfig.copyUUID(cast.uuid());
        var filename = this.filename(cast);
        var current = new FileName(filename, Config.path(cast, filename));
        var previous = this.fileNames.put(uuid, current);
        if (previous != null && !previous.equals(current)) {
            Config.removeIfSame(this.filenameDataMap, previous.filename(), data);
            Config.removeIfSame(this.fileUsers, previous.path(), data);
        }

        if (!this.claimFile(data, current) && !current.equals(previous)) {
            var user = (Data) this.fileUsers.get(current.path());
            AtlantisLogger.error(
                    "The instance of {} with UUID {} has the identifier '{}', which the instance with UUID {} already has. Only the instance with UUID {} is saved to file {}. Give each instance its own identifier!",
                    this.name(), cast.uuid(), cast.identifier(), user.uuid(), user.uuid(), current.path()
            );
        }
    }

    /**
     * Makes the instance the user of its file and the holder of its file name, unless another instance in memory
     * with another UUID already uses the file. The caller must hold the lock.
     *
     * @param data the instance
     * @param name the current file of the instance, or {@code null} if it is not recorded
     * @return {@code true} if the instance uses its file
     */
    private boolean claimFile(T data, @Nullable FileName name) {
        if (name == null) {
            return false;
        }

        var user = this.fileUsers.get(name.path());
        if (user != null && user != data && this.isFileUser(user, name.path()) && !((Data) user).uuid().equals(((Data) data).uuid())) {
            return false;
        }

        this.fileUsers.put(name.path(), data);

        var holder = this.filenameDataMap.get(name.filename());
        if (holder == null || holder == data || !this.isCurrent(holder, ((Data) holder).identifier()) || !this.filename((Data) holder).equals(name.filename())) {
            this.filenameDataMap.put(name.filename(), data);
        }

        return true;
    }

    /**
     * Checks that the instance is in memory and still has the identifier.
     *
     * @param data the instance
     * @param identifier the identifier
     * @return {@code true} if the instance is the instance in memory for its UUID and has the identifier
     */
    private boolean isCurrent(T data, String identifier) {
        var cast = (Data) data;
        return identifier.equals(cast.identifier()) && this.uuidDataMap.get(cast.uuid()) == data;
    }

    /**
     * Checks that the instance is in memory and that its current file is the path.
     *
     * @param data the instance
     * @param path the path from {@link #path(Data, String)}
     * @return {@code true} if the instance still uses the file
     */
    private boolean isFileUser(T data, String path) {
        var cast = (Data) data;
        return this.uuidDataMap.get(cast.uuid()) == data && path.equals(Config.path(cast, this.filename(cast)));
    }

    /**
     * Gets the path of the file of an instance, relative to the data directory.
     *
     * @param data the instance
     * @param filename the file name of the instance
     * @return the file name, after the directory of the instance and {@code /} if it has one
     */
    private static String path(Data data, String filename) {
        var dir = data.dir();
        return dir.isEmpty() ? filename : dir + "/" + filename;
    }

    /**
     * Puts the instance in memory, unless an instance with the same UUID is already there. A put listener can stop
     * it.
     *
     * @param data the instance to put. Its class must be exactly the data class.
     * @return the instance that is in memory after the call, which is the existing instance if there is one, or
     *     {@code data} if it was put or could not be put
     */
    public T putIfAbsent(T data) {
        this.lock.lock();
        try {
            var existing = this.uuidDataMap.get(((Data) data).uuid());
            if (existing != null) {
                return existing;
            }

            this.put(data);
            return data;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Puts the instance in memory and replaces an instance that has the same UUID. A put listener can stop it, and new data
     * for a player who joins does not replace the stored data (see {@link #putUnsafe}).
     *
     * @return {@code false} if the class of the instance is not exactly the data class
     */
    public boolean put(T data) {
        if (data.getClass().equals(this.classes.dataClass())) {
            this.putUnsafe(data, true);
            return true;
        }
        return false;
    }

    /**
     * Deletes the instance from storage, then fires {@link UEvent#DELETE_CONFIG} and removes it from memory.
     *
     * @param uuid the UUID of the instance
     * @return a future of the deleted instance
     */
    public CompletableFuture<T> remove(UUID uuid) {
        return this.finishDelete(this.storage.deleteFromUUID(this, uuid));
    }

    /**
     * Deletes the data of the player from storage, then fires {@link UEvent#DELETE_CONFIG} and removes it from memory.
     *
     * @param player the player
     * @return a future of the deleted instance
     */
    public CompletableFuture<T> remove(Player player) {
        return this.finishDelete(this.storage.deleteFromPlayer(this, player));
    }

    /**
     * Deletes the named instance from storage, then fires {@link UEvent#DELETE_CONFIG} and removes it from memory.
     *
     * @param name the name of the instance
     * @return a future of the deleted instance
     */
    public CompletableFuture<T> remove(String name) {
        return this.finishDelete(this.storage.deleteFromName(this, name));
    }

    /**
     * Fires {@link UEvent#DELETE_CONFIG} and removes the instance from memory when a delete ends. {@link #awaitWrites()} waits
     * for the delete, so that the instance is not there again after a stop of the server, but not for the listeners.
     *
     * @param delete the delete
     * @return a future of the deleted instance
     */
    private CompletableFuture<T> finishDelete(CompletableFuture<T> delete) {
        var finished = delete.whenComplete((data, err) -> {
            Mods.modLoader().event(UEvent.DELETE_CONFIG).emit(new ConfigEventPayload.Delete(this, data));
            this.evict(data);
        });
        this.track(delete.thenApply(data -> true));
        return finished;
    }

    /**
     * Reads from storage. A stored {@code null} replaces the current configuration.
     *
     * @return a future of {@code false} if the storage did not read a value
     */
    public CompletableFuture<Boolean> read() {
        return this.read(false);
    }

    /**
     * Reads from storage. For data types, the storage reads all instances again and replaces those in memory, so unsaved
     * changes in memory can be lost. A database and files replace them only after all stored instances were read, and keep
     * the instances of online players and those with a save that waits or runs.
     *
     * @param skipNulls keeps the current configuration if the stored value is {@code null}
     * @return a future of {@code false} if the storage did not read a value, or if a file failed to read (see
     *     {@link #readFailures()})
     */
    public CompletableFuture<Boolean> read(boolean skipNulls) {
        var stored = this.storage.read(this, skipNulls);
        this.lastRead = stored;

        return stored.whenComplete((data, err) -> {
            this.afterLoadTasks.forEach(Runnable::run);
            Mods.modLoader().event(UEvent.READ_CONFIG).emit(new ConfigEventPayload.Read(this, this.cc.get()));
            ConfigurationHolder.invalidateOf(this.classes.getConfigurationClass());
        });
    }

    /**
     * Gets the newest full read of this config alone, without the tasks and listeners that run after it.
     *
     * @return a future as {@link #read(boolean)} gives it, or a completed future before the first read
     */
    public CompletableFuture<Boolean> lastRead() {
        return this.lastRead;
    }

    /**
     * Gets the stored instances of this config that failed to read, for example because a person edited a file by
     * hand and made a syntax error. It holds the failures of the last full read and of each later read of one
     * instance, such as the read of player data at login. The storage keeps such an instance as it is, and does not
     * write over it until a read of it is successful or a person removes it, unless the instance in memory continues it:
     * then the next save replaces it. A full read that had a failure completes
     * with {@code false}, and a read of one instance completes with a {@link ReadFailureException}. {@code Flatfile}
     * and {@code Database} storages record failures.
     *
     * @return where each instance is stored, mapped to the error message: a file path relative to the config
     *     directory of the owner, {@code <table>/<uuid>} for a database row, or {@code <table>} for a full read of a
     *     table whose query failed. The map is a copy, and it is empty if
     *     every instance was read.
     */
    public Map<String, String> readFailures() {
        return Map.copyOf(this.readFailures);
    }

    /**
     * @return {@code true} if a stored instance of this config failed to read
     * @see #readFailures()
     */
    public boolean hasReadFailures() {
        return !this.readFailures.isEmpty();
    }

    /**
     * Records a stored instance that failed to read. Only storages call this method.
     *
     * @param path where the instance is stored, as {@link #readFailures()} names it
     * @param message the error message
     */
    @ApiStatus.Internal
    public void recordReadFailure(String path, String message) {
        this.readFailures.put(path, message == null ? "unknown error" : message);
    }

    /**
     * Removes the recorded failure of one stored instance, after it reads again or a person removed it. Only storages
     * call this method.
     *
     * @param path where the instance is stored, as {@link #readFailures()} names it
     */
    @ApiStatus.Internal
    public void clearReadFailure(String path) {
        this.readFailures.remove(path);
    }

    /**
     * Removes the recorded read failures. Storages call this method at the start of a full read.
     */
    @ApiStatus.Internal
    public void clearReadFailures() {
        this.readFailures.clear();
    }

    /**
     * Reads the player data from storage, then fires {@link UEvent#READ_CONFIG}.
     *
     * @param uuid the UUID of the player
     * @return a future of the instance
     */
    public CompletableFuture<T> readPlayerData(UUID uuid) {
        return this.storage.readFromUUID(this, uuid).whenComplete((data, err) -> Mods.modLoader().event(UEvent.READ_CONFIG).emit(new ConfigEventPayload.Read(this, data)));
    }

    /**
     * Reads the data of the player from storage, then fires {@link UEvent#READ_CONFIG}.
     *
     * @param player the player
     * @return a future of the instance
     */
    public CompletableFuture<T> readPlayerData(Player player) {
        return this.storage.readFromPlayer(this, player).whenComplete((data, err) -> Mods.modLoader().event(UEvent.READ_CONFIG).emit(new ConfigEventPayload.Read(this, data)));
    }

    /**
     * Reads the named instance from storage, then fires {@link UEvent#READ_CONFIG}. Do not call this on the server
     * thread for data in files: if no file has the name, the storage reads every file of the config, on the calling
     * thread.
     *
     * @param name the name of the instance
     * @return a future of the instance
     */
    public CompletableFuture<T> readNamedData(String name) {
        return this.storage.readFromName(this, name).whenComplete((data, err) -> Mods.modLoader().event(UEvent.READ_CONFIG).emit(new ConfigEventPayload.Read(this, data)));
    }

    /**
     * Writes the whole config after a read, so that the storage gets new fields and defaults. Does nothing for a
     * storage whose {@link Storage#writeAfterRead()} is {@code false}. A file whose bytes would not change is not
     * written, and a file that failed to read is never written.
     *
     * @return a future of the result of the write, or of {@code true} if nothing was written
     */
    public CompletableFuture<Boolean> writeAfterRead() {
        if (!this.storage.writeAfterRead()) {
            return CompletableFuture.completedFuture(true);
        }
        return this.write();
    }

    /**
     * Writes the whole config to storage, then fires {@link UEvent#WRITE_CONFIG}.
     *
     * @return a future of the result of the storage write
     */
    public CompletableFuture<Boolean> write() {
        return this.write(null);
    }

    /**
     * {@link #write(Configuration, boolean)} without {@code immediate}. Player data waits for {@link #asyncSave()}.
     */
    public CompletableFuture<Boolean> write(T specific) {
        return this.write(specific, false);
    }

    /**
     * @param specific the instance to write. If {@code null}, writes the whole config.
     * @param immediate writes player data now. If not set, player data waits for {@link #asyncSave()} or for logout.
     * @return a future of {@code false} if the class of {@code specific} is not the configuration class
     */
    public CompletableFuture<Boolean> write(T specific, boolean immediate) {
        if (specific == null) {
            return this.track(this.storage.write(this)).whenComplete((b, err) -> Mods.modLoader().event(UEvent.WRITE_CONFIG).emit(new ConfigEventPayload.Write(this, this.cc.get())));
        } else if (specific.getClass().equals(this.classes.getConfigurationClass())) {
            if (this.isData()) {
                this.updateIdentifier(specific);
            }

            if (this.isPlayerData()) {
                if (!immediate) {
                    this.queue(specific);
                    return CompletableFuture.completedFuture(true);
                }

                var save = this.beginSave(specific.uuid());
                this.performSave(specific, save);
                return save.done().whenComplete((b, err) -> Mods.modLoader().event(UEvent.WRITE_CONFIG).emit(new ConfigEventPayload.Write(this, specific)));
            }

            try {
                return this.track(this.storage.writeSpecific(this, specific)).whenComplete((b, err) -> Mods.modLoader().event(UEvent.WRITE_CONFIG).emit(new ConfigEventPayload.Write(this, specific)));
            } catch (InterruptedException ignored) {}
        }
        return CompletableFuture.completedFuture(false);
    }

    /**
     * Queues player data for {@link #asyncSave()}. If no instance is in memory for its UUID, for example because it
     * was evicted while other code still held it, the instance is put back in memory, so that the queued save can find
     * it.
     *
     * @param data the instance to queue
     */
    private void queue(T data) {
        this.lock.lock();
        try {
            var uuid = ((Data) data).uuid();
            if (!this.uuidDataMap.containsKey(uuid)) {
                this.putUnsafe(data, false);
            }

            this.filesToSave.add(uuid);
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Records a write or a delete until it ends, so that {@link #awaitWrites()} waits for it.
     *
     * @param write the write
     * @return the same write
     */
    private CompletableFuture<Boolean> track(CompletableFuture<Boolean> write) {
        if (write.isDone()) {
            return write;
        }

        var done = new CompletableFuture<Boolean>();
        this.writesInFlight.add(done);
        write.whenComplete((success, err) -> {
            this.writesInFlight.remove(done);
            done.complete(Boolean.TRUE.equals(success) && err == null);
        });

        return write;
    }

    /**
     * Registers a save of player data before it runs, so that the data cannot be evicted while the save waits or
     * runs. When the save ends, a failed save is queued again, and the data is evicted if its eviction is pending and
     * nothing else waits to save it.
     *
     * @param uuid the UUID of the instance
     * @return the save
     */
    private Save beginSave(UUID uuid) {
        var save = new Save(uuid, new CompletableFuture<>(), new CompletableFuture<>());
        this.savesInProgress.merge(uuid, 1, Integer::sum);
        this.writesInFlight.add(save.done());
        save.write().whenComplete((success, err) -> {
            var saved = Boolean.TRUE.equals(success) && err == null;
            if (!saved) {
                this.filesToSave.add(uuid);
            }

            this.savesInProgress.computeIfPresent(uuid, (key, count) -> count <= 1 ? null : count - 1);
            this.writesInFlight.remove(save.done());
            this.tryEvict(uuid);
            save.done().complete(saved);
        });

        return save;
    }

    /**
     * Registers a save for each queued instance and takes the instances from the queue. Each save is registered before
     * its instance leaves the queue, under the lock, so a login or an eviction never sees the unsaved data as saved.
     *
     * @param scheduled {@code true} if the saves run later, so that {@link #flushNow()} can run them earlier. After
     *     {@link #retire()}, no save starts later, because the storage can be released.
     * @return the saves
     */
    private List<Save> beginQueuedSaves(boolean scheduled) {
        this.lock.lock();
        try {
            if (scheduled && this.retired) {
                return List.of();
            }

            var saves = new ArrayList<Save>();
            for (var uuid : Set.copyOf(this.filesToSave)) {
                var save = this.beginSave(uuid);
                saves.add(save);
                if (scheduled) {
                    this.scheduledSaves.add(save);
                }

                this.filesToSave.remove(uuid);
            }

            return saves;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Runs a scheduled save, unless {@link #flushNow()} already ran it. The snapshot and its place in the write order
     * are taken when the save runs, so a save that ran twice could write old data over newer data.
     *
     * @param save the save
     */
    private void performScheduled(Save save) {
        if (this.scheduledSaves.remove(save)) {
            this.performSave(this.uuidDataMap.get(save.uuid()), save);
        }
    }

    /**
     * Writes the instance and completes the save from {@link #beginSave(UUID)} with the result. An error completes it
     * with {@code false}.
     *
     * @param data the instance to write, or {@code null} if it is no longer in memory
     * @param save the save from {@link #beginSave(UUID)}
     */
    private void performSave(T data, Save save) {
        var write = save.write();
        if (data == null) {
            write.complete(true);
            return;
        }

        try {
            this.storage.writeSpecific(this, data).whenComplete((result, err) -> write.complete(Boolean.TRUE.equals(result) && err == null));
        } catch (Throwable e) {
            AtlantisLogger.error("Failed to save instance of {} with UUID {}: {}", this.name(), ((Data) data).uuid(), e.toString());
            write.complete(false);
        }
    }

    /**
     * Evicts the player data if its eviction is pending, it is not queued for a save and no save of it waits or runs.
     *
     * @param uuid the UUID of the instance
     */
    private void tryEvict(UUID uuid) {
        this.lock.lock();
        try {
            if (this.pendingEviction.contains(uuid) && !this.filesToSave.contains(uuid) && !this.savesInProgress.containsKey(uuid)) {
                this.pendingEviction.remove(uuid);
                this.evict(uuid);
                this.storage.forget(uuid);
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Prepares the player data of a player that joins. A pending eviction of the data is cancelled. If the eviction
     * setting applies, the data in memory is evicted so that it is read from storage again, but only if it is not
     * queued for a save and no save of it waits or runs. Data that hides stored data and thus can never be saved is dropped
     * (see {@link Storage#coversStoredData}).
     *
     * @param player the player that joins
     */
    public void login(Player player) {
        var uuid = player.getUUID();
        this.lock.lock();
        try {
            this.online.add(uuid);
            this.pendingEviction.remove(uuid);
            this.leaving.remove(uuid);

            if (this.uuidDataMap.containsKey(uuid) && this.storage.coversStoredData(uuid)) {
                AtlantisLogger.warn("Dropped the new data of {} that was made for the player {} without a read. The stored data is used again", this.name(), uuid);
                this.filesToSave.remove(uuid);
                this.evict(uuid);
            }

            if (this.evicts() && !this.filesToSave.contains(uuid) && !this.savesInProgress.containsKey(uuid)) {
                this.evict(uuid);
            }

            if (!this.uuidDataMap.containsKey(uuid)) {
                this.storage.forget(uuid);
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Gets the player data for a login, after {@link #login}. If the data in memory is new data that code made without a
     * read, it reads the storage first, and stored data replaces the new data.
     *
     * @param uuid the UUID of the player that joins
     * @return a future of the instance, or of {@code null} if there is none. It completes with the error of a failed read
     *     only if no data is in memory.
     */
    @ApiStatus.Internal
    public CompletableFuture<T> getAtLogin(UUID uuid) {
        if (!this.uuidDataMap.containsKey(uuid) || !this.storage.isUnread(uuid)) {
            return this.get(uuid);
        }

        return this.readPlayerData(uuid).handle((read, err) -> {
            var data = read == null ? this.uuidDataMap.get(uuid) : read;
            if (data == null && err != null) {
                throw err instanceof CompletionException wrapped ? wrapped : new CompletionException(err);
            }

            return data;
        });
    }

    /**
     * Marks that the read of a login runs. Until {@link #endJoin}, new data that code puts for the player does not replace
     * the data that the read gave.
     *
     * @param uuid the UUID of the player that joins
     * @return the join, for {@link #endJoin}
     */
    @ApiStatus.Internal
    public Object beginJoin(UUID uuid) {
        var join = new Object();
        this.joining.put(uuid, join);
        return join;
    }

    /**
     * Ends {@link #beginJoin}, unless the player joined again since then.
     *
     * @param uuid the UUID of the player that joined
     * @param join the join from {@link #beginJoin}
     */
    @ApiStatus.Internal
    public void endJoin(UUID uuid, Object join) {
        this.joining.remove(uuid, join);
    }

    /**
     * Runs the logout callback for the player data in memory, before other code gets to know the logout. The next
     * {@link #logout(ServerPlayer)} of the player does not run it again.
     *
     * @param player the player that leaves
     */
    void beginLogout(ServerPlayer player) {
        var uuid = player.getUUID();
        this.leaving.add(uuid);

        var data = this.uuidDataMap.get(uuid);
        if (data != null) {
            this.classes().invokeLogoutCallback(this, (PlayerData) data, player);
        }
    }

    /**
     * Runs the logout callback for the player data in memory, unless {@link #beginLogout} ran it, then writes the data. If
     * the eviction setting applies, the data is evicted after the write, unless it is queued for a save again or the
     * player joins first.
     *
     * @param player the player that leaves
     * @return the future of the write, which completes with {@code true} if there was no data to write
     */
    public CompletableFuture<Boolean> logout(ServerPlayer player) {
        var uuid = player.getUUID();
        var begun = this.leaving.remove(uuid);
        var data = this.uuidDataMap.get(uuid);
        if (data == null) {
            this.online.remove(uuid);
            return CompletableFuture.completedFuture(true);
        }

        if (!begun) {
            this.classes().invokeLogoutCallback(this, (PlayerData) data, player);
        }

        var save = this.beginLogoutSave(uuid);
        this.performSave(this.uuidDataMap.get(uuid), save);
        save.done().thenAccept(success -> {
            if (!success) {
                AtlantisLogger.error("Failed to save instance of {} with UUID {} at logout. It stays in memory and waits for the next save.", this.name(), uuid);
            }
        });

        return save.done();
    }

    /**
     * Registers the save of a player that leaves and ends the online state in one step, so that a reload never sees the
     * data as free before it is saved.
     *
     * @param uuid the UUID of the player
     * @return the save
     */
    private Save beginLogoutSave(UUID uuid) {
        this.lock.lock();
        try {
            var save = this.beginSave(uuid);
            if (this.evicts()) {
                this.pendingEviction.add(uuid);
            }

            this.filesToSave.remove(uuid);
            this.online.remove(uuid);
            return save;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * @return {@code true} if the eviction setting removes the player data of this config from memory
     */
    private boolean evicts() {
        return Settings.get().getPlayerDataEvictionAlgorithm().passes(this);
    }

    /**
     * @return {@code true} if player data reads from storage when the configs of the mod load
     */
    public boolean shouldForceLoad() {
        return this.forceLoad;
    }

    /**
     * Removes the UUID from the player data that waits for {@link #asyncSave()}. This does not write the data.
     *
     * @return {@code true} if the UUID was waiting
     */
    public boolean markSaved(UUID uuid) {
        return this.filesToSave.remove(uuid);
    }

    /**
     * Releases the resources of the storage, for example the database connection pool.
     */
    protected void destruct() {
        this.storage.destruct(this);
    }

    /**
     * Writes the queued player data now, without a delay between writes and without a hand-off to the server thread.
     * This includes the saves that {@link #asyncSave()} scheduled and that did not run yet: they run now, and not again
     * at their time. It also starts the writes that the storage delayed, with {@link Storage#startDelayedWrites()}.
     * Each instance is serialized on the calling thread, and the storage writes it on its own threads. Use it when the
     * server thread waits for the result, for example while an addon is torn down. Data whose write fails is queued
     * again.
     *
     * @return a future that completes after every write ends, with {@code true} if every write was successful
     */
    public CompletableFuture<Boolean> flushNow() {
        this.storage.startDelayedWrites();
        var saves = this.beginQueuedSaves(false);
        for (var save : this.scheduledSaves) {
            if (this.scheduledSaves.remove(save)) {
                saves.add(save);
            }
        }

        for (var save : saves) {
            this.performSave(this.uuidDataMap.get(save.uuid()), save);
        }

        return Config.allSaved(saves);
    }

    /**
     * Gets a future of the results of the saves.
     *
     * @param saves the saves
     * @return a future that completes after every save ends, with {@code true} if every save was successful
     */
    private static CompletableFuture<Boolean> allSaved(List<Save> saves) {
        return CompletableFuture.allOf(saves.stream().map(Save::done).toArray(CompletableFuture[]::new))
                .thenApply(done -> saves.stream().allMatch(save -> save.done().join()));
    }

    /**
     * Queues the player data in memory of the UUIDs for a save, also when nothing changed it. A teardown calls it for
     * the online players, because a logout also writes data that nothing saved.
     *
     * @param uuids the UUIDs of the players
     */
    void queueLoaded(Collection<UUID> uuids) {
        this.lock.lock();
        try {
            for (var uuid : uuids) {
                if (this.uuidDataMap.containsKey(uuid)) {
                    this.filesToSave.add(uuid);
                }
            }
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * Ends the use of this config, when its addon is torn down: writes the queued data with {@link #flushNow()}. From
     * now on, no save waits for the server thread, which waits for the writes, and no login completes.
     *
     * @return a future that completes after every write of this config ends, with {@code true} if every queued save and
     *     every write that still ran was successful
     */
    CompletableFuture<Boolean> retire() {
        this.lock.lock();
        try {
            this.retired = true;
        } finally {
            this.lock.unlock();
        }

        var flushed = this.flushNow();
        return flushed.thenCombine(this.awaitWrites(), (queued, running) -> queued && running);
    }

    /**
     * @return {@code true} after the addon of this config was torn down. A new config can have its class then.
     */
    @ApiStatus.Internal
    public boolean isRetired() {
        return this.retired;
    }

    /**
     * Gets a future of the writes of this config that wait or run now, for example the writes at logout and a write of
     * the whole config.
     *
     * @return a future that completes after these writes end, with {@code true} if every write was successful
     */
    public CompletableFuture<Boolean> awaitWrites() {
        var writes = List.copyOf(this.writesInFlight);
        return CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new))
                .thenApply(done -> writes.stream().allMatch(CompletableFuture::join));
    }

    /**
     * Gets the UUIDs of the player data that waits for a save, for example after a failed write.
     *
     * @return a copy of the queued UUIDs
     */
    public Set<UUID> queuedSaves() {
        return Set.copyOf(this.filesToSave);
    }

    /**
     * Writes the player data that {@link #write(Configuration, boolean)} queued.
     * Each write starts {@link Settings#getDataSaveDelay()} milliseconds after the previous one, except while the
     * server stops. While the server runs, each instance is serialized on the server thread, so that it cannot change
     * during the serialization. Data whose write fails is queued again. While the server stops, this is
     * {@link #flushNow()}. After {@link #retire()}, it does nothing.
     *
     * @return a future that completes after every write ends, with {@code true} if every write was successful
     */
    public CompletableFuture<Boolean> asyncSave() {
        if (Storage.SHUTTING_DOWN.get() && !this.retired) {
            return this.flushNow();
        }

        var spacing = Settings.get().getDataSaveDelay();
        var delay = spacing * 2;
        var saves = this.beginQueuedSaves(true);
        for (var save : saves) {
            Atlantis.THREAD_POOL.schedule(() -> {
                var server = ServerUtils.server();
                if (server != null && !server.isStopped() && !Storage.SHUTTING_DOWN.get()) {
                    server.execute(() -> this.performScheduled(save));
                } else {
                    this.performScheduled(save);
                }
            }, delay);

            delay += spacing;
        }

        return Config.allSaved(saves);
    }

    /**
     * One save of player data.
     *
     * @param uuid the UUID of the instance
     * @param write completes with the result of the storage write
     * @param done completes with the same result after the config handled it: a failed save is queued again, and
     *     evicted data is out of memory
     */
    private record Save(UUID uuid, CompletableFuture<Boolean> write, CompletableFuture<Boolean> done) {}

    /**
     * The file of an instance, as {@link #mapFile} recorded it.
     *
     * @param filename the file name, from {@link #filename(Data)}
     * @param path the file name after the directory of the instance
     */
    private record FileName(String filename, String path) {}
}

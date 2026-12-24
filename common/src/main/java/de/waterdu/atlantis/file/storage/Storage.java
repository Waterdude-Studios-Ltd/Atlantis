package de.waterdu.atlantis.file.storage;

import com.google.gson.Gson;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.ClassHolder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ReadFailureException;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.InvalidClassException;
import java.lang.reflect.InvocationTargetException;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reads, writes and deletes the instances of a {@link Config} in a backend, such as files, a database or Redis.
 */
public interface Storage {

    AtomicBoolean SERVER_STARTED = new AtomicBoolean(false);

    /**
     * Is {@code true} while the server stops and saves. Storages read and write while it is set, even though the
     * server no longer runs.
     */
    AtomicBoolean SHUTTING_DOWN = new AtomicBoolean(false);

    /**
     * Prepares the storage for a configuration. The config calls this once, before it reads or writes.
     *
     * @param config the config that uses this storage
     * @param modId the ID of the mod that owns the config
     * @param key the key of the config
     * @param path the path of the file or directory of the config, relative to the directory of the mod
     * @param gson the Gson instance of the config
     * @param configuration the default configuration instance
     * @param classes the classes of the config
     * @param <T> the configuration type
     * @throws InvalidClassException if the storage does not support the configuration type
     * @throws NoSuchFieldException if the configuration type does not have a field that the storage needs
     * @throws SQLException if the storage cannot connect to its database
     */
    <T extends Configuration> void init(Config<T> config, String modId, String key, String path, Gson gson, T configuration, ClassHolder<T> classes) throws InvalidClassException, NoSuchFieldException, SQLException;

    /**
     * Releases the resources of the storage, such as connections.
     *
     * @param config the config that uses this storage
     * @param <T> the configuration type
     */
    <T extends Configuration> void destruct(Config<T> config);

    /**
     * Writes all instances of the config that are in memory.
     *
     * @param config the config to write
     * @param <T> the configuration type
     * @return a future of {@code true} if the write was successful
     */
    <T extends Configuration> CompletableFuture<Boolean> write(Config<T> config);

    /**
     * Starts the writes that this storage delayed to spread its load, and that still wait. Atlantis calls it when it
     * waits for the writes: when the server stops, and when an addon is torn down. The default does nothing, for
     * storages that start each write at once.
     */
    default void startDelayedWrites() {}

    /**
     * Writes one data instance of the config.
     *
     * @param config the config of the data
     * @param data the data instance to write
     * @param <T> the configuration type
     * @return a future of {@code true} if the write was successful
     * @throws InterruptedException if the thread is interrupted while the storage writes
     */
    <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) throws InterruptedException;

    /**
     * @param skipNulls keeps the current configuration if the stored value is {@code null}
     * @return a future of {@code false} if the storage did not read a value
     */
    <T extends Configuration> CompletableFuture<Boolean> read(Config<T> config, boolean skipNulls);

    /**
     * Reads all data instances of the config and puts them in memory.
     *
     * @param config the config to read
     * @param dir the directory to read from. Storages that do not use files ignore it.
     * @param names the file names of the instances that were in memory before the read
     * @param <T> the configuration type
     * @return a future of {@code true} if the read was successful
     */
    <T extends Configuration> CompletableFuture<Boolean> readAll(Config<T> config, File dir, Set<String> names);

    /**
     * Also puts the instance in memory.
     *
     * @return a future of the instance, or of {@code null} if there is none
     */
    <T extends Configuration> CompletableFuture<T> readFromUUID(Config<T> config, UUID uuid);

    /**
     * Reads the named data instance with the given name and puts it in memory.
     *
     * @param config the config of the data
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a future of the instance, or of {@code null} if there is none
     */
    <T extends Configuration> CompletableFuture<T> readFromName(Config<T> config, String name);

    /**
     * Deletes the data instance from memory and from the storage.
     *
     * @param config the config of the data
     * @param data the data instance to delete
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    <T extends Configuration> CompletableFuture<T> delete(Config<T> config, T data);

    /**
     * Deletes the data instance with the given UUID from memory and from the storage.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    <T extends Configuration> CompletableFuture<T> deleteFromUUID(Config<T> config, UUID uuid);

    /**
     * Deletes the named data instance with the given name from memory and from the storage.
     *
     * @param config the config of the data
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    <T extends Configuration> CompletableFuture<T> deleteFromName(Config<T> config, String name);

    /**
     * Reads the data instance of the player with {@link #readFromUUID}.
     *
     * @param config the config of the data
     * @param player the player whose UUID identifies the instance
     * @param <T> the configuration type
     * @return a future of the instance, or of {@code null} if there is none
     */
    default <T extends Configuration> CompletableFuture<T> readFromPlayer(Config<T> config, Player player) {
        return this.readFromUUID(config, player.getUUID());
    }

    /**
     * Deletes the data instance of the player with {@link #deleteFromUUID}.
     *
     * @param config the config of the data
     * @param player the player whose UUID identifies the instance
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    default <T extends Configuration> CompletableFuture<T> deleteFromPlayer(Config<T> config, Player player) {
        return this.deleteFromUUID(config, player.getUUID());
    }

    /**
     * Gets the player data of the joining player, or creates and saves new data if there is none. If other code put new
     * data for the player in the meantime, it keeps that data only if there is no stored data. Then it runs the login
     * callback of the config. With {@link Config#login(Player)}, a pending eviction of the data is cancelled, and the
     * eviction setting can first remove the data from memory if it has no unsaved changes.
     * <p>
     * The read can complete on another thread (database and Redis storages read on a pool thread). The data is put in
     * memory and the login callback runs on the server thread, for every storage: at once if the read completes there,
     * else in a later task of the server. If the player disconnected before the read completed, nothing more runs.
     *
     * @param config the config of the player data
     * @param player the player that joins
     * @param <T> the configuration type
     */
    default <T extends Configuration> void onPlayerJoin(Config<T> config, ServerPlayer player) {
        Storage.join(config, player, true);
    }

    /**
     * Gets or makes the data of a player who is online while an addon is set up again and whose login is not replayed: as
     * {@link #onPlayerJoin}, but without the login callback. A storage that overrides {@link #onPlayerJoin} must override
     * this method too.
     *
     * @param config the config of the player data
     * @param player the player
     * @param <T> the configuration type
     */
    default <T extends Configuration> void onPlayerPresent(Config<T> config, ServerPlayer player) {
        Storage.join(config, player, false);
    }

    /**
     * Checks if the data in memory was made in place of stored data that could not be read. Such data cannot be saved, and
     * {@link Config#login} drops it, so that the stored data is read again. The default is {@code false}.
     *
     * @param uuid the UUID of the instance
     * @return {@code true} if there is stored data that the instance in memory hides
     */
    default boolean coversStoredData(UUID uuid) {
        return false;
    }

    /**
     * Checks if the data in memory is new data for which nothing read the storage yet. A login reads then, and stored data
     * replaces the new data. The default is {@code false}.
     *
     * @param uuid the UUID of the instance
     * @return {@code true} if it is not known if there is stored data
     */
    @ApiStatus.Internal
    default boolean isUnread(UUID uuid) {
        return false;
    }

    /**
     * Checks if data that code puts while the player joins can take the place of the instance in memory. A storage that
     * reads on another thread refuses new data in the place of data that the read of the join gave. The default is
     * {@code true}.
     *
     * @param uuid the UUID of the instance
     * @param data the data that code puts
     * @return {@code false} if the instance in memory must stay
     */
    @ApiStatus.Internal
    default boolean admits(UUID uuid, Configuration data) {
        return true;
    }

    /**
     * Tells the storage that an instance comes into memory. The config calls it under its lock. The default does nothing.
     *
     * @param uuid the UUID of the instance
     * @param data the instance
     */
    @ApiStatus.Internal
    default void onEnterMemory(UUID uuid, Configuration data) {}

    /**
     * Tells the storage that an instance leaves the memory. Code can still hold it and save it later. The config calls it
     * under its lock. The default does nothing.
     *
     * @param uuid the UUID of the instance
     * @param data the instance
     */
    @ApiStatus.Internal
    default void onLeaveMemory(UUID uuid, Configuration data) {}

    /**
     * Tells the storage that the data of a player is not in memory after a logout or at a login, so that new data for the
     * player does not replace the stored data until the storage is read again. The default does nothing.
     *
     * @param uuid the UUID of the player
     */
    @ApiStatus.Internal
    default void forget(UUID uuid) {}

    /**
     * Prepares the data of the player in memory, reads or makes it, and continues on the server thread.
     *
     * @param config the config of the player data
     * @param player the player
     * @param login runs the login callback of the config
     * @param <T> the configuration type
     */
    private static <T extends Configuration> void join(Config<T> config, ServerPlayer player, boolean login) {
        var clazz = config.classes().<T>playerDataClass();
        if (clazz == null) {
            return;
        }

        config.login(player);

        var read = config.getAtLogin(player.getUUID());
        var join = config.beginJoin(player.getUUID());
        read.whenComplete((data, err) -> Storage.onServerThread(() -> {
            config.endJoin(player.getUUID(), join);
            if (err != null) {
                Storage.failJoin(config, player, err);
                return;
            }

            Storage.finishJoin(config, player, data, login);
        }));
    }

    /**
     * Logs that the data of a joining player could not be read. The player gets no new data, so that no default data
     * replaces the stored data at the next save. A {@link ReadFailureException} gets one line without a stack trace,
     * because the storage already logged the file or row and its error.
     *
     * @param config the config of the player data
     * @param player the player that joins
     * @param error the error of the read
     */
    private static void failJoin(Config<?> config, ServerPlayer player, Throwable error) {
        var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        var message = "Could not read the data of " + config.name() + " for the player " + player.getUUID() + ". The player has none of this data until the next login.";
        if (cause instanceof ReadFailureException) {
            AtlantisLogger.error(message);
            return;
        }

        AtlantisLogger.error(message, cause);
    }

    /**
     * Runs the task on the server thread: at once on the server thread or when no server runs, else as a task of the
     * server.
     *
     * @param task the task
     */
    private static void onServerThread(Runnable task) {
        var server = ServerUtils.server();
        if (server == null || server.isSameThread()) {
            task.run();
        } else {
            server.execute(task);
        }
    }

    /**
     * Runs the login callback for the data of the joining player, or creates, keeps and saves new data if the player
     * has none. Does nothing if the player disconnected, or if the addon of the config was torn down during the read.
     *
     * @param config the config of the player data
     * @param player the player that joins
     * @param data the data that the read gave, or {@code null} if there is none
     * @param login runs the login callback
     * @param <T> the configuration type
     */
    @SuppressWarnings("unchecked")
    private static <T extends Configuration> void finishJoin(Config<T> config, ServerPlayer player, @Nullable T data, boolean login) {
        if (player.hasDisconnected()) {
            AtlantisLogger.debug("The player {} left before the data of {} was read, so its login callback does not run", player.getUUID(), config.name());
            return;
        }

        if (config.isRetired()) {
            return;
        }

        if (data != null) {
            if (login) {
                config.classes().invokeLoginCallback(config, (PlayerData) data, player);
            }

            return;
        }

        var constructor = config.classes().playerDataConstructor();
        if (constructor == null) {
            return;
        }

        try {
            var created = (T) constructor.newInstance(player);
            var kept = (PlayerData) config.putIfAbsent(created);
            if (login) {
                config.classes().invokeLoginCallback(config, kept, player);
            }

            kept.save();
        } catch (InvocationTargetException e) {
            AtlantisLogger.error("The ServerPlayer constructor of data " + config.name() + " failed", e.getCause());
        } catch (InstantiationException | IllegalAccessException e) {
            AtlantisLogger.warn("No valid ServerPlayer constructor for data {}", config.name());
        }
    }

    /**
     * Runs the logout callback of the config for the data of the leaving player and writes the data, with
     * {@link Config#logout(ServerPlayer)}. After the write, the eviction setting can remove the data from memory,
     * unless it is queued for a save again, a save of it waits or runs, or the player joins first. After a failed
     * write, the data stays in memory and waits for the next asynchronous save.
     *
     * @param config the config of the player data
     * @param player the player that leaves
     * @param <T> the configuration type
     */
    default <T extends Configuration> void onPlayerLeave(Config<T> config, ServerPlayer player) {
        if (config.classes().playerDataClass() != null) {
            config.logout(player);
        }
    }

    /**
     * Checks if a config writes its storage after the read at a server start, so that the files get new fields and
     * defaults. A storage that writes after a read writes only what changed: {@code Flatfile} does not write a file
     * that already holds the same bytes. A storage that shares its data with other servers returns {@code false},
     * because the write would replace their data with this server's copy.
     *
     * @return {@code true} if configs write after a read
     */
    default boolean writeAfterRead() {
        return true;
    }

    /**
     * Checks if the storage can read back an instance that was evicted from memory. The eviction setting does not
     * evict player data from storages that cannot.
     *
     * @return {@code true} if a read after an eviction gives back the stored instance
     */
    default boolean canReadBack() {
        return true;
    }

    /**
     * Storages skip reads and writes while this is {@code false}. A server that was told to stop is still alive: it ends its
     * tick and runs its queued tasks before the stop hook, and what they save must not be lost.
     *
     * @return {@code true} before the server starts, while it runs and while it saves during a stop. {@code false}
     *     after it stops.
     */
    default boolean isServerAlive() {
        boolean alive = ServerUtils.fromServer(server -> !server.isStopped(), false);
        var started = SERVER_STARTED.get();
        if (alive && !started) {
            SERVER_STARTED.set(true);
        }
        return alive || !started || SHUTTING_DOWN.get();
    }
}

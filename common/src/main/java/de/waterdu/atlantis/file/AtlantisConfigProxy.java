package de.waterdu.atlantis.file;

import com.google.gson.GsonBuilder;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Placeholder;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.Util;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Gives access to the configs of a mod by configuration class. {@link Atlantis#CONFIG} is the instance for Atlantis.
 */
public final class AtlantisConfigProxy {

    private static final Map<String, Impl> IMPLEMENTATIONS = new ConcurrentHashMap<>();

    private AtlantisConfigProxy() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the proxy of the mod, and creates it if it does not exist.
     *
     * @param modId the mod ID
     * @return the proxy of the mod
     */
    public static Impl of(String modId) {
        return AtlantisConfigProxy.IMPLEMENTATIONS.computeIfAbsent(modId, Impl::new);
    }

    /**
     * Reads, writes and changes the configs of one mod. It looks up the config registry of the mod on each call, so
     * it keeps working after a Tine reload replaces the registry.
     *
     * @param modId the mod ID
     */
    public record Impl(String modId) {

        /**
         * Gets the current config registry of the mod.
         *
         * @return the config registry of the mod
         */
        public AtlantisConfig internal() {
            return AtlantisConfig.of(this.modId);
        }

        /**
         * @param clazz the configuration class
         * @return the canonical name of the class
         */
        private String canonicalName(Class<?> clazz) {
            return clazz.getCanonicalName();
        }
        
        /**
         * @return the config. Throws {@link NullPointerException} if the class is not registered for this mod.
         */
        public <T extends Configuration> Config<T> config(Class<T> clazz) {
            return this.internal().config(this.canonicalName(clazz));
        }

        /**
         * Adds type adapters to the Gson of the mod.
         * Configs that are already registered keep their old Gson. Call this before the configs of the mod register.
         */
        public void registerTypeAdapters(Consumer<GsonBuilder> consumer) {
            this.internal().registerTypeAdapters(consumer);
        }

        /**
         * @param listener returns {@code true} to stop the change. The other listeners still run.
         */
        @SuppressWarnings("unchecked")
        public <T extends Configuration> void addPutListener(Class<? extends T> clazz, final Predicate<T> listener) {
            ((Config<T>) this.config(clazz)).addPutListener(listener);
        }

        /**
         * Checks only the instances in memory.
         */
        public <T extends Configuration> boolean contains(Class<? extends T> clazz, UUID uuid) {
            return this.config(clazz).uuidDataMap().containsKey(uuid);
        }

        /**
         * Checks only the instances in memory.
         */
        public <T extends Configuration> boolean contains(Class<? extends T> clazz, String name) {
            return this.config(clazz).nameDataMap().containsKey(name);
        }

        /**
         * Checks if the instance is in memory.
         *
         * @param clazz the data class
         * @param data the instance to find
         * @param <T> the data type
         * @return {@code true} if the config holds an equal instance
         */
        public <T extends Configuration> boolean contains(Class<? extends T> clazz, T data) {
            return this.config(clazz).all().contains(data);
        }

        /**
         * If the configs of the mod are not ready, reads from storage and blocks. See {@link #immediate(Class)}.
         */
        public <T extends Configuration> T get(Class<? extends T> clazz) {
            if (!this.internal().ready.get()) {
                return this.immediate(clazz);
            }
            return this.config(clazz).get();
        }

        /**
         * Reads from storage and blocks until the read completes. If storage has no value, writes the defaults.
         *
         * @return the configuration, or {@code null} if the read fails with an exception
         */
        @SuppressWarnings("unchecked")
        public <T extends Configuration> T immediate(Class<? extends T> clazz) {
            var config = (Config<T>) this.config(clazz);
            try {
                var result = config.read(true).get();
                if (!result) {
                    config.writeAfterRead();
                }

                config.remapLang();
                return config.get();
            } catch (ExecutionException | InterruptedException e) {
                AtlantisLogger.error("Failed immediate read of {}: {}", config.name(), e.getMessage());
                return null;
            }
        }

        /**
         * Reads a configuration before the configs of Atlantis register. If they are not ready, registers the class and
         * the found configs of Atlantis, reads the class with {@link #immediate(Class)} and applies the defaults. Then
         * marks Atlantis as not ready again, so that the configs register as usual later. If they are ready, only
         * calls {@link #immediate(Class)}.
         *
         * @param clazz the configuration class
         * @param annotation the config annotation on the class
         * @param applyDefaults changes the configuration after the read. It does not run if the configs are ready.
         * @param <T> the configuration type
         * @return the configuration, or {@code null} if the read fails
         */
        @ApiStatus.Internal
        public <T extends Configuration> T forcedImmediate(Class<? extends T> clazz, Class<? extends Annotation> annotation, Consumer<T> applyDefaults) {
            if (this.internal().ready.get()) {
                return this.immediate(clazz);
            }

            AtlantisConfigFinder.tryRegister(clazz.getAnnotation(annotation), clazz);
            AtlantisConfigFinder.init(false);
            var config = this.immediate(clazz);
            applyDefaults.accept(config);
            AtlantisConfig.markUnready(Atlantis.ID);

            return config;
        }

        /**
         * @return {@code orElse} if the configs of the mod are not ready or the configuration is {@code null}
         */
        public <T extends Configuration> T orElse(Class<? extends T> clazz, T orElse) {
            if (this.internal() == null || !this.internal().ready.get()) {
                return orElse;
            }

            var result = this.config(clazz).get();
            return result == null ? orElse : result;
        }

        /**
         * Gets the configuration of the class of {@code orElse}.
         *
         * @param orElse the value to return if the configs of the mod are not ready or the configuration is
         *     {@code null}
         * @param <T> the configuration type
         * @return the configuration, or {@code orElse}
         */
        @SuppressWarnings("unchecked")
        public <T extends Configuration> T orElse(T orElse) {
            return (T) this.orElse(orElse.getClass(), orElse);
        }

        /**
         * @param clazz the data class
         * @param <T> the data type
         * @return a copy of all instances in memory
         */
        public <T extends Configuration> Collection<T> all(Class<? extends T> clazz) {
            return this.internal().<T>config(this.canonicalName(clazz)).all();
        }

        /**
         * Checks only the instances in memory.
         *
         * @param clazz the data class
         * @param <T> the data type
         * @return {@code true} if the config holds no instances
         */
        public <T extends Configuration> boolean isEmpty(Class<T> clazz) {
            return this.all(clazz).isEmpty();
        }

        /**
         * Runs the task now if the configs of the mod are ready. If not, the task runs on {@link Atlantis#THREAD_POOL}
         * when they are ready.
         */
        public void enqueue(final Runnable task) {
            this.internal().enqueue(task);
        }

        /**
         * Runs the task now if the configs of the mod are ready. If not, the task runs on {@link Atlantis#THREAD_POOL}
         * when they are ready.
         *
         * @param task receives a copy of all instances
         */
        public <T extends Configuration> void enqueue(Class<T> clazz, Consumer<Collection<T>> task) {
            this.config(clazz).runTask(task);
        }

        /**
         * Replaces an instance that has the same UUID.
         * Does nothing if the class of the instance is not exactly the data class of the config.
         */
        public <T extends Configuration> void put(Class<? extends T> clazz, T instance) {
            this.internal().config(this.canonicalName(clazz)).put(instance);
        }

        /**
         * Puts the instance in the config of its own class. Replaces an instance that has the same UUID.
         *
         * @param instance the instance to put
         * @param <T> the data type
         */
        public <T extends Configuration> void put(T instance) {
            this.put(instance.getClass(), instance);
        }

        /**
         * @param key the Java field name in the i18n class, not the name in the file. Case does not matter.
         * @return the shared message. An empty message if the config is not an i18n file.
         */
        public <T extends Configuration> Message message(Class<T> clazz, String key) {
            var config = this.config(clazz);
            if (config.isLang()) {
                return config.message(key);
            }
            return Message.empty();
        }

        /**
         * Gives a text of an i18n class with its placeholders filled:
         *
         * <pre>{@code
         * // lang text: "%player% is not online!"
         * CONFIG.format(Messages.class, "playerNotOnline", Placeholders.PLAYER.with(name));
         * }</pre>
         *
         * @param key the Java field name in the i18n class, not the name in the file. Case does not matter.
         * @param values the value of each placeholder, such as {@code %player%}, made with
         *     {@link Placeholder#with(Object)}
         * @return empty text if the config is not an i18n file
         * @see TextUtils#format(Text, Placeholder.Value...)
         */
        public <T extends Configuration> Text format(Class<T> clazz, String key, Placeholder.Value... values) {
            var config = this.config(clazz);
            if (config.isLang()) {
                return config.format(key, values);
            }
            return Text.empty();
        }

        /**
         * Same as {@link #format(Class, String, Placeholder.Value...)}, with the {@code prefixPositive} message in
         * front.
         */
        public <T extends Configuration> Text formatPositive(Class<T> clazz, String key, Placeholder.Value... values) {
            var config = this.config(clazz);
            if (config.isLang()) {
                return config.format("prefixPositive").append(config.format(key, values));
            }
            return Text.empty();
        }

        /**
         * Same as {@link #format(Class, String, Placeholder.Value...)}, with the {@code prefixNeutral} message in
         * front.
         */
        public <T extends Configuration> Text formatNeutral(Class<T> clazz, String key, Placeholder.Value... values) {
            var config = this.config(clazz);
            if (config.isLang()) {
                return config.format("prefixNeutral").append(config.format(key, values));
            }
            return Text.empty();
        }

        /**
         * Same as {@link #format(Class, String, Placeholder.Value...)}, with the {@code prefixNegative} message in
         * front.
         */
        public <T extends Configuration> Text formatNegative(Class<T> clazz, String key, Placeholder.Value... values) {
            var config = this.config(clazz);
            if (config.isLang()) {
                return config.format("prefixNegative").append(config.format(key, values));
            }
            return Text.empty();
        }

        /**
         * Loads player data from storage if it is not in memory.
         *
         * @return a future of the instance, or of {@code null} if there is none
         */
        public <T extends Configuration> CompletableFuture<T> get(Class<T> clazz, UUID uuid) {
            return this.config(clazz).get(uuid);
        }

        /**
         * Gets the data in memory for the UUID, without a read from storage. The player data of an online player is
         * always in memory, so use this method where the code needs the data of an online player now, in place of
         * {@code get(clazz, uuid).getNow(null)}.
         *
         * @param clazz the data class
         * @param uuid the UUID of the instance, for player data the UUID of the player
         * @param <T> the data type
         * @return the instance, or {@code null} if it is not in memory
         */
        public <T extends Configuration> @Nullable T loadedData(Class<T> clazz, UUID uuid) {
            return this.config(clazz).uuidDataMap().get(uuid);
        }

        /**
         * Gets the player data of the player in memory, without a read from storage. See
         * {@link #loadedData(Class, UUID)}.
         *
         * @param clazz the player data class
         * @param player the player
         * @param <T> the player data type
         * @return the instance, or {@code null} if it is not in memory
         */
        public <T extends Configuration> @Nullable T loadedData(Class<T> clazz, Player player) {
            return this.loadedData(clazz, player.getUUID());
        }

        /**
         * Finds the data in memory whose {@link Data#identifier()} is the identifier, without a read from storage.
         * Use it for data that has an ID that admins choose, for example {@code byIdentifier(Gym.class, "rock")}. It
         * also finds an instance whose identifier changed since its last save. See {@link Config#byIdentifier}.
         *
         * @param clazz the data class
         * @param identifier the identifier, which is the file name without the extension
         * @param <T> the data type
         * @return the instance, or {@code null} if no instance in memory has the identifier
         */
        public <T extends Configuration> @Nullable T byIdentifier(Class<T> clazz, String identifier) {
            return this.config(clazz).byIdentifier(identifier);
        }

        /**
         * Loads player data from storage if it is not in memory, and blocks until storage returns it.
         *
         * @return the instance, or {@code null} if there is none
         */
        public <T extends Configuration> T now(Class<T> clazz, UUID uuid) {
            return this.config(clazz).now(uuid);
        }

        /**
         * Loads player data from storage if it is not in memory. If there is none, puts and saves the instance from
         * {@code orElse}. If another instance was put in the meantime, it gives that instance instead.
         *
         * @param clazz the player data class
         * @param uuid the UUID of the player
         * @param orElse supplies a new instance
         * @param <T> the player data type
         * @return a future of the existing or the new instance
         */
        public <T extends Configuration> CompletableFuture<T> getForOrPut(Class<T> clazz, UUID uuid, Supplier<T> orElse) {
            var config = this.config(clazz);
            return config.get(AtlantisConfig.copyUUID(uuid)).thenApply(instance -> {
                if (instance == null) {
                    var created = orElse.get();
                    instance = config.putIfAbsent(created);
                    if (instance == created) {
                        instance.save();
                    }
                }
                return instance;
            });
        }

        /**
         * Removes the player data of the player with {@link #remove(Class, UUID)}.
         *
         * @param clazz the player data class
         * @param player the player
         * @param <T> the player data type
         * @return the future that {@link Config#remove(UUID)} returns
         */
        public <T extends Configuration> CompletableFuture<T> remove(Class<T> clazz, PlayerReference player) {
            return this.remove(clazz, player.uuid());
        }

        /**
         * Removes the player data of the player with {@link #remove(Class, UUID)}.
         *
         * @param clazz the player data class
         * @param player the player
         * @param <T> the player data type
         * @return the future that {@link Config#remove(UUID)} returns
         */
        public <T extends Configuration> CompletableFuture<T> remove(Class<T> clazz, ServerPlayer player) {
            return this.remove(clazz, player.getUUID());
        }

        /**
         * Removes the player data with {@link Config#remove(UUID)}.
         *
         * @param clazz the player data class
         * @param uuid the UUID of the player
         * @param <T> the player data type
         * @return the future that {@link Config#remove(UUID)} returns
         */
        public <T extends Configuration> CompletableFuture<T> remove(Class<T> clazz, UUID uuid) {
            return this.config(clazz).remove(AtlantisConfig.copyUUID(uuid));
        }

        /**
         * Removes the named data with {@link Config#remove(String)}.
         *
         * @param clazz the named data class
         * @param name the name of the instance
         * @param <T> the named data type
         * @return the future that {@link Config#remove(String)} returns
         */
        public <T extends Configuration> CompletableFuture<T> remove(Class<T> clazz, String name) {
            return this.config(clazz).remove(name);
        }

        /**
         * For player data, gets the UUID from {@link UUIDNameCache} and loads the data from storage if necessary. An
         * unknown name gives {@code null} without a storage lookup. For other data, checks only the instances in
         * memory.
         */
        public <T extends Configuration> CompletableFuture<T> get(Class<T> clazz, String name) {
            var config = this.config(clazz);
            if (config.isPlayerData()) {
                var uuid = UUIDNameCache.get(name);
                return uuid.equals(Util.NIL_UUID) ? CompletableFuture.completedFuture(null) : config.get(uuid);
            } else {
                return CompletableFuture.completedFuture(config.nameDataMap().get(name));
            }
        }

        /**
         * Same as {@link #get(Class, String)}, but blocks until storage returns the player data.
         */
        public <T extends Configuration> T now(Class<T> clazz, String name) {
            var config = this.config(clazz);
            if (config.isPlayerData()) {
                var uuid = UUIDNameCache.get(name);
                return uuid.equals(Util.NIL_UUID) ? null : config.now(uuid);
            } else {
                return config.nameDataMap().get(name);
            }
        }

        /**
         * Loads the player data from storage if it is not in memory.
         *
         * @param clazz the player data class
         * @param player the player
         * @param <T> the player data type
         * @return a future of the instance, or of {@code null} if there is none
         */
        public <T extends Configuration> CompletableFuture<T> get(Class<T> clazz, PlayerReference player) {
            return this.config(clazz).get(player.uuid());
        }

        /**
         * Loads the player data from storage if it is not in memory, and blocks until storage returns it.
         *
         * @param clazz the player data class
         * @param player the player
         * @param <T> the player data type
         * @return the instance, or {@code null} if there is none
         */
        public <T extends Configuration> T now(Class<T> clazz, PlayerReference player) {
            return this.now(clazz, player.uuid());
        }

        /**
         * Loads the player data from storage if it is not in memory.
         *
         * @param clazz the player data class
         * @param player the player
         * @param <T> the player data type
         * @return a future of the instance, or of {@code null} if there is none
         */
        public <T extends Configuration> CompletableFuture<T> get(Class<T> clazz, ServerPlayer player) {
            return this.config(clazz).get(player.getUUID());
        }

        /**
         * Loads the player data from storage if it is not in memory, and blocks until storage returns it.
         *
         * @param clazz the player data class
         * @param player the player
         * @param <T> the player data type
         * @return the instance, or {@code null} if there is none
         */
        public <T extends Configuration> T now(Class<T> clazz, ServerPlayer player) {
            return this.now(clazz, player.getUUID());
        }

        /**
         * Gets the newest load of the configs of the mod: the reads at server start or the newest
         * {@link #reload(Class[])}. Use it to run code once the data is in memory, in place of a loading flag of your
         * own.
         *
         * @return a future that completes on the server thread when every read is done, with {@code true} if every
         *     read was successful, or {@code false} if a read threw or a file failed to read
         *     (see {@link Config#readFailures()})
         * @see AtlantisConfig#loaded(String)
         */
        public CompletableFuture<Boolean> loaded() {
            return AtlantisConfig.loaded(this.modId);
        }

        /**
         * @return {@code true} before the first load of the configs of the mod starts, and while a load is in
         *     progress. Then instances of data can be missing for a moment.
         */
        public boolean isLoading() {
            return AtlantisConfig.isLoading(this.modId);
        }

        /**
         * Reads configs of the mod again from storage, as one load. Unsaved changes in memory can be lost.
         *
         * @param classes the configuration classes to read. With none, reads every config of the mod except player
         *     data that is not force loaded.
         * @return a future that completes on the server thread after the reads, with {@code true} if every read was
         *     successful
         * @see AtlantisConfig#reload(String, Collection)
         */
        @SafeVarargs
        public final CompletableFuture<Boolean> reload(Class<? extends Configuration>... classes) {
            return AtlantisConfig.reload(this.modId, List.of(classes));
        }

        /**
         * @return the files of all configs of the mod that failed to read in the last full read, relative to the config
         *     directory of the mod, mapped to the error message
         * @see Config#readFailures()
         */
        public Map<String, String> readFailures() {
            return AtlantisConfig.readFailures(this.modId);
        }

        /**
         * Starts a read from storage. Returns before the read completes.
         */
        public  <T extends Configuration> void load(Class<T> clazz) {
            this.internal().config(this.canonicalName(clazz)).read();
        }

        /**
         * Writes the whole config. The data is serialized on the calling thread, and the storage writes it on
         * {@link Atlantis#THREAD_POOL}.
         *
         * @param clazz the configuration class
         * @param <T> the configuration type
         */
        public  <T extends Configuration> void save(final Class<T> clazz) {
            this.internal().config(this.canonicalName(clazz)).write();
        }

        /**
         * Writes the instance without {@code immediate}. Player data waits for the async autosave or for the player to
         * log out.
         *
         * @param data the instance to write
         * @param <T> the configuration type
         */
        public <T extends Configuration> void save(final T data) {
            this.save(data, false);
        }

        /**
         * Writes the instance. It is serialized on the calling thread, and the storage writes it on
         * {@link Atlantis#THREAD_POOL}. Other data always writes now.
         *
         * @param immediate writes player data now. If not set, player data waits for the async autosave or for the
         *     player to log out.
         */
        public <T extends Configuration> void save(final T data, final boolean immediate) {
            this.internal().config(this.canonicalName(data.getClass())).write(data, immediate);
        }

        /**
         * Starts to read each config of the mod that matches the type.
         *
         * @param type selects the configs to read
         */
        public void loadAll(DataType type) {
            this.forEachConfig(type, Config::read);
        }

        /**
         * Writes each config of the mod that matches the type. The data is serialized on the calling thread, and the
         * storages write it on {@link Atlantis#THREAD_POOL}.
         *
         * @param type selects the configs to write
         */
        public void saveAll(final DataType type) {
            this.forEachConfig(type, Config::write);
        }

        /**
         * Runs the action for each config of the mod that matches the type.
         *
         * @param type selects the configs
         * @param consumer the action to run for each config
         */
        private void forEachConfig(DataType type, Consumer<Config<?>> consumer) {
            var configuration = type == DataType.ALL || type == DataType.CONFIGURATION;
            var data = type == DataType.ALL || type == DataType.ALL_DATA || type == DataType.DATA;
            var playerData = type == DataType.ALL || type == DataType.ALL_DATA || type == DataType.PLAYER_DATA;
            for (var config : this.internal().configs.values()) {
                if (
                        (!(config.get() instanceof Data) && configuration) ||
                        (!(config.get() instanceof PlayerData) && config.get() instanceof Data && data) ||
                        (config.get() instanceof PlayerData && playerData)
                ) {
                    consumer.accept(config);
                }
            }
        }
    }
}

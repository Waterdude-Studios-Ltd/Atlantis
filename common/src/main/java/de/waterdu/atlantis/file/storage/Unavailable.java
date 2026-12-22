package de.waterdu.atlantis.file.storage;

import com.google.gson.Gson;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.ClassHolder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.datatypes.Configuration;

import java.io.File;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The storage of a config whose storage could not be made, for example because the config that chooses the storage
 * failed to read, or the database that it chooses cannot be reached. It refuses every read and every write, so that no
 * other storage gets the data by mistake and no default data replaces the stored data. The data of the config is not
 * available until the cause is fixed and the config registers again: at a restart, or at a reinit of the addon.
 */
public final class Unavailable implements Storage {

    private final String reason;

    /**
     * Creates the storage.
     *
     * @param reason why the storage could not be made, for the log
     */
    public Unavailable(String reason) {
        this.reason = reason;
    }

    /**
     * Gets why the storage could not be made.
     *
     * @return the reason
     */
    public String reason() {
        return this.reason;
    }

    /**
     * Logs that the data of the config is not available, and why, and records it as a read failure of the config.
     *
     * @param config the config that uses this storage
     * @param modId the ID of the mod that owns the config
     * @param key the key of the config
     * @param path the path of the config
     * @param gson the Gson instance of the config
     * @param configuration the default configuration instance
     * @param classes the classes of the config
     * @param <T> the configuration type
     */
    @Override
    public <T extends Configuration> void init(
            Config<T> config,
            String modId,
            String key,
            String path,
            Gson gson,
            T configuration,
            ClassHolder<T> classes
    ) {
        config.recordReadFailure(path, this.reason);
        AtlantisLogger.error("The data of {} is not available, because {}. Atlantis does not read or write it until the cause is fixed and the server restarts or the addon is reinitialized.", config.name(), this.reason);
    }

    /**
     * Does nothing, because this storage holds no resources.
     *
     * @param config the config that uses this storage
     * @param <T> the configuration type
     */
    @Override
    public <T extends Configuration> void destruct(Config<T> config) {}

    /**
     * Refuses the write.
     *
     * @param config the config to write
     * @param <T> the configuration type
     * @return a completed future of {@code false}
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> write(Config<T> config) {
        return this.refuseWrite(config);
    }

    /**
     * Refuses the write.
     *
     * @param config the config of the instance
     * @param data the instance to write
     * @param <T> the configuration type
     * @return a completed future of {@code false}
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
        return this.refuseWrite(config);
    }

    /**
     * Reads nothing.
     *
     * @param config the config to read
     * @param skipNulls not used
     * @param <T> the configuration type
     * @return a completed future of {@code false}
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> read(Config<T> config, boolean skipNulls) {
        return CompletableFuture.completedFuture(false);
    }

    /**
     * Reads nothing.
     *
     * @param config the config to read
     * @param dir not used
     * @param names not used
     * @param <T> the configuration type
     * @return a completed future of {@code false}
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> readAll(Config<T> config, File dir, Set<String> names) {
        return CompletableFuture.completedFuture(false);
    }

    /**
     * Refuses the read, so that no new data takes the place of the stored data.
     *
     * @param config the config to read
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a failed future
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> readFromUUID(Config<T> config, UUID uuid) {
        return this.refuse(config);
    }

    /**
     * Refuses the read, so that no new data takes the place of the stored data.
     *
     * @param config the config to read
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a failed future
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> readFromName(Config<T> config, String name) {
        return this.refuse(config);
    }

    /**
     * Refuses the delete.
     *
     * @param config the config of the instance
     * @param data the instance
     * @param <T> the configuration type
     * @return a failed future
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> delete(Config<T> config, T data) {
        return this.refuse(config);
    }

    /**
     * Refuses the delete.
     *
     * @param config the config of the instance
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a failed future
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> deleteFromUUID(Config<T> config, UUID uuid) {
        return this.refuse(config);
    }

    /**
     * Refuses the delete.
     *
     * @param config the config of the instance
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a failed future
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> deleteFromName(Config<T> config, String name) {
        return this.refuse(config);
    }

    /**
     * Gives {@code false}, because a config writes nothing after a read of this storage.
     *
     * @return {@code false}
     */
    @Override
    public boolean writeAfterRead() {
        return false;
    }

    /**
     * Gives {@code false}, because this storage cannot read an instance back.
     *
     * @return {@code false}
     */
    @Override
    public boolean canReadBack() {
        return false;
    }

    /**
     * Logs the refused write.
     *
     * @param config the config
     * @param <T> the configuration type
     * @return a completed future of {@code false}
     */
    private <T extends Configuration> CompletableFuture<Boolean> refuseWrite(Config<T> config) {
        AtlantisLogger.error("Did not save {}, because its data is not available: {}", config.name(), this.reason);
        return CompletableFuture.completedFuture(false);
    }

    /**
     * Gives a future that failed with the reason.
     *
     * @param config the config
     * @param <T> the type of the future
     * @return a failed future
     */
    private <T> CompletableFuture<T> refuse(Config<?> config) {
        return CompletableFuture.failedFuture(new IllegalStateException("The data of " + config.name() + " is not available, because " + this.reason));
    }
}

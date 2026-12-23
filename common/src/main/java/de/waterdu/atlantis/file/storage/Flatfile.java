package de.waterdu.atlantis.file.storage;

import com.google.gson.Gson;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AonCommenter;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.ClassHolder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.FileExtensions;
import de.waterdu.atlantis.file.ReadFailureException;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.file.datatypes.NamedData;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import org.apache.commons.io.IOUtils;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;

/**
 * Stores a configuration in one file, or data in one file per instance inside a directory.
 */
public class Flatfile implements Storage {

    private static final String BACKUP_EXT = ".backup";
    private static final String TEMP_EXT = ".temp";
    private static final Map<String, ReentrantLock> FILE_LOCKS = new ConcurrentHashMap<>();
    private static final StorageTasks.Sequencer SEQUENCER = new StorageTasks.Sequencer();

    private File file;
    private File jsonFile = null;
    private volatile Boolean subdirectories = null;
    private final StorageTasks.Sequencer instances = new StorageTasks.Sequencer();
    private final Map<UUID, File> lastFiles = new ConcurrentHashMap<>();
    private Config<? extends Configuration> config;
    private final Set<String> deletedFiles = ConcurrentHashMap.newKeySet();
    private final Set<String> failedFiles = ConcurrentHashMap.newKeySet();
    private final Set<Runnable> delayedWrites = ConcurrentHashMap.newKeySet();
    private final RowStates states = new RowStates();
    private final FullReads fullReads = new FullReads(this.states);
    private volatile boolean readFromJson = false;

    /**
     * Creates a file storage. {@link #init} sets the file or directory.
     */
    public Flatfile() {
        // noop
    }

    /**
     * Sets and creates the directory of the data, or sets the file of the configuration and creates its parent
     * directories. For AON configs, it also keeps the old JSON file so that a new AON file can take its content.
     *
     * @param config the config that uses this storage
     * @param modId the ID of the mod that owns the config
     * @param key the key of the config
     * @param path the path of the file or directory, relative to the directory of the mod
     * @param gson the Gson instance of the config
     * @param configuration the default configuration instance. If it is {@link Data}, the path is a directory.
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
        this.config = config;
        this.file = new File(AtlantisConfig.dirOf(modId), path);

        if (configuration instanceof Data) {
            if (this.file.mkdirs()) {
                AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Creating new directory for {}", config.name());
            }
        } else {
            var parent = this.file.getParentFile();
            if (parent != null && parent.mkdirs()) {
                AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Creating new directory for {}", config.name());
            }

            if (config.isAON()) {
                var json = new File(parent, Flatfile.withoutExtension(this.file.getName()) + FileExtensions.JSON);
                if (!json.getAbsoluteFile().equals(this.file.getAbsoluteFile())) {
                    this.jsonFile = json;
                }
            }
        }
    }

    /**
     * Removes the file extension from the file name. The extension is the part from the last dot.
     *
     * @param name the file name
     * @return the name without its extension, or the same name if it has no extension
     */
    static String withoutExtension(String name) {
        var dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * Does nothing, because this storage holds no resources.
     *
     * @param config the config that uses this storage
     * @param <T> the configuration type
     */
    @Override
    public <T extends Configuration> void destruct(Config<T> config) {

    }

    /**
     * Writes every data instance in memory with {@link #writeAll}, or writes the configuration to its file on
     * {@link Atlantis#THREAD_POOL}.
     *
     * @param config the config to write
     * @param <T> the configuration type
     * @return a future of {@code true} if the write was successful, or of {@code false} if the server is not alive
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> write(Config<T> config) {
        var result = new CompletableFuture<Boolean>();
        if (!this.isServerAlive()) {
            result.complete(false);
            return result;
        }

        if (config.container().isData()) {
            this.writeAll(config, result);
        } else {
            if (this.failedFiles.stream().anyMatch(path -> this.isStillBroken(config, new File(path)))) {
                AtlantisLogger.warn("Did not save {}, because its file failed to read. Fix the file and reload, or delete it", config.name());
                result.complete(false);
                return result;
            }

            var ticket = StorageTasks.Sequencer.ticket();
            var json = StorageTasks.snapshot(() -> AonCommenter.comment(config, config.gson().toJson(config.container().get()), config.classes().getConfigurationClass()), config.name());
            if (json == null) {
                result.complete(false);
                return result;
            }

            Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, false, "save " + config.name(), () -> this.writeSingle(config, json, ticket, result)));
        }

        return result;
    }

    /**
     * Serializes every data instance in memory on the calling thread, and schedules a write for each. Each write starts
     * one data save delay after the one before it, unless the server stops. {@link #startDelayedWrites()} starts the
     * writes that still wait.
     *
     * @param config the config to write
     * @param result completes after every write ends, with {@code true} if every write was successful
     * @param <T> the configuration type
     */
    private <T extends Configuration> void writeAll(Config<T> config, CompletableFuture<Boolean> result) {
        var spacing = SHUTTING_DOWN.get() ? 0 : Settings.get().getDataSaveDelay();
        var delay = spacing;
        var writes = new ArrayList<CompletableFuture<Boolean>>();
        for (var out : config.uuidDataMap().values()) {
            if (out != null) {
                var write = new CompletableFuture<Boolean>();
                writes.add(this.trackChange(out.uuid(), write));
                var snapshot = this.snapshot(config, out);
                if (snapshot == null) {
                    write.complete(false);
                    continue;
                }

                var task = StorageTasks.guarded(write, false, "save an instance of " + config.name(), () ->
                        this.writeJson(config, out, snapshot).whenComplete((written, err) -> write.complete(Boolean.TRUE.equals(written)))
                );
                this.delayedWrites.add(task);
                Atlantis.THREAD_POOL.schedule(() -> this.runDelayedWrite(task), delay);
                delay += spacing;
            }
        }

        CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).whenComplete((done, err) -> {
            var success = writes.stream().allMatch(write -> Boolean.TRUE.equals(write.getNow(false)));
            if (success) {
                AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Successfully saved {}", config.name());
            } else {
                AtlantisLogger.error("Failed to save some instances of {}", config.name());
            }

            result.complete(success);
        });
    }

    /**
     * Runs a delayed write, unless it already started.
     *
     * @param task the write
     */
    private void runDelayedWrite(Runnable task) {
        if (this.delayedWrites.remove(task)) {
            task.run();
        }
    }

    /**
     * Starts the writes that {@link #writeAll} spaced and that still wait for their turn, on
     * {@link Atlantis#THREAD_POOL}.
     */
    @Override
    public void startDelayedWrites() {
        for (var task : List.copyOf(this.delayedWrites)) {
            Atlantis.THREAD_POOL.submit(() -> this.runDelayedWrite(task));
        }
    }

    /**
     * Writes the configuration to a new temporary file, with comments for AON configs, then moves it over the file of
     * the configuration. A failed write keeps the old file. A file that already holds the same bytes is not written,
     * so it keeps its modification time. If the last read of an AON config came from its old JSON file, it deletes the
     * JSON file after the write. A write of an older snapshot than the last write is skipped.
     *
     * @param config the config to write
     * @param json the serialized configuration
     * @param ticket the ticket from {@link StorageTasks.Sequencer#ticket()}, taken before the snapshot
     * @param result completes with {@code true} if the write was successful or skipped
     * @param <T> the configuration type
     */
    private <T extends Configuration> void writeSingle(Config<T> config, String json, long ticket, CompletableFuture<Boolean> result) {
        var lock = Flatfile.lockOf(this.file);
        lock.lock();
        try {
            var key = this.file.getAbsolutePath();
            if (SEQUENCER.isStale(key, ticket)) {
                AtlantisLogger.debug("Skipped an old snapshot of {}, a newer one is already saved", config.name());
                result.complete(true);
                return;
            }

            var unchanged = Flatfile.holds(this.file, json);
            if (!unchanged) {
                var isNew = !this.file.exists();
                var temp = Flatfile.writeTemp(this.file, json);
                if (!Flatfile.replace(temp, this.file)) {
                    Files.deleteIfExists(temp.toPath());
                    AtlantisLogger.error("Failed to move the new file of {} over its old file", config.name());
                    result.complete(false);
                    return;
                }

                if (isNew) {
                    AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Creating new file for {}", config.name());
                }
            }

            if (config.isAON() && this.readFromJson) {
                this.readFromJson = false;

                if (this.jsonFile != null && this.jsonFile.exists() && this.jsonFile.delete()) {
                    AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Deleted old JSON file of {}", config.name());
                }
            }

            SEQUENCER.record(key, ticket);
            if (!unchanged) {
                AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Successfully saved {}", config.name());
            }

            result.complete(true);
        } catch (Exception e) {
            AtlantisLogger.error("Failed to save {}: {}", config.name(), e.getMessage());
            result.complete(false);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Serializes the data instance on the calling thread, then writes it to a new temporary file on
     * {@link Atlantis#THREAD_POOL} and moves it over the file of the instance. Writes of the same file wait for each
     * other, so they cannot change or delete the temporary file of another write. A write of an older snapshot than
     * the last write or delete of the file is skipped. After a {@link #delete}, it does not write the instance again
     * unless the instance is back in memory. New data does not replace a stored file of the instance that this server did
     * not read (see {@link RowStates}), and the log names the data once. Delete the stored data first to replace it.
     *
     * @param config the config of the data
     * @param data the data instance to write
     * @param <T> the configuration type
     * @return a future of {@code true} if the write was successful, or of {@code false} if it failed
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
        if (!this.isServerAlive()) {
            return CompletableFuture.completedFuture(false);
        }

        var result = new CompletableFuture<Boolean>();
        var tracked = this.trackChange(data.uuid(), result);
        StorageTasks.guarded(result, false, "save an instance of " + config.name(), () -> {
            var snapshot = this.snapshot(config, data);
            if (snapshot == null) {
                result.complete(false);
                return;
            }

            this.writeJson(config, data, snapshot).whenComplete((written, err) -> result.complete(Boolean.TRUE.equals(written)));
        }).run();

        return tracked;
    }

    /**
     * Serializes a data instance on the calling thread.
     *
     * @param config the config of the data
     * @param data the data instance
     * @param <T> the configuration type
     * @return the snapshot, or {@code null} if the instance cannot be serialized
     */
    private <T extends Configuration> @Nullable Snapshot snapshot(Config<T> config, T data) {
        var insertOnly = !this.states.canWrite(data.uuid(), data);
        var ticket = StorageTasks.Sequencer.ticket();
        var json = StorageTasks.snapshot(() -> config.gson().toJson(data), "an instance of " + config.name());
        return json == null ? null : new Snapshot(json, ticket, insertOnly);
    }

    /**
     * Records that a write or a delete of an instance runs, so that a full read that runs at the same time does not take
     * an older file for it.
     *
     * @param uuid the UUID of the instance
     * @param change the future of the write or the delete
     * @param <R> the result type
     * @return a future of the same result, which completes after the end of the change is recorded
     */
    private <R> CompletableFuture<R> trackChange(UUID uuid, CompletableFuture<R> change) {
        this.states.beginChange(uuid);
        return change.whenComplete((done, err) -> this.states.endChange(uuid));
    }

    /**
     * Writes the serialized data instance to a new temporary file on {@link Atlantis#THREAD_POOL}, then moves it over
     * the file of the instance. A file that already holds the same bytes is not written, so it keeps its modification
     * time. If another instance in memory with another UUID uses the same file, it logs an error and does not write
     * (see {@link Config#updateIdentifier}). Writes and deletes of one instance run one at a time, also when its file
     * changed between them.
     *
     * @param config the config of the data
     * @param data the data instance, which gives the file
     * @param snapshot the serialized data instance
     * @param <T> the configuration type
     * @return a future of {@code true} if the write was successful or skipped as old, or of {@code false} if it
     *     failed
     */
    private <T extends Configuration> CompletableFuture<Boolean> writeJson(Config<T> config, T data, Snapshot snapshot) {
        var user = config.updateIdentifier(data);
        if (user != null) {
            AtlantisLogger.error(
                    "Did not save the instance of {} with UUID {} to file {}, because the instance with UUID {} uses that file. Give each instance its own identifier!",
                    config.name(), ((Data) data).uuid(), config.filename((Data) data), ((Data) user).uuid()
            );
            return CompletableFuture.completedFuture(false);
        }

        var result = new CompletableFuture<Boolean>();
        var key = data.uuid().toString();
        Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, false, "save an instance of " + config.name(), () -> {
            var moved = new File[1];
            var instance = this.instances.lockOf(key);
            instance.lock();
            try {
                this.writeInstance(config, data, snapshot, result, moved);
            } finally {
                instance.unlock();
            }

            if (moved[0] != null) {
                this.removeOldFile(config, moved[0]);
            }
        }));

        return result;
    }

    /**
     * Writes the serialized data instance to its file, as {@link #writeJson} describes, and completes the future. The
     * caller holds the lock of the instance.
     *
     * @param config the config of the data
     * @param data the data instance, which gives the file
     * @param snapshot the serialized data instance
     * @param result completes with the result of the write
     * @param moved receives the old file of the instance as its first element, if the write moved the instance
     * @param <T> the configuration type
     */
    private <T extends Configuration> void writeInstance(Config<T> config, T data, Snapshot snapshot, CompletableFuture<Boolean> result, File[] moved) {
        var uuid = data.uuid();
        var key = uuid.toString();
        var ticket = snapshot.ticket();
        var output = this.resolveFile(config, data);
        var lock = Flatfile.lockOf(output);
        lock.lock();
        try {
            var path = output.getAbsolutePath();
            if (this.isStillBroken(config, output) || this.hidesBrokenJson(config, output)) {
                AtlantisLogger.warn("Did not save {} to file {}, because the file failed to read. Fix the file and reload, or delete it", config.name(), output.getName());
                result.complete(false);
                return;
            }

            if (SEQUENCER.isStale(path, ticket) || this.instances.isStale(key, ticket)) {
                AtlantisLogger.debug("Skipped an old snapshot of {} for file {}, a newer one is already saved", config.name(), data.identifier());
                result.complete(true);
                return;
            }

            if (snapshot.insertOnly() && !this.states.canReplace(uuid, data, () -> config.uuidDataMap().get(uuid) == data) && this.hasStoredFile(config, uuid, output)) {
                StorageTasks.logRefused(config, uuid, "file " + Flatfile.relativePath(config, output), this.states.refuse(uuid, data));
                result.complete(false);
                return;
            }

            if (this.deletedFiles.contains(path)) {
                if (config.uuidDataMap().get(data.uuid()) != data) {
                    AtlantisLogger.debug("Skipped the save of deleted instance of {} for file {}", config.name(), data.identifier());
                    result.complete(false);
                    return;
                }

                this.deletedFiles.remove(path);
            }

            if (!output.getParentFile().getAbsoluteFile().equals(this.file.getAbsoluteFile())) {
                this.subdirectories = true;
            }

            if (!output.getParentFile().exists()) {
                if (output.getParentFile().mkdirs()) {
                    AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Creating new directories for {}", config.name());
                }
            }

            var unchanged = Flatfile.holds(output, snapshot.json());
            var isNew = !output.exists();
            var temp = unchanged ? null : Flatfile.writeTemp(output, snapshot.json());
            if (temp == null || Flatfile.replace(temp, output)) {
                SEQUENCER.record(path, ticket);
                this.instances.record(key, ticket);
                var previous = this.lastFiles.put(data.uuid(), output.getAbsoluteFile());
                if (previous != null && !previous.equals(output.getAbsoluteFile())) {
                    moved[0] = previous;
                    config.clearReadFailure(Flatfile.relativePath(config, previous));
                }

                if (isNew) {
                    AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Creating new instance of {} for file {}", config.name(), data.identifier());
                }

                this.states.stored(uuid, data, () -> config.uuidDataMap().get(uuid) == data);
                config.clearReadFailure(Flatfile.relativePath(config, output));
                result.complete(true);
            } else {
                Files.deleteIfExists(temp.toPath());
                AtlantisLogger.error("Failed to move the new file of {} over file {}", config.name(), data.identifier());
                result.complete(false);
            }
        } catch (Exception e) {
            AtlantisLogger.error("Failed to save instance of {} for file {}: {}", config.name(), data.identifier(), e.getMessage());
            result.complete(false);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Checks if a write of new data would replace or hide stored data that this server did not read: the file of the write
     * exists, unless this server knows it as the old file of another instance in memory, an old JSON file of AON data has
     * its name, or another file belongs to the UUID.
     *
     * @param config the config of the data
     * @param uuid the UUID of the new data
     * @param output the file of the write
     * @param <T> the configuration type
     * @return {@code true} if there is such a file
     */
    private <T extends Configuration> boolean hasStoredFile(Config<T> config, UUID uuid, File output) {
        if (output.exists() && !this.isOldFileOfAnother(config, uuid, output.getAbsoluteFile())) {
            return true;
        }

        var last = this.lastFiles.get(uuid);
        if (last != null && last.isFile()) {
            return true;
        }

        var name = Flatfile.withoutExtension(output.getName());
        if (config.isAON() && new File(output.getParentFile(), name + FileExtensions.JSON).isFile()) {
            return true;
        }

        if (!name.equals(uuid.toString())) {
            return false;
        }

        return this.find(name + config.dataFileExtension()) != null || (config.isAON() && this.find(name + FileExtensions.JSON) != null);
    }

    /**
     * Checks if a file is the last file of another instance in memory. That instance has a new file name then, and its save
     * removes the file.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance that is not the other one
     * @param file the absolute file
     * @param <T> the configuration type
     * @return {@code true} if the file belongs to another instance in memory
     */
    private <T extends Configuration> boolean isOldFileOfAnother(Config<T> config, UUID uuid, File file) {
        return this.lastFiles.entrySet().stream()
                .anyMatch(entry -> entry.getValue().equals(file) && !entry.getKey().equals(uuid) && config.uuidDataMap().containsKey(entry.getKey()));
    }

    /**
     * Moves the old file of an instance that was written to another file to the error bin, for example after its
     * identifier or its directory changed. It holds the lock of the old file, and does nothing if an instance in
     * memory uses the file.
     *
     * @param config the config of the data
     * @param old the old file
     * @param <T> the configuration type
     */
    private <T extends Configuration> void removeOldFile(Config<T> config, File old) {
        var lock = Flatfile.lockOf(old);
        lock.lock();
        try {
            if (!old.isFile() || this.lastFiles.containsValue(old)) {
                return;
            }

            if (this.moveToBin(config, old)) {
                AtlantisLogger.debug("Removed the old file {} of an instance of {}", old.getName(), config.name());
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Gets the lock of the file. Every write of the file holds this lock.
     *
     * @param file the file to lock
     * @return the lock of the file
     */
    static ReentrantLock lockOf(File file) {
        return FILE_LOCKS.computeIfAbsent(file.getAbsolutePath(), path -> new ReentrantLock());
    }

    /**
     * Writes the content to a new temporary file next to the target file. The name of the temporary file is unique
     * and ends with {@code .temp}, so that reads and cleanups skip it.
     *
     * @param target the file that the temporary file replaces later
     * @param content the content to write
     * @return the temporary file
     * @throws IOException if the file cannot be created or written
     */
    static File writeTemp(File target, String content) throws IOException {
        var temp = Files.createTempFile(target.getParentFile().toPath(), target.getName() + ".", TEMP_EXT);
        try (var fs = Files.newOutputStream(temp);
             var ow = new OutputStreamWriter(fs, StandardCharsets.UTF_8);
             var bw = new BufferedWriter(ow)) {
            bw.write(content);
        } catch (IOException e) {
            Files.deleteIfExists(temp);
            throw e;
        }
        return temp.toFile();
    }

    /**
     * Checks if the file holds exactly the bytes that a write of the content would give it. The writer writes the
     * content as UTF-8 and changes nothing else, so a file that differs only in white space or key order counts as
     * different and is written once in the form of the writer.
     *
     * @param file the file
     * @param content the content that a write would put in the file
     * @return {@code true} if the file exists and holds the same bytes
     * @throws IOException if the file cannot be read
     */
    static boolean holds(File file, String content) throws IOException {
        if (!file.isFile()) {
            return false;
        }

        var bytes = content.getBytes(StandardCharsets.UTF_8);
        return file.length() == bytes.length && Arrays.equals(Files.readAllBytes(file.toPath()), bytes);
    }

    /**
     * Moves the source file over the target file. It uses an atomic move if the file system supports it.
     *
     * @param source the file to move
     * @param target the file to replace
     * @return {@code true} if the move was successful
     */
    static boolean replace(File source, File target) {
        try {
            try {
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Reads every file of the directory again and replaces the instances in memory after that, or reads the configuration
     * from its file. The read runs on {@link Atlantis#THREAD_POOL}.
     * <p>
     * An instance of data stays in memory if its player is online, if a save of it waits or runs, or if it was put or saved
     * during the read (see {@link RowStates#outcome}). Its next save writes the file, also if the file fails to read.
     * <p>
     * While the old JSON file of an AON config exists, it reads that file instead. A missing or empty file sets nothing. A
     * file that fails to read is logged, recorded in {@link Config#readFailures()} and kept as it is: the cleanup does not
     * remove it, and no write of other data replaces it until a later read of it is successful.
     *
     * @param config the config to read
     * @param skipNulls keeps the current configuration if the file holds {@code null}
     * @param <T> the configuration type
     * @return a future of {@code true} if the read was successful and set a value, or of {@code false} if a file
     *     failed to read
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> read(Config<T> config, boolean skipNulls) {
        var result = new CompletableFuture<Boolean>();
        if (!this.isServerAlive()) {
            result.complete(false);
            return result;
        }

        if (config.container().isData()) {
            return this.readAll(config, this.file, new HashSet<>(config.filenameDataMap().keySet()), true);
        } else {
            this.failedFiles.clear();
            config.clearReadFailures();
            Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, false, "read " + config.name(), () -> {
                var written = false;
                var newFile = this.file;
                var fromJson = config.isAON() && this.jsonFile != null && this.jsonFile.exists();
                try {
                    if (fromJson) {
                        newFile = this.jsonFile;
                    } else if (newFile.createNewFile()) {
                        AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Creating new file for {}", config.name());
                    }

                    try (var fs = new FileInputStream(newFile);
                         var ir = new InputStreamReader(fs, StandardCharsets.UTF_8);
                         var br = new BufferedReader(ir)
                    ) {
                        var content = IOUtils.toString(br);
                        if (!content.isBlank()) {
                            var json = AonCommenter.uncomment(config, content, config.classes().getConfigurationClass());
                            var configuration = config.gson().fromJson(json, config.classes().getConfigurationClass());
                            if (configuration != null || !skipNulls) {
                                config.container().set(config, configuration);
                                written = true;
                            }
                        }
                    }
                    if (fromJson) {
                        this.readFromJson = true;
                    }

                    AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Successfully read {}", config.name());
                    result.complete(written);
                } catch (Throwable e) {
                    this.failRead(config, newFile, StorageTasks.messageOf(e));
                    result.complete(false);
                    StorageTasks.rethrowFatal(e);
                }
            }));
        }

        return result;
    }

    /**
     * Reads every data file in the directory and its subdirectories and puts the instances that have none in memory. A data
     * file has the data file extension of the config or {@code .json}, and is not hidden. If {@code names} is not empty,
     * it writes again each loaded instance whose file name is not in it. A data file that fails to read is recorded in
     * {@link Config#readFailures()} and kept as it is. The read runs on {@link Atlantis#THREAD_POOL}.
     *
     * @param config the config to read
     * @param dir the directory to read
     * @param names the file names of the instances that were in memory before the read
     * @param <T> the configuration type
     * @return a future of {@code true} if every file was read
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> readAll(Config<T> config, File dir, Set<String> names) {
        return this.readAll(config, dir, names, false);
    }

    /**
     * Starts a read of every data file, after the full reads that already wait or run.
     *
     * @param config the config to read
     * @param dir the directory to read
     * @param names the file names of the instances that were in memory before the read
     * @param replaces replaces the instances in memory, and removes stale files after the read
     * @param <T> the configuration type
     * @return a future of {@code true} if every file was read, or of {@code false} if the server is not alive
     */
    private <T extends Configuration> CompletableFuture<Boolean> readAll(Config<T> config, File dir, Set<String> names, boolean replaces) {
        if (!this.isServerAlive()) {
            return CompletableFuture.completedFuture(false);
        }
        return this.fullReads.start(config, replaces, this.mergeTimeout(), new FolderSource<>(config, dir, names, replaces));
    }

    /**
     * @return how long a merge waits for the server thread, in milliseconds
     */
    long mergeTimeout() {
        return StorageTasks.MERGE_TIMEOUT_MILLIS;
    }

    /**
     * Parses every data file in the directory and its subdirectories. It holds the lock of the file, so that no write
     * replaces the file during the parse. It records nothing, because the read can still fail as a whole. Other files, such
     * as hidden and temporary files, stay unread.
     *
     * @param config the config to read
     * @param dir the directory to read
     * @param parsed receives each file and its instance
     * @param broken receives each file that fails to parse, and its error
     * @param <T> the configuration type
     * @throws IOException if a directory cannot be read, or if the server is no longer alive
     */
    private <T extends Configuration> void parseAll(Config<T> config, File dir, List<ParsedFile<T>> parsed, Map<File, String> broken) throws IOException {
        var dirs = dir.listFiles();
        if (dirs == null) {
            if (dir.exists()) {
                throw new IOException("The folder " + dir.getName() + " cannot be read");
            }

            return;
        }

        for (final var toRead : dirs) {
            if (!this.isServerAlive()) {
                throw new IOException("The server stopped");
            }

            if (toRead.isFile() && Flatfile.isDataFile(config, toRead)) {
                var lock = Flatfile.lockOf(toRead);
                lock.lock();
                try {
                    var in = Flatfile.parse(config, toRead);
                    parsed.add(new ParsedFile<>(toRead, in, config.filename((Data) in).equals(toRead.getName())));
                } catch (NoSuchFileException e) {
                    AtlantisLogger.debug("The file {} of {} is gone since the read started", toRead.getName(), config.name());
                } catch (Throwable e) {
                    broken.put(toRead, StorageTasks.messageOf(e));
                    StorageTasks.rethrowFatal(e);
                } finally {
                    lock.unlock();
                }
            } else if (toRead.isDirectory()) {
                if (!toRead.getName().startsWith(".")) {
                    this.subdirectories = true;
                }

                this.parseAll(config, toRead, parsed, broken);
            }
        }
    }

    /**
     * Checks if the file is a data file of the config: not hidden, and with the data file extension of the config or
     * {@code .json}.
     *
     * @param config the config of the data
     * @param file the file
     * @param <T> the configuration type
     * @return {@code true} if a read of the data reads the file
     */
    private static <T extends Configuration> boolean isDataFile(Config<T> config, File file) {
        var name = file.getName();
        return !name.startsWith(".") && (name.endsWith(config.dataFileExtension()) || name.endsWith(FileExtensions.JSON));
    }

    /**
     * Parses a data file.
     *
     * @param config the config of the data
     * @param file the data file
     * @param <T> the configuration type
     * @return the instance that the file holds
     * @throws IOException if the file cannot be read or holds no data with a UUID
     * @throws com.google.gson.JsonParseException if the file is not valid for the data type
     */
    private static <T extends Configuration> T parse(Config<T> config, File file) throws IOException {
        try (var reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            var in = config.gson().fromJson(reader, config.classes().getConfigurationClass());
            if (!(in instanceof Data data) || data.uuid() == null) {
                throw new IOException("The file holds no data with a UUID");
            }

            return in;
        }
    }

    /**
     * Logs a file that failed to read and records it, so that the cleanup keeps it and no write replaces it. The file
     * stays as it is.
     *
     * @param config the config of the file
     * @param file the file that failed to read
     * @param message the error of the read
     * @param <T> the configuration type
     * @return the failure, which a read of one instance completes with
     */
    private <T extends Configuration> ReadFailureException failRead(Config<T> config, File file, String message) {
        this.failedFiles.add(file.getAbsolutePath());
        var relative = Flatfile.relativePath(config, file);
        config.recordReadFailure(relative, message);
        AtlantisLogger.error("Failed to read {} from file {}. The file stays as it is, and is not saved over until it reads. The error: {}", config.name(), relative, message);
        return new ReadFailureException(relative, message);
    }

    /**
     * Logs and records a data file that failed to read. If the instance in memory continues the data of the file, saves of
     * it go on, and the next one replaces the file and ends the failure. In any other case, no write replaces the file, as
     * {@link #failRead} describes.
     *
     * @param config the config of the data
     * @param file the data file
     * @param message the error of the read
     * @param <T> the configuration type
     * @return the failure, which a read of one instance completes with
     */
    private <T extends Configuration> ReadFailureException failInstance(Config<T> config, File file, String message) {
        var uuid = this.uuidOf(file);
        if (uuid == null || this.states.broken(uuid, () -> config.uuidDataMap().containsKey(uuid))) {
            return this.failRead(config, file, message);
        }

        var relative = Flatfile.relativePath(config, file);
        this.failedFiles.remove(file.getAbsolutePath());
        config.recordReadFailure(relative, message);
        AtlantisLogger.error("Failed to read {} from file {}. Its data is in use, so the next save of it replaces the file. The error: {}", config.name(), relative, message);
        return new ReadFailureException(relative, message);
    }

    /**
     * Finds the UUID of the instance of a file that does not read: from the name of the file, which is the UUID for player
     * data, or from the last write or read of the file.
     *
     * @param file the file
     * @return the UUID, or {@code null} if it is not known
     */
    private @Nullable UUID uuidOf(File file) {
        var named = Flatfile.parseUuid(Flatfile.withoutExtension(file.getName()));
        if (named != null) {
            return named;
        }

        var absolute = file.getAbsoluteFile();
        return this.lastFiles.entrySet().stream()
                .filter(entry -> entry.getValue().equals(absolute))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(null);
    }

    /**
     * Removes the recorded failure of a file, after the file read or was removed.
     *
     * @param config the config of the file
     * @param file the file
     * @param <T> the configuration type
     */
    private <T extends Configuration> void forgetFailure(Config<T> config, File file) {
        this.failedFiles.remove(file.getAbsolutePath());
        config.clearReadFailure(Flatfile.relativePath(config, file));
    }

    /**
     * Checks if a file that failed to read is still there. A recorded file that a person removed is forgotten, so
     * that a write can create it again.
     *
     * @param config the config of the file
     * @param file the file
     * @param <T> the configuration type
     * @return {@code true} if the file failed to read and still exists, so that no write may replace it
     */
    private <T extends Configuration> boolean isStillBroken(Config<T> config, File file) {
        if (!this.failedFiles.contains(file.getAbsolutePath())) {
            return false;
        }

        if (file.exists()) {
            return true;
        }

        this.forgetFailure(config, file);
        return false;
    }

    /**
     * Checks if a write to a new AON file would hide an old JSON file that failed to read. A later read of the instance
     * would find the new file and never read the old one.
     *
     * @param config the config of the data
     * @param output the file to write
     * @param <T> the configuration type
     * @return {@code true} if the AON file does not exist and the JSON file with its name failed to read
     */
    private <T extends Configuration> boolean hidesBrokenJson(Config<T> config, File output) {
        if (!config.isAON() || output.exists()) {
            return false;
        }

        var name = Flatfile.withoutExtension(output.getName()) + FileExtensions.JSON;
        return List.copyOf(this.failedFiles).stream()
                .map(File::new)
                .anyMatch(file -> file.getName().equals(name) && this.isStillBroken(config, file));
    }

    /**
     * Gets the path of the file as {@link Config#readFailures()} names it.
     *
     * @param config the config of the file
     * @param file the file
     * @param <T> the configuration type
     * @return the path relative to the config directory of the owner, or the file name for a file outside it
     */
    private static <T extends Configuration> String relativePath(Config<T> config, File file) {
        var dir = AtlantisConfig.dirOf(config.owner()).toPath().toAbsolutePath();
        var path = file.toPath().toAbsolutePath();
        return path.startsWith(dir) ? dir.relativize(path).toString() : file.getName();
    }

    /**
     * Reads the file named after the UUID in the data directory or its subdirectories, and puts the instance in
     * memory. A file that fails to read stays as it is, is recorded in {@link Config#readFailures()}, and no write
     * replaces it until it reads or a person removes it. The read runs on the calling thread, because callers such as
     * {@link Config#now} wait for it, and a read on the thread pool could then wait for a thread that waits for it.
     * For AON data without an AON file, it reads the old JSON file. The next write moves that file to the error bin.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a future of the instance, or of {@code null} if there is none or the config is not data. It completes
     *     with a {@link ReadFailureException} if the file fails to read.
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> readFromUUID(Config<T> config, UUID uuid) {
        if (!this.isServerAlive() || !config.container().isData()) {
            return CompletableFuture.completedFuture(null);
        }
        return this.readOne(config, uuid.toString());
    }

    /**
     * Reads the file named after the name in the data directory or its subdirectories, and puts the instance in
     * memory. If there is no such file, it searches every data file for an instance with the name, because files are
     * named after {@link Configuration#identifier()}. A file named after the name that fails to read is kept and
     * recorded, as {@link #readFromUUID} does. The read runs on the calling thread. Player data has the rule of
     * {@link #readPlayer}.
     *
     * @param config the config of the data
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a future of the instance, or of {@code null} if there is none or the config is not named data. It
     *     completes with a {@link ReadFailureException} if the file named after the name fails to read.
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> readFromName(Config<T> config, String name) {
        if (!this.isServerAlive() || !config.container().isNamedData()) {
            return CompletableFuture.completedFuture(null);
        }

        if (config.isPlayerData()) {
            return this.readPlayer(config, name);
        }
        return this.readOne(config, name).thenCompose(found -> found != null ? CompletableFuture.completedFuture(found) : this.search(config, data -> name.equals(data.name())));
    }

    /**
     * Reads the data of a player by name, as {@link Database#readFromName} does: the data of the player that
     * {@link UUIDNameCache} names, or {@code null} if that player has no file with the UUID as its name, which is the only
     * file that a login reads. If the cache does not know the name, the data with the name and the lowest UUID, without
     * regard to the case. Only that case reads every file.
     *
     * @param config the config of the player data
     * @param name the name of the player
     * @param <T> the configuration type
     * @return a future of the instance, or of {@code null} if there is none
     */
    private <T extends Configuration> CompletableFuture<T> readPlayer(Config<T> config, String name) {
        var player = UUIDNameCache.find(name);
        if (player != null) {
            return this.readFromUUID(config, player);
        }
        return this.search(config, data -> name.equalsIgnoreCase(data.name()))
                .thenCompose(found -> found != null ? CompletableFuture.completedFuture(found) : this.readOne(config, name));
    }

    /**
     * Searches every data file in the directory and its subdirectories for a named instance, on the calling thread. It
     * puts the instance in memory. Files that fail to read are skipped. For AON data, it searches the old JSON files if no
     * AON file holds the instance.
     *
     * @param config the config of the data
     * @param wanted checks an instance
     * @param <T> the configuration type
     * @return a future of the instance, which is the one with the lowest UUID if there is more than one, or of
     *     {@code null} if no file holds it. It completes with the error if the search fails.
     */
    private <T extends Configuration> CompletableFuture<T> search(Config<T> config, Predicate<NamedData> wanted) {
        var result = new CompletableFuture<T>();
        StorageTasks.guardedRead(result, "find an instance of " + config.name(), () -> {
            var found = new ArrayList<ParsedFile<T>>();
            this.search(config, this.file, wanted, config.dataFileExtension(), found);
            if (found.isEmpty() && config.isAON()) {
                this.search(config, this.file, wanted, FileExtensions.JSON, found);
            }

            if (found.isEmpty()) {
                result.complete(null);
                return;
            }

            var first = Collections.min(found, Comparator.comparing(file -> ((Data) file.instance()).uuid().toString()));
            this.lastFiles.putIfAbsent(((Data) first.instance()).uuid(), first.file().getAbsoluteFile());
            result.complete(this.putRead(config, first.instance()));
        }).run();
        return result;
    }

    /**
     * Searches the data files in the directory and its subdirectories for named instances.
     *
     * @param config the config of the data
     * @param dir the directory to search
     * @param wanted checks an instance
     * @param extension the extension of the files to search. An old JSON file next to an AON file with the same name is
     *     skipped.
     * @param found receives each file whose instance is wanted
     * @param <T> the configuration type
     */
    private <T extends Configuration> void search(Config<T> config, File dir, Predicate<NamedData> wanted, String extension, List<ParsedFile<T>> found) {
        var children = dir.listFiles();
        if (children == null) {
            return;
        }

        for (var child : children) {
            var name = child.getName();
            if (name.startsWith(".")) {
                continue;
            }

            if (child.isDirectory()) {
                this.search(config, child, wanted, extension, found);
                continue;
            }

            var newer = new File(dir, Flatfile.withoutExtension(name) + config.dataFileExtension());
            if (!name.endsWith(extension) || !extension.equals(config.dataFileExtension()) && newer.isFile()) {
                continue;
            }

            try {
                var instance = Flatfile.parse(config, child);
                if (instance instanceof NamedData data && wanted.test(data)) {
                    found.add(new ParsedFile<>(child, instance, false));
                }
            } catch (Throwable e) {
                StorageTasks.rethrowFatal(e);
                AtlantisLogger.debug("Skipped file {} of {} in a search: {}", name, config.name(), StorageTasks.messageOf(e));
            }
        }
    }

    /**
     * Finds the data file with the given base name and reads it on the calling thread. It puts the instance in memory.
     * A file that fails to read stays as it is and is recorded with {@link #failRead}.
     *
     * @param config the config of the data
     * @param baseName the file name without the data file extension
     * @param <T> the configuration type
     * @return a future of the instance, or of {@code null} if there is no file. It completes with a
     *     {@link ReadFailureException} if the file fails to read.
     */
    private <T extends Configuration> CompletableFuture<T> readOne(Config<T> config, String baseName) {
        var result = new CompletableFuture<T>();
        if (!Flatfile.isSafeName(baseName)) {
            AtlantisLogger.warn("Refused to read {} from the file name \"{}\", which cannot be used in a file path", config.name(), baseName);
            result.complete(null);
            return result;
        }

        StorageTasks.guardedRead(result, "read an instance of " + config.name(), () -> {
            try {
                var data = this.readStored(config, baseName);
                result.complete(data == null ? null : this.putRead(config, data));
            } catch (ReadFailureException e) {
                result.completeExceptionally(e);
            }
        }).run();

        return result;
    }

    /**
     * Finds and parses the data file with the given base name, and records if there is none or if it fails. If the name is a
     * UUID, it holds the lock of the instance, so that it never takes a file that a save of new data just made for a stored
     * one. In a put listener it does not wait for that lock (see {@link Config#isLockedByThisThread}).
     *
     * @param config the config of the data
     * @param baseName the file name without the data file extension
     * @param <T> the configuration type
     * @return the instance, or {@code null} if there is no file
     * @throws ReadFailureException if the file fails to read
     */
    private <T extends Configuration> @Nullable T readStored(Config<T> config, String baseName) {
        var uuid = Flatfile.parseUuid(baseName);
        var lock = uuid == null || config.isLockedByThisThread() ? new ReentrantLock() : this.instances.lockOf(uuid.toString());
        lock.lock();
        try {
            var file = this.find(baseName + config.dataFileExtension());
            if (file == null && config.isAON()) {
                file = this.find(baseName + FileExtensions.JSON);
            }

            if (file == null) {
                if (uuid != null) {
                    this.states.known(uuid);
                }

                return null;
            }

            T data;
            try {
                data = Flatfile.parse(config, file);
            } catch (Throwable e) {
                var failure = this.failInstance(config, file, StorageTasks.messageOf(e));
                StorageTasks.rethrowFatal(e);
                throw failure;
            }

            this.forgetFailure(config, file);
            this.lastFiles.put(data.uuid(), file.getAbsoluteFile());
            return data;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Puts an instance that was read in memory with {@link StorageTasks#putRead}.
     *
     * @param config the config of the data
     * @param data the instance
     * @param <T> the configuration type
     * @return the instance in memory
     */
    private <T extends Configuration> T putRead(Config<T> config, T data) {
        return StorageTasks.putRead(config, this.states, data, () -> {});
    }

    /**
     * Checks if code made the data in memory in place of a stored file that nothing read. The data cannot be saved, so a
     * login drops it and reads the file.
     *
     * @param uuid the UUID of the instance
     * @return {@code true} if there is such a file
     */
    @Override
    public boolean coversStoredData(UUID uuid) {
        return this.states.of(uuid) == RowStates.State.COVERED;
    }

    /**
     * @param uuid the UUID of the instance
     * @return {@code true} if nothing read the file of the instance, or if the read failed
     */
    @Override
    public boolean isUnread(UUID uuid) {
        return this.states.of(uuid) == RowStates.State.UNREAD;
    }

    /**
     * Refuses new data in the place of data that was read.
     *
     * @param uuid the UUID of the instance
     * @param data the data that code puts
     * @return {@code false} if the instance in memory must stay
     */
    @Override
    public boolean admits(UUID uuid, Configuration data) {
        return this.states.admits(uuid, data);
    }

    /**
     * Records the instance with {@link RowStates#enter}.
     *
     * @param uuid the UUID of the instance
     * @param data the instance
     */
    @Override
    public void onEnterMemory(UUID uuid, Configuration data) {
        this.states.enter(uuid, data);
    }

    /**
     * Records the instance with {@link RowStates#leave}.
     *
     * @param uuid the UUID of the instance
     * @param data the instance
     */
    @Override
    public void onLeaveMemory(UUID uuid, Configuration data) {
        this.states.leave(uuid, data);
    }

    /**
     * Forgets that the file is known, with {@link RowStates#forget}.
     *
     * @param uuid the UUID of the player
     */
    @Override
    public void forget(UUID uuid) {
        this.states.forget(uuid);
    }

    /**
     * Parses a UUID from the name of a file.
     *
     * @param name the file name without its extension
     * @return the UUID, or {@code null} if the name is not a UUID
     */
    private static @Nullable UUID parseUuid(String name) {
        try {
            return UUID.fromString(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Finds the data file with the name in the data directory, and in its subdirectories if it has any.
     *
     * @param name the file name
     * @return the file, or {@code null} if there is none
     */
    private @Nullable File find(String name) {
        return this.hasSubdirectories() ? Flatfile.findDataFile(this.file, name) : Flatfile.directFile(this.file, name);
    }

    /**
     * Checks if the data directory has subdirectories that a read must search. The first call looks at the directory.
     * Later calls use the result, which reads and writes into subdirectories update.
     *
     * @return {@code true} if the data directory has a subdirectory that is not hidden
     */
    private boolean hasSubdirectories() {
        var known = this.subdirectories;
        if (known == null) {
            var children = this.file.listFiles(child -> child.isDirectory() && !child.getName().startsWith("."));
            known = children != null && children.length > 0;
            this.subdirectories = known;
        }
        return known;
    }

    /**
     * Gets the file with the given name directly in the directory.
     *
     * @param dir the directory
     * @param name the file name
     * @return the file, or {@code null} if there is none
     */
    private static File directFile(File dir, String name) {
        var direct = new File(dir, name);
        return direct.isFile() ? direct : null;
    }

    /**
     * Finds the file with the given name in the directory or its subdirectories. It skips hidden directories.
     *
     * @param dir the directory to search
     * @param name the file name
     * @return the file, or {@code null} if there is none
     */
    static File findDataFile(File dir, String name) {
        var direct = new File(dir, name);
        if (direct.isFile()) {
            return direct;
        }

        var children = dir.listFiles();
        if (children == null) {
            return null;
        }

        for (var child : children) {
            if (child.isDirectory() && !child.getName().startsWith(".")) {
                var found = Flatfile.findDataFile(child, name);
                if (found != null) {
                    return found;
                }
            }
        }

        return null;
    }

    /**
     * Removes the data instance from memory and moves its file to the error bin, and also the file of its last write if
     * its identifier or directory changed after it. This runs on {@link Atlantis#THREAD_POOL}, and holds the locks of
     * the instance and the file, so a write cannot run at the same time. Later writes of the instance do nothing, unless
     * the instance is put in memory again.
     *
     * @param config the config of the data
     * @param data the data instance to delete, or {@code null}
     * @param <T> the configuration type
     * @return a future of the instance removed from the UUID map, or of {@code null}
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> delete(Config<T> config, T data) {
        var result = new CompletableFuture<T>();
        if (!this.isServerAlive() || data == null) {
            result.complete(null);
            return result;
        }

        var tracked = this.trackChange(data.uuid(), result);
        Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, null, "delete an instance of " + config.name(), () -> {
            var key = data.uuid().toString();
            var instance = this.instances.lockOf(key);
            instance.lock();
            try {
                var output = this.resolveFile(config, data);
                var removed = this.deleteInstance(config, data, output);
                var old = this.lastFiles.remove(data.uuid());
                if (old != null && !old.equals(output.getAbsoluteFile())) {
                    this.removeOldFile(config, old);
                }

                result.complete(removed);
            } catch (Exception e) {
                AtlantisLogger.error("Failed to delete {} for file {}: {}", config.name(), data.identifier(), e.getMessage());
                result.complete(null);
            } finally {
                instance.unlock();
            }
        }));

        return tracked;
    }

    /**
     * Removes the data instance from memory and moves its file to the error bin. The caller holds the lock of the
     * instance.
     *
     * @param config the config of the data
     * @param data the data instance
     * @param output the file of the instance
     * @param <T> the configuration type
     * @return the instance removed from the UUID map, or {@code null}
     */
    private <T extends Configuration> T deleteInstance(Config<T> config, T data, File output) {
        var lock = Flatfile.lockOf(output);
        lock.lock();
        try {
            var removed = config.evict(data.uuid());
            var ticket = StorageTasks.Sequencer.ticket();
            this.deletedFiles.add(output.getAbsolutePath());
            SEQUENCER.record(output.getAbsolutePath(), ticket);
            this.instances.record(data.uuid().toString(), ticket);
            this.states.known(data.uuid());
            this.deleteFile(config, output);
            if (!output.exists()) {
                this.forgetFailure(config, output);
            }

            return removed;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Deletes the data instance with the given UUID with {@link #delete}. The instance must already be loaded.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if the server is not alive or nothing was removed
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> deleteFromUUID(Config<T> config, UUID uuid) {
        var result = new CompletableFuture<T>();
        if (!this.isServerAlive()) {
            result.complete(null);
            return result;
        }

        var data = config.get(uuid);
        if (data != null && data.isDone()) {
            try {
                return this.delete(config, data.get());
            } catch (ExecutionException | InterruptedException ignored) {}
        }

        result.complete(null);
        return result;
    }

    /**
     * Deletes the named data instance with the given name with {@link #delete}.
     *
     * @param config the config of the data
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if the server is not alive or nothing was removed
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> deleteFromName(Config<T> config, String name) {
        var result = new CompletableFuture<T>();
        if (!this.isServerAlive()) {
            result.complete(null);
            return result;
        }

        var data = config.get(name);
        if (data != null) {
            return this.delete(config, data);
        }

        result.complete(null);
        return result;
    }

    /**
     * @param <T> the configuration type
     * @return the config that this storage was initialized with
     */
    @SuppressWarnings("unchecked")
    public <T extends Configuration> Config<T> getConfig() {
        return (Config<T>) this.config;
    }

    /**
     * Gets the file of the data instance. It creates the subdirectories from {@link Configuration#dir()} if they do
     * not exist.
     *
     * @param config the config of the data
     * @param data the data instance
     * @param <T> the configuration type
     * @return the file of the instance
     */
    private <T extends Configuration> File resolveFile(Config<T> config, Configuration data) {
        var identifier = data.identifier();
        Flatfile.requireSafeName(identifier, "identifier", config);
        String directory = data.dir();
        if (directory.isEmpty()) {
            return new File(this.file, identifier + config.dataFileExtension());
        } else {
            var segments = directory.split("/");
            for (String subdir : segments) {
                Flatfile.requireSafeName(subdir, "directory", config);
            }

            File file = this.file;
            for (String subdir : segments) {
                file = new File(file, subdir);
                if (file.mkdir()) {
                    AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Creating new directory {} for {}", subdir, config.name());
                }
            }

            return new File(file, identifier + config.dataFileExtension());
        }
    }

    /**
     * Checks that a name from data can be one part of a path in the data directory. It must not be empty, must not
     * be {@code .} or {@code ..}, and must not contain a path separator, a drive colon or a null character, so that
     * the path cannot leave the data directory.
     *
     * @param name the name of a file or directory
     * @return {@code true} if the name is safe
     */
    static boolean isSafeName(String name) {
        return name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf(':') < 0 && name.indexOf('\0') < 0;
    }

    /**
     * Throws if a name from data cannot be one part of a path in the data directory. See {@link #isSafeName(String)}.
     *
     * @param name the name of a file or directory
     * @param kind what the name is, for the error message
     * @param config the config of the data, for the error message
     * @throws IllegalArgumentException if the name is not safe
     */
    private static void requireSafeName(String name, String kind, Config<?> config) {
        if (!Flatfile.isSafeName(name)) {
            throw new IllegalArgumentException("The " + kind + " \"" + name + "\" of an instance of " + config.name() + " cannot be used in a file path");
        }
    }

    /**
     * Goes through the directory and its subdirectories to move stale copies of instances that are in memory under
     * another file name, for example after a rename, to the error bin. Only files with the data file extension of the
     * config are moved. Hidden files and temporary files stay. A file that reads but whose instance is not in memory
     * stays, because the instance can have been evicted. A file that does not read stays as it is, so that a person
     * can fix it. Each move checks again that no instance in memory uses the file name.
     *
     * @param config the config of the data
     * @param file the directory to clean
     * @param <T> the configuration type
     */
    private <T extends Configuration> void cleanFolder(Config<T> config, File file) {
        this.cleanFolder(config, file, Flatfile.loadedFileNames(config), new AtomicLong(Settings.get().getDataSaveDelay()));
    }

    /**
     * Goes through the directory and its subdirectories to move the stale data files that are not in the set of
     * loaded file names to the error bin.
     *
     * @param config the config of the data
     * @param file the directory to clean
     * @param loaded the file names of the instances in memory
     * @param delay the delay of the next removal in milliseconds. Each removal adds the data save delay to it.
     * @param <T> the configuration type
     */
    private <T extends Configuration> void cleanFolder(Config<T> config, File file, Set<String> loaded, AtomicLong delay) {
        if (!this.isServerAlive()) {
            return;
        }

        var extension = config.dataFileExtension();
        var dir = file.listFiles();
        if (dir != null) {
            for (var f : dir) {
                var name = f.getName();
                if (f.isFile() && !name.startsWith(".") && name.endsWith(extension) && !loaded.contains(name) && !this.failedFiles.contains(f.getAbsolutePath())) {
                    Atlantis.THREAD_POOL.schedule(() -> {
                        if (!this.isServerAlive() || !f.isFile() || this.failedFiles.contains(f.getAbsolutePath()) || Flatfile.loadedFileNames(config).contains(name) || !Flatfile.isRemovable(config, f)) {
                            return;
                        }

                        if (this.moveToBin(config, f)) {
                            AtlantisLogger.debug("Moved the stale copy {} of an instance of {} to the error bin", name, config.name());
                        } else {
                            AtlantisLogger.error("Failed to move the stale copy {} of an instance of {} to the error bin", name, config.name());
                        }
                    }, delay.getAndAdd(Settings.get().getDataSaveDelay()));
                } else if (f.isDirectory()) {
                    this.cleanFolder(config, f, loaded, delay);
                }
            }
        }
    }

    /**
     * Checks if the cleanup can move the file to the error bin. It can if the file holds an instance whose UUID is in
     * memory under another file name. An instance that is in use can have a new file name that is not saved yet, so its
     * old file stays. Its save removes it.
     *
     * @param config the config of the data
     * @param file the data file
     * @param <T> the configuration type
     * @return {@code false} if the file does not read, or if its instance is not in memory
     */
    private static <T extends Configuration> boolean isRemovable(Config<T> config, File file) {
        T read;
        try {
            read = Flatfile.parse(config, file);
        } catch (Exception e) {
            return false;
        }

        var uuid = ((Data) read).uuid();
        var loaded = config.uuidDataMap().get(uuid);
        return loaded != null && !config.isInUse(uuid) && !config.filename((Data) loaded).equals(file.getName());
    }

    /**
     * Gets the file names of the data instances in memory. The names use the data file extension of the config.
     *
     * @param config the config of the data
     * @param <T> the configuration type
     * @return the file names
     */
    private static <T extends Configuration> Set<String> loadedFileNames(Config<T> config) {
        var names = new HashSet<String>();
        for (var data : config.uuidDataMap().values()) {
            if (data != null) {
                names.add(config.filename((Data) data));
            }
        }
        return names;
    }

    /**
     * Moves the file to the error bin.
     *
     * @param config the config of the data
     * @param file the file to delete
     * @param <T> the configuration type
     */
    private <T extends Configuration> void deleteFile(Config<T> config, File file) {
        if (!this.isServerAlive()) {
            return;
        }

        if (file.isFile()) {
            if (this.moveToBin(config, file)) {
                AtlantisLogger.debug("Deleted instance of {} {}", config.name(), file.getName());
            } else {
                AtlantisLogger.error("Failed to delete instance of {} {}", config.name(), file.getName());
            }
        }
    }

    /**
     * @return the {@code bin} directory in the config directory of Atlantis
     */
    private static File errorBin() {
        return new File(AtlantisConfig.dirOf(Atlantis.ID), "bin");
    }

    /**
     * Moves the file to the error bin with the {@code .backup} extension. The new name holds the owner and key of the
     * config, and a number if the name is already used.
     *
     * @param config the config of the data
     * @param file the file to move
     * @param <T> the configuration type
     * @return {@code true} if the move was successful
     */
    private <T extends Configuration> boolean moveToBin(Config<T> config, File file) {
        var errorBin = Flatfile.errorBin();
        if (!errorBin.exists()) {
            if (errorBin.mkdirs()) {
                AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Creating new directory for error bin");
            }
        }

        var i = 1;
        var dest = new File(errorBin, file.getName() + "_" + config.owner() + "_" + config.key() + BACKUP_EXT);
        while (dest.exists()) {
            dest = new File(errorBin, file.getName() + "_" + config.owner() + "_" + config.key() + "(" + i++ + ")" + BACKUP_EXT);
        }

        return file.renameTo(dest);
    }

    /**
     * Reads all data files of a directory for a full read.
     *
     * @param <T> the configuration type
     */
    private final class FolderSource<T extends Configuration> implements FullReads.Source<T> {

        private final Config<T> config;
        private final File dir;
        private final Set<String> names;
        private final boolean cleans;
        private final Map<File, String> broken = new LinkedHashMap<>();
        private final Map<UUID, File> files = new HashMap<>();
        private final Set<File> readable = new HashSet<>();
        private final Set<File> refused = new HashSet<>();
        private Set<String> failedBefore = Set.of();

        /**
         * Creates the source.
         *
         * @param config the config of the data
         * @param dir the directory to read
         * @param names the file names of the instances that were in memory before the read
         * @param cleans removes stale files after the read
         */
        FolderSource(Config<T> config, File dir, Set<String> names, boolean cleans) {
            this.config = config;
            this.dir = dir;
            this.names = names;
            this.cleans = cleans;
        }

        /**
         * Parses each file. If two files hold an instance with the same UUID, the newer file wins. The cleanup after the
         * read removes the other file. Instances from files whose name matches their identifier come first, so that such an
         * instance keeps its file when an instance from another file has the same identifier.
         *
         * @param read receives the instances
         * @throws IOException if a directory cannot be read, or if the server is no longer alive
         */
        @Override
        public void collect(FullRead<T> read) throws IOException {
            this.failedBefore = this.config.readFailures().keySet();
            var parsed = new ArrayList<ParsedFile<T>>();
            Flatfile.this.parseAll(this.config, this.dir, parsed, this.broken);
            parsed.sort(Comparator.comparing(file -> !file.named()));

            for (var file : parsed) {
                this.readable.add(file.file().getAbsoluteFile());
                var uuid = file.instance().uuid();
                var earlier = this.files.get(uuid);
                if (earlier == null || file.file().lastModified() > earlier.lastModified()) {
                    this.files.put(uuid, file.file());
                    read.add(file.instance());
                }
            }

            this.files.forEach((uuid, file) -> Flatfile.this.lastFiles.compute(uuid, (key, last) -> last == null || !last.isFile() ? file.getAbsoluteFile() : last));
            this.broken.forEach((file, message) -> read.add(new FullRead.BrokenRow(Flatfile.relativePath(this.config, file), Flatfile.this.uuidOf(file), message)));
        }

        /**
         * Counts the file of the instance as one that failed to read, so that the other files still load.
         *
         * @param data the instance
         * @param error the error of the listener
         * @return the broken file
         */
        @Override
        public FullRead.BrokenRow refuse(T data, Throwable error) {
            var file = this.files.get(data.uuid());
            StorageTasks.rethrowFatal(error);

            var message = StorageTasks.messageOf(error);
            this.readable.remove(file.getAbsoluteFile());
            this.refused.add(file);
            this.broken.put(file, message);
            return new FullRead.BrokenRow(Flatfile.relativePath(this.config, file), data.uuid(), message);
        }

        /**
         * Records the failure with the path of the directory.
         *
         * @param message the error
         */
        @Override
        public void fail(String message) {
            this.config.recordReadFailure(Flatfile.relativePath(this.config, this.dir), message);
        }

        /**
         * Forgets the failures that ended, records the files that did not read, writes the instances whose file name is new,
         * and removes stale files.
         *
         * @param merged what the read did
         * @return the number of files that did not read
         */
        @Override
        public int finish(FullRead.Result<T> merged) {
            this.config.clearReadFailure(Flatfile.relativePath(this.config, this.dir));
            for (var path : this.failedBefore) {
                var file = AtlantisConfig.dirOf(this.config.owner()).toPath().resolve(path).toFile().getAbsoluteFile();
                if (this.readable.contains(file) || !file.exists()) {
                    Flatfile.this.forgetFailure(this.config, file);
                }
            }

            var unchanged = new HashSet<String>();
            merged.broken().forEach(row -> unchanged.add(row.path()));

            var failed = 0;
            for (var entry : this.broken.entrySet()) {
                var file = entry.getKey();
                if (unchanged.contains(Flatfile.relativePath(this.config, file)) || this.refused.contains(file) || this.isUnreadable(file)) {
                    Flatfile.this.failInstance(this.config, file, entry.getValue());
                    failed++;
                }
            }

            for (var data : merged.loaded()) {
                if (!this.names.isEmpty() && !this.names.contains(this.config.filename((Data) data))) {
                    Flatfile.this.writeSpecific(this.config, data);
                }
            }

            if (this.cleans) {
                Flatfile.this.cleanFolder(this.config, this.dir);
            }

            return failed;
        }

        /**
         * Checks if a file that did not read, and whose instance this server changed since then, still does not read.
         *
         * @param file the file
         * @return {@code false} if a write or a delete replaced or removed the file
         */
        private boolean isUnreadable(File file) {
            try {
                Flatfile.parse(this.config, file);
                return false;
            } catch (Throwable e) {
                StorageTasks.rethrowFatal(e);
                return file.exists();
            }
        }

        /**
         * Reads the file of the last write of the instance. It holds the lock of the instance, so that a delete that runs
         * cannot remove the file between the read and the put.
         *
         * @param uuid the UUID of the instance
         * @return a future of the instance, or of {@code null} if it has no file
         */
        @Override
        public CompletableFuture<T> readAgain(UUID uuid) {
            var result = new CompletableFuture<T>();
            StorageTasks.guardedRead(result, "read an instance of " + this.config.name(), () -> {
                var instance = Flatfile.this.instances.lockOf(uuid.toString());
                instance.lock();
                try {
                    var file = Flatfile.this.lastFiles.get(uuid);
                    result.complete(file == null || !file.isFile() ? null : this.readFile(file));
                } catch (ReadFailureException e) {
                    result.completeExceptionally(e);
                } finally {
                    instance.unlock();
                }
            }).run();

            return result;
        }

        /**
         * Reads a data file and puts its instance in memory.
         *
         * @param file the file
         * @return the instance in memory
         * @throws ReadFailureException if the file does not read
         */
        private T readFile(File file) {
            T data;
            try {
                data = Flatfile.parse(this.config, file);
            } catch (IOException | RuntimeException e) {
                throw Flatfile.this.failInstance(this.config, file, StorageTasks.messageOf(e));
            }

            return Flatfile.this.putRead(this.config, data);
        }
    }

    /**
     * The content of a data instance at the start of a write.
     *
     * @param json the serialized instance
     * @param ticket the ticket from {@link StorageTasks.Sequencer#ticket()}, taken before the instance was serialized
     * @param insertOnly refuses to replace a file, because the file was not known at that time (see
     *     {@link RowStates#canReplace})
     */
    private record Snapshot(String json, long ticket, boolean insertOnly) {}

    /**
     * A data file that a full read parsed, and its instance.
     *
     * @param file the file
     * @param instance the instance that the file holds
     * @param named {@code true} if the name of the file is the file name of the instance
     * @param <T> the configuration type
     */
    private record ParsedFile<T>(File file, T instance, boolean named) {}
}

package de.waterdu.atlantis.level.runtime;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.spec.StorageMode;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stores the runtime levels of a world in {@code <world>/atlantis/runtime_levels.json}. It holds the levels that are
 * live, the definitions of persistent levels, so that they can be created again after a restart, and the keys of
 * removed levels, so that players who logged out in a removed level can be moved to the spawn
 * when they log in. The file is in the world folder, because runtime levels belong to a world. Each change is written
 * at once, through a temporary file that replaces the old file.
 */
final class RuntimeLevelStore {

    /**
     * The name of the file in the Atlantis folder of the world.
     */
    static final String FILE_NAME = "runtime_levels.json";

    private final Path file;
    private boolean broken;
    private boolean blocked;
    private boolean renameFailed;
    private final Map<String, Live> live = new LinkedHashMap<>();
    private final Map<String, Long> removed = new LinkedHashMap<>();
    private final Map<String, Definition> persistent = new LinkedHashMap<>();

    /**
     * Creates an empty store for a file.
     *
     * @param file the path of the file
     */
    private RuntimeLevelStore(Path file) {
        this.file = file;
    }

    /**
     * A level that was live when the file was last written.
     *
     * @param storage the storage mode of the level
     * @param directory the folder of the level data
     * @param created the time of creation, in milliseconds since the epoch
     */
    record Live(StorageMode storage, String directory, long created) {}

    /**
     * The stored spec of a persistent level.
     *
     * @param generator the key of the registered chunk generator
     * @param args the arguments for the chunk generator function
     * @param dimensionType the key of the dimension type
     * @param worldBorderSize the diameter of the world border of the level, or {@code null} to follow the overworld
     * @param owner the ID of the mod or addon that owns the level
     * @param expiresAt the time when the level expires, in milliseconds since the epoch, or {@code null} for never
     * @param deleteFilesOnExpiry {@code true} to move the files of the level to the trash when it expires
     * @param autoRecreate {@code true} to create the level again when the server starts
     * @param tiedToOwner {@code true} if the level is removed with the addon that owns it
     */
    record Definition(String generator, List<String> args, String dimensionType, @Nullable Double worldBorderSize, String owner, @Nullable Long expiresAt, boolean deleteFilesOnExpiry, boolean autoRecreate, boolean tiedToOwner) {

        /**
         * Creates the definition with a copy of the arguments.
         *
         * @param generator the key of the registered chunk generator
         * @param args the arguments for the chunk generator function
         * @param dimensionType the key of the dimension type
         * @param worldBorderSize the diameter of the world border of the level, or {@code null}
         * @param owner the ID of the mod or addon that owns the level
         * @param expiresAt the time when the level expires, in milliseconds since the epoch, or {@code null}
         * @param deleteFilesOnExpiry {@code true} to move the files of the level to the trash when it expires
         * @param autoRecreate {@code true} to create the level again when the server starts
         * @param tiedToOwner {@code true} if the level is removed with the addon that owns it
         */
        Definition {
            args = List.copyOf(args);
        }

        /**
         * Converts the definition to JSON.
         *
         * @return the JSON object of the definition
         */
        JsonObject toJson() {
            var json = new JsonObject();
            json.addProperty("generator", this.generator);
            var argsJson = new JsonArray();
            this.args.forEach(argsJson::add);
            json.add("args", argsJson);
            json.addProperty("dimension_type", this.dimensionType);

            if (this.worldBorderSize != null) {
                json.addProperty("world_border_size", this.worldBorderSize);
            }

            json.addProperty("owner", this.owner);

            if (this.expiresAt != null) {
                json.addProperty("expires_at", this.expiresAt);
            }

            json.addProperty("delete_files_on_expiry", this.deleteFilesOnExpiry);
            json.addProperty("auto_recreate", this.autoRecreate);
            json.addProperty("tied_to_owner", this.tiedToOwner);

            return json;
        }

        /**
         * Reads a definition from JSON. A definition that was written before {@code tied_to_owner} existed is tied to
         * its owner if it is not created again at startup.
         *
         * @param json the JSON object of the definition
         * @return the definition
         */
        static Definition fromJson(JsonObject json) {
            var args = new ArrayList<String>();
            json.getAsJsonArray("args").forEach(arg -> args.add(arg.getAsString()));
            var autoRecreate = !json.has("auto_recreate") || json.get("auto_recreate").getAsBoolean();
            return new Definition(
                    json.get("generator").getAsString(),
                    args,
                    json.get("dimension_type").getAsString(),
                    json.has("world_border_size") ? json.get("world_border_size").getAsDouble() : null,
                    json.get("owner").getAsString(),
                    json.has("expires_at") ? json.get("expires_at").getAsLong() : null,
                    json.has("delete_files_on_expiry") && json.get("delete_files_on_expiry").getAsBoolean(),
                    autoRecreate,
                    json.has("tied_to_owner") ? json.get("tied_to_owner").getAsBoolean() : !autoRecreate
            );
        }
    }

    /**
     * Loads the store from the file. A file that cannot be read is renamed with the suffix {@code .broken-<time>} and
     * the store starts empty. The file is never deleted. If the rename fails, nothing is saved until it works.
     *
     * @param file the path of the file
     * @return the loaded store
     */
    static RuntimeLevelStore load(Path file) {
        var store = new RuntimeLevelStore(file);
        if (!Files.exists(file)) {
            return store;
        }

        try {
            var root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.has("live")) {
                for (var entry : root.getAsJsonObject("live").entrySet()) {
                    var value = entry.getValue().getAsJsonObject();
                    store.live.put(entry.getKey(), new Live(StorageMode.valueOf(value.get("storage").getAsString()), value.get("directory").getAsString(), value.get("created").getAsLong()));
                }
            }

            if (root.has("persistent")) {
                for (var entry : root.getAsJsonObject("persistent").entrySet()) {
                    store.persistent.put(entry.getKey(), Definition.fromJson(entry.getValue().getAsJsonObject()));
                }
            }

            if (root.has("removed")) {
                for (var entry : root.getAsJsonObject("removed").entrySet()) {
                    store.removed.put(entry.getKey(), entry.getValue().getAsLong());
                }
            }
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Cannot read " + file + ". Runtime levels start with an empty store.", e);
            store.live.clear();
            store.persistent.clear();
            store.removed.clear();
            store.broken = true;
            store.blocked = true;
            store.setBrokenFileAside();
        }

        return store;
    }

    /**
     * Checks if the file could not be read when the store was loaded.
     *
     * @return {@code true} if the store started empty because of a broken file
     */
    boolean wasBroken() {
        return this.broken;
    }

    /**
     * Records a level as live while it is created. An earlier removal of its key stays recorded until
     * {@link #markCreated(String)}, so that a failed creation does not forget it.
     *
     * @param key the level id
     * @param storage the storage mode of the level
     * @param directory the folder of the level data
     */
    synchronized void markLive(String key, StorageMode storage, Path directory) {
        this.live.put(key, new Live(storage, directory.toString(), System.currentTimeMillis()));
        this.save();
    }

    /**
     * Forgets an earlier removal of a key after a level with the key was created.
     *
     * @param key the level id
     */
    synchronized void markCreated(String key) {
        if (this.removed.remove(key) != null) {
            this.save();
        }
    }

    /**
     * Records a level as removed.
     *
     * @param key the level id
     */
    synchronized void markRemoved(String key) {
        this.live.remove(key);
        this.removed.put(key, System.currentTimeMillis());
        this.save();
    }

    /**
     * Forgets a level that was recorded as live but never became part of the server, for example because its
     * creation failed.
     *
     * @param key the level id
     */
    synchronized void forget(String key) {
        if (this.live.remove(key) != null) {
            this.save();
        }
    }

    /**
     * Checks if a key belongs to a removed runtime level.
     *
     * @param key the level id
     * @return {@code true} if the key is in the list of removed levels
     */
    synchronized boolean isRemoved(String key) {
        return this.removed.containsKey(key);
    }

    /**
     * Gets the levels that were live when the file was last written.
     *
     * @return a copy of the live levels, by level id
     */
    synchronized Map<String, Live> live() {
        return Map.copyOf(this.live);
    }

    /**
     * Stores or replaces the definition of a persistent level. If nothing can be saved because of a broken file, each
     * call logs an error.
     *
     * @param key the level id
     * @param definition the definition
     */
    synchronized void putDefinition(String key, Definition definition) {
        this.persistent.put(key, definition);
        this.save();

        if (this.blocked) {
            AtlantisLogger.error("The persistent runtime level {} is not stored, because the broken file {} cannot be renamed. The next start does not know the level. Rename or remove the file.", key, this.file);
        }
    }

    /**
     * Removes the definition of a persistent level, so that it is not created again at the next start.
     *
     * @param key the level id
     */
    synchronized void removeDefinition(String key) {
        if (this.persistent.remove(key) != null) {
            this.save();
        }
    }

    /**
     * Gets the definition of a persistent level.
     *
     * @param key the level id
     * @return the definition, or {@code null} if there is none
     */
    synchronized @Nullable Definition definition(String key) {
        return this.persistent.get(key);
    }

    /**
     * Gets the definitions of the persistent levels.
     *
     * @return a copy of the definitions, by level id
     */
    synchronized Map<String, Definition> definitions() {
        return Map.copyOf(this.persistent);
    }

    /**
     * Gets the removed levels.
     *
     * @return a copy of the removed level ids, with the time of removal in milliseconds since the epoch
     */
    synchronized Map<String, Long> removed() {
        return Map.copyOf(this.removed);
    }

    /**
     * Moves every level that is still recorded as live to the removed levels. The server calls this when it starts,
     * because no runtime level is live at that time. A persistent level that still has a definition is not moved,
     * because it stays live at a normal stop and is created again.
     *
     * @return the number of levels that were moved and are not persistent, which shows that the server did not stop
     *     normally
     */
    synchronized int markLeftoversRemoved() {
        if (this.live.isEmpty()) {
            return 0;
        }

        var count = (int) this.live.values().stream().filter(live -> live.storage().isTemporary()).count();
        var now = System.currentTimeMillis();
        this.live.forEach((key, live) -> {
            if (live.storage() != StorageMode.PERSISTENT || !this.persistent.containsKey(key)) {
                this.removed.put(key, now);
            }
        });

        this.live.clear();
        this.save();
        return count;
    }

    /**
     * Forgets removed levels that were removed longer ago than the retention.
     *
     * @param retention how long a removed key is kept
     * @return the number of keys that were forgotten
     */
    synchronized int pruneRemoved(Duration retention) {
        var limit = System.currentTimeMillis() - retention.toMillis();
        var before = this.removed.size();
        this.removed.values().removeIf(time -> time < limit);
        var pruned = before - this.removed.size();
        if (pruned > 0) {
            this.save();
        }

        return pruned;
    }

    /**
     * Converts the store to JSON.
     *
     * @return the JSON object of the store
     */
    private JsonElement toJson() {
        var root = new JsonObject();
        var liveJson = new JsonObject();
        this.live.forEach((key, value) -> {
            var entry = new JsonObject();
            entry.addProperty("storage", value.storage().name());
            entry.addProperty("directory", value.directory());
            entry.addProperty("created", value.created());
            liveJson.add(key, entry);
        });

        root.add("live", liveJson);
        var persistentJson = new JsonObject();
        this.persistent.forEach((key, definition) -> persistentJson.add(key, definition.toJson()));
        root.add("persistent", persistentJson);
        var removedJson = new JsonObject();
        this.removed.forEach(removedJson::addProperty);
        root.add("removed", removedJson);

        return root;
    }

    /**
     * Renames the file that could not be read, so that a save does not replace it. The first failure is logged as an
     * error. A file that is gone needs no rename.
     *
     * @return {@code true} if the store can be saved
     */
    private boolean setBrokenFileAside() {
        var target = this.file.resolveSibling(this.file.getFileName() + ".broken-" + System.currentTimeMillis());
        try {
            if (Files.exists(this.file)) {
                Files.move(this.file, target);
                AtlantisLogger.warn("Renamed the broken file {} to {}", this.file, target.getFileName());
            }

            this.blocked = false;
        } catch (IOException e) {
            if (!this.renameFailed) {
                this.renameFailed = true;
                AtlantisLogger.error("Cannot rename the broken file " + this.file + ". Runtime levels are not saved until it is renamed or removed.", e);
            }
        }
        return !this.blocked;
    }

    /**
     * Writes the store to a temporary file, then moves it over the file. A failure is logged, and the store in memory
     * stays correct. A broken file that could not be renamed is never replaced: the rename is tried again first.
     */
    private void save() {
        if (this.blocked && !this.setBrokenFileAside()) {
            return;
        }

        try {
            Files.createDirectories(this.file.getParent());
            var temporary = this.file.resolveSibling(this.file.getFileName() + ".tmp");
            Files.writeString(temporary, new GsonBuilder().setPrettyPrinting().create().toJson(this.toJson()), StandardCharsets.UTF_8);

            try {
                Files.move(temporary, this.file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, this.file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            AtlantisLogger.error("Cannot write " + this.file, e);
        }
    }
}

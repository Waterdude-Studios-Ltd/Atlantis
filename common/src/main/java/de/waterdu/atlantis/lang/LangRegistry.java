package de.waterdu.atlantis.lang;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads and holds the texts of each owner, a mod or an addon, by their paths. Each owner has an immutable map that a
 * write replaces whole, so that a reader on any thread sees one complete set of texts.
 * <p>
 * A load reads the defaults from the lang file of the owner's jar, merges them with the owner file
 * {@code config/<owner>/lang.toml}, and writes the owner file and the defaults record
 * {@code config/<owner>/.lang.defaults.json} again. Loads, reloads, changes and saves run one at a time. Each of them
 * builds the new state of the owner completely and puts it in one write.
 */
public final class LangRegistry {

    private static final Map<String, Loaded> OWNERS = new ConcurrentHashMap<>();
    private static final Set<String> OLD_FILES_LOGGED = ConcurrentHashMap.newKeySet();
    private static final Map<String, @Nullable Loaded> BEFORE_TESTING = new HashMap<>();
    private static final Type RECORD_TYPE = TypeToken.getParameterized(Map.class, String.class, Message.class).getType();
    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(Message.class, new Message.TypeAdapter())
            .disableHtmlEscaping()
            .setPrettyPrinting()
            .create();
    private static final String TEMPORARY_SUFFIX = ".tmp";
    private static final Duration TEMPORARY_MAX_AGE = Duration.ofDays(1);

    private LangRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Loads the texts of an owner. Reads the defaults from the lang file of the jar, then reads and merges the owner
     * file, and writes the owner file and the defaults record. If the lang file is not valid TOML, logs an error and
     * does not change the owner. If the owner file is not valid TOML, keeps the texts that the owner had, or uses the
     * defaults, does not write a file, and refuses {@link #save(String)} until a {@link #reload(String)} reads the file.
     *
     * @param owner the mod or addon ID
     * @param defaults the content of the lang file of the jar, in UTF-8
     */
    public static synchronized void load(String owner, byte[] defaults) {
        LangFile file;
        try {
            file = LangFile.parse(new String(defaults, StandardCharsets.UTF_8));
        } catch (LangFile.ParseException e) {
            AtlantisLogger.error("Could not read the lang file of {}: {}", owner, e.getMessage());
            return;
        }

        file.problems().forEach(problem -> AtlantisLogger.warn("The lang file of {}: {}", owner, problem));
        OWNERS.put(owner, apply(owner, file.entries(), OWNERS.get(owner)));
    }

    /**
     * Reads the owner file of an owner again, and merges it with the defaults that the owner has.
     *
     * @param owner the mod or addon ID
     * @return {@code true} if the owner file was read, {@code false} if the owner is not loaded or the owner file is
     *     not valid TOML
     */
    public static synchronized boolean reload(String owner) {
        var loaded = OWNERS.get(owner);
        if (loaded == null) {
            return false;
        }

        var next = apply(owner, loaded.defaults(), loaded);
        OWNERS.put(owner, next);

        return !next.readFailed();
    }

    /**
     * Checks if the texts of an owner are loaded.
     *
     * @param owner the mod or addon ID
     * @return {@code true} if a lang file of the owner was loaded and the owner was not removed
     */
    public static boolean isLoaded(String owner) {
        return OWNERS.containsKey(owner);
    }

    /**
     * Gets the error of the last read of the owner file of an owner. A read that is successful clears it.
     *
     * @param owner the mod or addon ID
     * @return the error, or {@code null} if the owner is not loaded or the last read of its owner file was successful
     */
    public static @Nullable String readError(String owner) {
        var loaded = OWNERS.get(owner);
        return loaded == null ? null : loaded.readError();
    }

    /**
     * Gets the loaded text of a path. Do not change the message that this method gives.
     *
     * @param owner the mod or addon ID
     * @param path the path of the text, such as {@code gym.doesnt_exist}
     * @return the text, or {@code null} if the owner has no loaded text at the path
     */
    public static @Nullable Message message(String owner, String path) {
        var loaded = OWNERS.get(owner);
        return loaded == null ? null : loaded.texts().get(path);
    }

    /**
     * Gets every text of an owner, the three prefixes included. A path that has no loaded text gives its default.
     *
     * @param owner the mod or addon ID
     * @return a new map of a copy of each text by path, in the order of the defaults. It is empty if the owner is not
     *     loaded.
     */
    public static SequencedMap<String, Message> entries(String owner) {
        var loaded = OWNERS.get(owner);
        return loaded == null ? new LinkedHashMap<>() : entries(loaded);
    }

    /**
     * Changes one text of an owner. The change applies at once, and {@link #save(String)} writes it to the owner file.
     *
     * @param owner the mod or addon ID
     * @param path the path of the text
     * @param message the new text. The registry keeps a copy.
     * @throws IllegalArgumentException if the owner is not loaded, or its defaults have no text at the path
     */
    public static synchronized void set(String owner, String path, Message message) {
        var loaded = OWNERS.get(owner);
        if (loaded == null) {
            throw new IllegalArgumentException("The texts of " + owner + " are not loaded.");
        }

        if (!loaded.defaults().containsKey(path)) {
            throw new IllegalArgumentException(owner + " has no text " + path + ".");
        }

        var texts = new HashMap<>(loaded.texts());
        texts.put(path, LangMerge.copy(message));
        OWNERS.put(owner, new Loaded(loaded.defaults(), Map.copyOf(texts), loaded.readError()));
    }

    /**
     * Writes the owner file and the defaults record of an owner from its current texts. Does not write if the last
     * read of the owner file failed, so that the broken file is not lost.
     *
     * @param owner the mod or addon ID
     * @return {@code true} if both files were written, {@code false} if the owner is not loaded, the last read of its
     *     owner file failed, or a write failed
     */
    public static synchronized boolean save(String owner) {
        var loaded = OWNERS.get(owner);
        if (loaded == null) {
            AtlantisLogger.warn("Could not save the lang file of {}: its texts are not loaded.", owner);
            return false;
        }

        if (loaded.readFailed()) {
            AtlantisLogger.error("Did not save {}: it could not be read. Fix the file and reload the texts of {} first.", directory(owner).resolve(LangFile.OWNER_FILE), owner);
            return false;
        }

        var defaults = loaded.defaults();
        var texts = entries(loaded);
        var changed = new LinkedHashSet<String>();
        texts.forEach((path, text) -> {
            if (!LangMerge.same(text, defaults.get(path))) {
                changed.add(path);
            }
        });

        return write(owner, texts, defaults, changed);
    }

    /**
     * Sets the texts of an owner without a lang file. The texts are also the defaults of the owner.
     *
     * @param owner the mod or addon ID
     * @param texts the texts by path. The registry keeps an unmodifiable copy.
     */
    static void putForTesting(String owner, Map<String, Message> texts) {
        OWNERS.put(owner, new Loaded(new LinkedHashMap<>(texts), Map.copyOf(texts), null));
    }

    /**
     * Replaces one text of an owner for a unit test. The first replacement for an owner keeps its state from before,
     * which {@link #restoreForTesting(String)} puts back. If the owner is not loaded, it gets only this text, and its
     * other entries give their defaults.
     *
     * @param owner the mod or addon ID
     * @param path the path of the text
     * @param message the text to use. The registry keeps a copy.
     */
    @ApiStatus.Internal
    public static synchronized void setForTesting(String owner, String path, Message message) {
        var loaded = OWNERS.get(owner);
        if (!BEFORE_TESTING.containsKey(owner)) {
            BEFORE_TESTING.put(owner, loaded);
        }

        var texts = new HashMap<String, Message>(loaded == null ? Map.of() : loaded.texts());
        texts.put(path, LangMerge.copy(message));
        var defaults = loaded == null ? new LinkedHashMap<String, Message>() : loaded.defaults();
        OWNERS.put(owner, new Loaded(defaults, Map.copyOf(texts), loaded == null ? null : loaded.readError()));
    }

    /**
     * Puts back the state of an owner from before its first {@link #setForTesting(String, String, Message)}. It does
     * nothing if no text of the owner was replaced.
     *
     * @param owner the mod or addon ID
     */
    @ApiStatus.Internal
    public static synchronized void restoreForTesting(String owner) {
        if (!BEFORE_TESTING.containsKey(owner)) {
            return;
        }

        var before = BEFORE_TESTING.remove(owner);
        if (before == null) {
            OWNERS.remove(owner);
            return;
        }

        OWNERS.put(owner, before);
    }

    /**
     * Gets the current texts of an owner, so that a caller can read more than one text of the same set.
     *
     * @param owner the mod or addon ID
     * @return the unmodifiable texts by path, or {@code null} if the owner has none. Do not change the messages.
     */
    static @Nullable Map<String, Message> texts(String owner) {
        var loaded = OWNERS.get(owner);
        return loaded == null ? null : loaded.texts();
    }

    /**
     * Removes the texts and the defaults of an owner.
     *
     * @param owner the mod or addon ID
     * @return the number of texts that were removed
     */
    public static synchronized int remove(String owner) {
        var loaded = OWNERS.remove(owner);
        return loaded == null ? 0 : loaded.texts().size();
    }

    /**
     * Counts the texts of an owner.
     *
     * @param owner the mod or addon ID
     * @return the number of texts, or {@code 0} if the owner has none
     */
    public static int countOwnedBy(String owner) {
        var loaded = OWNERS.get(owner);
        return loaded == null ? 0 : loaded.texts().size();
    }

    /**
     * Removes the texts and the defaults of all owners.
     */
    public static synchronized void clearForTesting() {
        OWNERS.clear();
        BEFORE_TESTING.clear();
    }

    /**
     * Gets every text of a state, the three prefixes included. A path that has no text gives its default.
     *
     * @param loaded the state of an owner
     * @return a new map of a copy of each text by path, in the order of the defaults
     */
    private static SequencedMap<String, Message> entries(Loaded loaded) {
        var entries = new LinkedHashMap<String, Message>();
        for (var entry : loaded.defaults().entrySet()) {
            var text = loaded.texts().get(entry.getKey());
            entries.put(entry.getKey(), LangMerge.copy(text == null ? entry.getValue() : text));
        }

        return entries;
    }

    /**
     * Reads the owner file, merges it with the defaults, and writes the owner file and the defaults record. If the
     * owner file is not valid TOML, keeps the texts of the previous state, or uses the defaults, and writes nothing.
     *
     * @param owner the mod or addon ID
     * @param defaults the default of each text, in the order of the lang file
     * @param previous the current state of the owner, or {@code null} if the owner is not loaded
     * @return the new state of the owner
     */
    private static Loaded apply(String owner, SequencedMap<String, Message> defaults, @Nullable Loaded previous) {
        var directory = directory(owner);
        var ownerFile = directory.resolve(LangFile.OWNER_FILE);
        SequencedMap<String, Message> ownerTexts = null;
        try {
            var file = LangFile.parse(Files.readString(ownerFile, StandardCharsets.UTF_8));
            file.problems().forEach(problem -> AtlantisLogger.info("{}: {}", ownerFile, problem));
            ownerTexts = file.entries();
        } catch (NoSuchFileException e) {
            logOldFile(owner, directory, ownerFile);
        } catch (IOException | LangFile.ParseException e) {
            var error = readError(e);
            AtlantisLogger.error("Could not read {}, so the texts of {} did not change: {}", ownerFile, owner, error);
            return new Loaded(defaults, previous == null ? Map.copyOf(defaults) : previous.texts(), error);
        }

        var result = LangMerge.merge(defaults, ownerTexts, readRecord(directory.resolve(LangFile.DEFAULTS_RECORD)));
        result.unknown().forEach(path -> AtlantisLogger.info("{}: Removed {}, because {} has no text with that path.", ownerFile, path, owner));
        result.extraPlaceholders().forEach((path, names) -> AtlantisLogger.warn("{}: {} has placeholders that {} does not fill: %{}%", ownerFile, path, owner, String.join("%, %", names)));
        write(owner, result.merged(), defaults, result.changed());

        return new Loaded(defaults, Map.copyOf(result.merged()), null);
    }

    /**
     * Gives the error message of a failed read of an owner file.
     *
     * @param e the exception of the read
     * @return the message of a TOML error, a message that tells that the file is not valid UTF-8, or the exception
     *     with its class
     */
    private static String readError(Exception e) {
        if (e instanceof LangFile.ParseException) {
            return e.getMessage();
        }

        if (e instanceof CharacterCodingException) {
            return "The file is not valid UTF-8. Save it as UTF-8.";
        }

        return e.toString();
    }

    /**
     * Logs once for each owner that the old owner file {@code lang.json} is no longer read, if it exists.
     *
     * @param owner the mod or addon ID
     * @param directory the config directory of the owner
     * @param ownerFile the new owner file
     */
    private static void logOldFile(String owner, Path directory, Path ownerFile) {
        var oldFile = directory.resolve(LangFile.OLD_OWNER_FILE);
        if (Files.exists(oldFile) && OLD_FILES_LOGGED.add(owner)) {
            AtlantisLogger.info("{} is no longer read. The texts of {} are now in {}.", oldFile, owner, ownerFile);
        }
    }

    /**
     * Reads the defaults record. A record that cannot be read is logged as a warning and not used.
     *
     * @param record the path of the record
     * @return the recorded default of each path, or {@code null} if there is no record or it cannot be read
     */
    private static @Nullable Map<String, Message> readRecord(Path record) {
        if (!Files.exists(record)) {
            return null;
        }

        try {
            var json = JsonParser.parseString(Files.readString(record, StandardCharsets.UTF_8));
            if (!json.isJsonObject()) {
                throw new JsonParseException("it is not a JSON object");
            }

            return GSON.fromJson(json, RECORD_TYPE);
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.warn("Could not read {}, so only texts that are the same as their default count as not changed: {}", record, e.getMessage());
            return null;
        }
    }

    /**
     * Writes the owner file and then the defaults record. Before that, it deletes the old temporary files of both. A
     * failure is logged as an error.
     *
     * @param owner the mod or addon ID
     * @param texts the text of each path, in the order of the defaults
     * @param defaults the default of each path
     * @param changed the paths whose text the owner changed
     * @return {@code true} if both files were written
     */
    private static boolean write(String owner, SequencedMap<String, Message> texts, SequencedMap<String, Message> defaults, Set<String> changed) {
        var directory = directory(owner);
        try {
            Files.createDirectories(directory);
            deleteOldTemporaries(directory);
            writeAtomically(directory.resolve(LangFile.OWNER_FILE), LangWriter.write(owner, texts, defaults, changed));
            writeAtomically(directory.resolve(LangFile.DEFAULTS_RECORD), GSON.toJson(defaults, RECORD_TYPE));
            return true;
        } catch (IOException e) {
            AtlantisLogger.error("Could not write the lang files of {} to {}", owner, directory, e);
            return false;
        }
    }

    /**
     * Deletes the temporary files of the owner file and the defaults record that are older than a day, which a crash
     * left. A newer one can belong to another server that shares the folder. A file that cannot be deleted stays.
     *
     * @param directory the config directory of an owner
     */
    private static void deleteOldTemporaries(Path directory) {
        var limit = Instant.now().minus(TEMPORARY_MAX_AGE);
        for (var name : List.of(LangFile.OWNER_FILE, LangFile.DEFAULTS_RECORD)) {
            try (var files = Files.newDirectoryStream(directory, name + ".*" + TEMPORARY_SUFFIX)) {
                for (var file : files) {
                    if (Files.getLastModifiedTime(file).toInstant().isBefore(limit)) {
                        Files.deleteIfExists(file);
                    }
                }
            } catch (IOException | DirectoryIteratorException e) {
                AtlantisLogger.debug("Could not delete the old temporary files in {}: {}", directory, e.toString());
            }
        }
    }

    /**
     * Writes a file through a temporary file of its own next to it, so that the file is never partly written, also if
     * two servers share the folder. A file that has the content already is not touched.
     *
     * @param target the file to write
     * @param content the content, written in UTF-8
     * @throws IOException if the file cannot be written
     */
    private static void writeAtomically(Path target, String content) throws IOException {
        var bytes = content.getBytes(StandardCharsets.UTF_8);
        if (Files.isRegularFile(target) && Arrays.equals(Files.readAllBytes(target), bytes)) {
            return;
        }

        var temporary = target.resolveSibling(target.getFileName() + "." + UUID.randomUUID() + TEMPORARY_SUFFIX);
        try {
            Files.write(temporary, bytes);

            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Gets the config directory of an owner.
     *
     * @param owner the mod or addon ID
     * @return the directory, which may not exist
     */
    private static Path directory(String owner) {
        return Mods.modLoader().configDir().resolve(owner);
    }

    /**
     * Holds the state of one owner, which the registry replaces whole.
     *
     * @param defaults the default of each text, in the order of the lang file
     * @param texts the current text of each path
     * @param readError the error of the last read of the owner file, or {@code null} if it was successful. A save
     *     must not write a file that failed to read.
     */
    private record Loaded(SequencedMap<String, Message> defaults, Map<String, Message> texts, @Nullable String readError) {

        /**
         * Checks if the last read of the owner file failed.
         *
         * @return {@code true} if the last read failed, so that a save must not write the owner file
         */
        boolean readFailed() {
            return this.readError != null;
        }
    }
}

package de.waterdu.atlantis.locator;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.neoforged.fml.loading.mixin.DeferredMixinConfigRegistration;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * Registers the mixin configs of the Tines with FML before the game loads, so that a Tine mixin can target any class,
 * as the mixin of a mod can.
 * <p>
 * It reads the {@code tine.json} of each Tine that {@link TineFolders} finds, and copies each mixin config that it
 * lists into the early folder of this process, {@value #EARLY}/&lt;session&gt;/. In each copy, {@code plugin} names the
 * gate {@value #GATE}, {@value #PLUGIN_KEY} names the plugin of the Tine, if it has one, and {@value #TINE_KEY} names
 * the Tine. Mixin ignores the keys of Atlantis. The early folder is a game library, so Mixin finds the copies through
 * the class loader of the game.
 * <p>
 * This class must not use classes of Atlantis or of Minecraft: it runs in the service layer of FML.
 */
final class EarlyMixinConfigs {

    /**
     * The mixin config plugin that each copy names. It runs Trident's discovery and refuses the mixins of a Tine that
     * discovery refused.
     */
    static final String GATE = "de.waterdu.atlantis.trident.TineMixinGate";

    /**
     * The key in a copy that names the plugin of the Tine.
     */
    static final String PLUGIN_KEY = "atlantisPlugin";

    /**
     * The key in a copy that names the Tine.
     */
    static final String TINE_KEY = "atlantisTine";

    /**
     * The folder in the config folder that holds the early folder of each process.
     */
    static final String EARLY = TineFolders.DIRECTORY + "/.cache/early";

    /**
     * The name of the module of the early folder in the game layer.
     */
    static final String MODULE_NAME = "atlantis.trident.early";

    private static final Logger LOGGER = LoggerFactory.getLogger(EarlyMixinConfigs.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();
    private static final Pattern ID = Pattern.compile("[a-z0-9_][a-z0-9_.-]*");
    private static final String TINE_METADATA = "tine.json";
    private static final String PLUGIN = "plugin";
    private static final String PARENT = "parent";
    private static final String MIXINS = "mixins";
    private static final String CONFIG = "config";
    private static final String ANOTHER_MOD = "another mod";
    private static final String MOD_TYPE = "FMLModType";
    private static final String GAME_LIBRARY = "GAMELIBRARY";
    private static final String AUTOMATIC_MODULE_NAME = "Automatic-Module-Name";
    private static final String SESSION = ProcessHandle.current().pid() + "-" + UUID.randomUUID().toString().substring(0, 8);
    private static final String LOCK_SUFFIX = ".lock";
    private static final Map<Path, Session> SESSIONS = new HashMap<>();

    /**
     * Cannot be called. This class has only static methods.
     */
    private EarlyMixinConfigs() {
        throw new UnsupportedOperationException("Cannot instantiate " + EarlyMixinConfigs.class.getName());
    }

    /**
     * Registers the mixin configs of the Tines with FML. It adds the early folder to the pipeline as a game library,
     * and registers each config with the ID of its Tine. A config whose name a mod file declares is skipped. Without a
     * config, it adds nothing. It never fails the launch: each problem is logged.
     * <p>
     * Pinned to FML loader 4.0.45 (NeoForge 21.1): it uses
     * {@link DeferredMixinConfigRegistration#addMixinConfig(String, String)}, which takes configs until FML prepares
     * Mixin for the launch. FML registers the configs of the mods later, in {@code LoadingModList.addMixinConfigs}, and
     * decorates each config with its mod ID. A name registered twice gets two decorations, which Mixin refuses with an
     * exception, so a name that a mod file declares must never be registered here.
     *
     * @param configDir the config folder of the game
     * @param modsDir the mods folder of the game
     * @param loadedMods the mod files that FML found
     * @param pipeline the discovery pipeline of FML
     * @return the names of the registered configs
     */
    static Set<String> register(Path configDir, Path modsDir, List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        try {
            var modConfigs = EarlyMixinConfigs.modConfigs(loadedMods);
            return EarlyMixinConfigs.register(configDir, modsDir, modConfigs, folder -> EarlyMixinConfigs.addFolder(pipeline, folder), DeferredMixinConfigRegistration::addMixinConfig);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("Failed to register the mixin configs of the Tines early", e);
            return Set.of();
        }
    }

    /**
     * Registers the mixin configs of the Tines. A config whose name a mod or an earlier Tine declares is skipped with
     * the error text of {@code TineMixins.register}, and is not copied. Without a config, it adds no folder, and only
     * deletes the early folders that no process holds.
     *
     * @param configDir the config folder of the game
     * @param modsDir the mods folder of the game
     * @param modConfigs the mod that declares each mixin config of a mod file, by config name
     * @param addFolder adds the early folder as a game library, and tells if it was added
     * @param addConfig registers a config by its name, with the ID of its Tine
     * @return the names of the registered configs, in the order of registration
     */
    static Set<String> register(Path configDir, Path modsDir, Map<String, String> modConfigs, Predicate<Path> addFolder, BiConsumer<String, String> addConfig) {
        var owners = new LinkedHashMap<String, String>();
        var copies = new LinkedHashMap<String, byte[]>();
        for (var source : TineFolders.sources(configDir, modsDir)) {
            var tine = EarlyMixinConfigs.read(source);
            if (tine != null) {
                EarlyMixinConfigs.copy(tine, modConfigs, owners, copies);
            }
        }

        if (copies.isEmpty()) {
            EarlyMixinConfigs.deleteUnused(configDir.resolve(EARLY), null);
            return Set.of();
        }

        Path folder;
        try {
            folder = EarlyMixinConfigs.session(configDir);
            EarlyMixinConfigs.write(folder, copies);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Failed to write the early Tine mixin configs to {}, so they apply only to classes that load later: {}", configDir.resolve(EARLY), e.toString());
            return Set.of();
        }

        if (!addFolder.test(folder)) {
            LOGGER.warn("FML did not add {}, so the Tine mixin configs apply only to classes that load later", folder);
            return Set.of();
        }

        copies.keySet().forEach(name -> addConfig.accept(name, owners.get(name)));
        LOGGER.info("Registered {} Tine mixin config(s) early: {}", copies.size(), String.join(", ", copies.keySet()));
        return Collections.unmodifiableSet(new LinkedHashSet<>(copies.keySet()));
    }

    /**
     * Reads the ID and the mixin configs of a Tine. A Tine without a {@code tine.json} is skipped without a warning,
     * because Trident reports it.
     *
     * @param paths the jar of the Tine, or the folders of a dev Tine
     * @return the ID and the configs, or {@code null} if the Tine has no valid {@code tine.json}. A broken
     *     {@code tine.json} is logged with one warning. A listed config that the Tine does not have is logged with a
     *     warning and left out.
     */
    static @Nullable TineMixins read(List<Path> paths) {
        var first = paths.getFirst();
        if (paths.size() != 1 || !Files.isRegularFile(first)) {
            return EarlyMixinConfigs.read(first, name -> EarlyMixinConfigs.readFolders(paths, name));
        }

        try (var zip = new ZipFile(first.toFile())) {
            return EarlyMixinConfigs.read(first, name -> EarlyMixinConfigs.readZip(zip, name));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Skipping the mixin configs of {}, because it cannot be read: {}", EarlyMixinConfigs.describe(first), e.toString());
            return null;
        }
    }

    /**
     * Rewrites a mixin config for the early folder. It sets {@code plugin} to {@value #GATE}, stores the old plugin
     * under {@value #PLUGIN_KEY} and the Tine ID under {@value #TINE_KEY}, and keeps every other key and its order.
     *
     * @param config the JSON of the config
     * @param tineId the ID of the Tine
     * @return the JSON of the copy, in UTF-8, with {@code \n} line endings
     * @throws IllegalArgumentException if the config is not a JSON object
     */
    static byte[] rewrite(byte[] config, String tineId) {
        var parsed = JsonParser.parseString(new String(config, StandardCharsets.UTF_8));
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("the config is not a JSON object");
        }

        var result = new JsonObject();
        String plugin = null;
        for (var entry : parsed.getAsJsonObject().entrySet()) {
            var key = entry.getKey();
            if (key.equals(PLUGIN)) {
                plugin = EarlyMixinConfigs.string(entry.getValue());
                result.addProperty(PLUGIN, GATE);
            } else if (!key.equals(PLUGIN_KEY) && !key.equals(TINE_KEY)) {
                result.add(key, entry.getValue());
            }
        }

        if (!result.has(PLUGIN)) {
            result.addProperty(PLUGIN, GATE);
        }

        if (plugin != null && !plugin.isBlank()) {
            result.addProperty(PLUGIN_KEY, plugin);
        }

        result.addProperty(TINE_KEY, tineId);
        return (GSON.toJson(result) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Gets the early folder of this process. The first call for a config folder creates and locks it, empties it, and
     * deletes the early folders whose lock no process holds. The lock is held until the process ends.
     *
     * @param configDir the config folder of the game
     * @return the early folder of this process
     * @throws IOException if the folder cannot be created or locked
     */
    static synchronized Path session(Path configDir) throws IOException {
        var key = configDir.toAbsolutePath().normalize();
        var session = SESSIONS.get(key);
        if (session == null) {
            session = EarlyMixinConfigs.open(configDir, SESSION);
            SESSIONS.put(key, session);
        }
        return session.folder();
    }

    /**
     * Opens an early folder: it locks {@code <name>.lock}, creates the empty folder, and deletes the other early
     * folders whose lock no process holds.
     *
     * @param configDir the config folder of the game
     * @param name the name of the session
     * @return the session, which holds the lock until it is closed
     * @throws IOException if the folder cannot be created, or the lock cannot be taken
     */
    static Session open(Path configDir, String name) throws IOException {
        var early = configDir.resolve(EARLY);
        Files.createDirectories(early);

        var channel = FileChannel.open(early.resolve(name + LOCK_SUFFIX), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (IOException | OverlappingFileLockException e) {
            channel.close();
            throw new IOException("Failed to lock the early folder " + name, e);
        }

        if (lock == null) {
            channel.close();
            throw new IOException("Another process holds the early folder " + name);
        }

        var folder = early.resolve(name);
        EarlyMixinConfigs.deleteRecursively(folder);
        Files.createDirectories(folder);
        EarlyMixinConfigs.deleteUnused(early, name);
        return new Session(folder, lock);
    }

    /**
     * Reads the ID from the {@code tine.json} of a Tine file, without a log.
     *
     * @param file the Tine file
     * @return the ID, or {@code null} if the file has no valid {@code tine.json}
     */
    static @Nullable String idOf(Path file) {
        try (var zip = new ZipFile(file.toFile())) {
            var metadata = EarlyMixinConfigs.readZip(zip, TINE_METADATA);
            return metadata == null ? null : EarlyMixinConfigs.metadata(metadata).id();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Reads the ID and the configs of a Tine through a reader of its entries.
     *
     * @param file the first path of the Tine, which names it in the log
     * @param entries reads an entry of the Tine by its name
     * @return the ID and the configs, or {@code null} if the Tine has no valid {@code tine.json}
     */
    private static @Nullable TineMixins read(Path file, Entries entries) {
        Metadata metadata;
        try {
            var bytes = entries.read(TINE_METADATA);
            if (bytes == null) {
                LOGGER.debug("{} has no {}", EarlyMixinConfigs.describe(file), TINE_METADATA);
                return null;
            }

            metadata = EarlyMixinConfigs.metadata(bytes);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Skipping the mixin configs of {}, because its {} is not valid: {}", EarlyMixinConfigs.describe(file), TINE_METADATA, e.getMessage());
            return null;
        }

        var configs = new LinkedHashMap<String, byte[]>();
        for (var name : metadata.mixins()) {
            byte[] config;
            try {
                config = EarlyMixinConfigs.isSafeName(name) ? entries.read(name) : null;
            } catch (IOException | RuntimeException e) {
                config = null;
            }

            if (config == null) {
                LOGGER.warn("Skipping mixin config {} of {}, because the Tine does not have it", name, EarlyMixinConfigs.describe(file));
                continue;
            }

            configs.put(name, config);
        }

        return new TineMixins(metadata.id(), Collections.unmodifiableMap(configs));
    }

    /**
     * Parses the ID and the names of the mixin configs from a {@code tine.json}.
     *
     * @param bytes the JSON of the {@code tine.json}
     * @return the ID and the names of the mixin configs
     * @throws IllegalArgumentException if the JSON is not valid, or has no valid ID or version
     */
    private static Metadata metadata(byte[] bytes) {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }

        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException(TINE_METADATA + " is not a JSON object");
        }

        var json = parsed.getAsJsonObject();
        var id = EarlyMixinConfigs.string(json.get("id"));
        if (id == null || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid Tine ID '" + id + "'");
        }

        var version = EarlyMixinConfigs.string(json.get("version"));
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("invalid version '" + version + "' for Tine " + id);
        }

        var mixins = json.get(MIXINS);
        var names = new ArrayList<String>();
        if (mixins != null && !mixins.isJsonNull()) {
            if (!mixins.isJsonArray()) {
                throw new IllegalArgumentException("mixins of Tine " + id + " is not a list");
            }

            for (var element : mixins.getAsJsonArray()) {
                var name = EarlyMixinConfigs.string(element);
                if (name == null) {
                    throw new IllegalArgumentException("mixins of Tine " + id + " has an entry that is not a string");
                }

                names.add(name);
            }
        }

        return new Metadata(id, List.copyOf(names));
    }

    /**
     * Claims and rewrites the configs of a Tine. A config whose name a mod declares, or an earlier Tine claimed, is
     * skipped with the error text of {@code TineMixins.register}. A config that is not a JSON object, or whose
     * {@code parent} is not a copied config of the same Tine, is claimed, but not copied: Mixin could not read the
     * parent from the early folder, so Trident adds the config later.
     *
     * @param tine the Tine
     * @param modConfigs the mod that declares each mixin config of a mod file, by config name
     * @param owners the owning Tine of each claimed config name. This method adds to it.
     * @param copies the rewritten copy of each config by name. This method adds to it.
     */
    private static void copy(TineMixins tine, Map<String, String> modConfigs, Map<String, String> owners, Map<String, byte[]> copies) {
        var parents = new LinkedHashMap<String, String>();
        var own = new LinkedHashMap<String, byte[]>();
        for (var entry : tine.configs().entrySet()) {
            var name = entry.getKey();
            var mod = modConfigs.get(name);
            if (mod != null) {
                LOGGER.error("Skipping mixin config {} of Tine {}, the mod {} already registers a mixin config with that name", name, tine.id(), mod);
                continue;
            }

            var owner = owners.putIfAbsent(name, tine.id());
            if (owner != null) {
                LOGGER.error("Skipping mixin config {} of Tine {}, Tine {} already declares it", name, tine.id(), owner);
                continue;
            }

            try {
                own.put(name, EarlyMixinConfigs.rewrite(entry.getValue(), tine.id()));
                var parent = EarlyMixinConfigs.parent(entry.getValue());
                if (parent != null) {
                    parents.put(name, parent);
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Skipping mixin config {} of Tine {}, because it is not valid: {}", name, tine.id(), e.getMessage());
            }
        }

        var changed = true;
        while (changed) {
            changed = false;

            for (var entry : parents.entrySet()) {
                if (own.containsKey(entry.getKey()) && !own.containsKey(entry.getValue())) {
                    own.remove(entry.getKey());
                    LOGGER.info("Leaving mixin config {} of Tine {} to Trident, its parent {} is not a mixin config of the Tine", entry.getKey(), tine.id(), entry.getValue());
                    changed = true;
                }
            }
        }

        copies.putAll(own);
    }

    /**
     * Reads the {@code parent} of a mixin config.
     *
     * @param config the JSON of the config
     * @return the name of the parent, or {@code null} if the config names none
     * @throws RuntimeException if the config is not valid JSON
     */
    private static @Nullable String parent(byte[] config) {
        var parsed = JsonParser.parseString(new String(config, StandardCharsets.UTF_8));
        return parsed.isJsonObject() ? EarlyMixinConfigs.string(parsed.getAsJsonObject().get(PARENT)) : null;
    }

    /**
     * Lists the mixin configs that the mod files declare in the {@code [[mixins]]} entries of their
     * {@code neoforge.mods.toml}, as {@code ModFileParser.getMixinConfigs} of FML loader 4.0.45 reads them. FML
     * registers them later, in {@code LoadingModList.addMixinConfigs}. A config is listed even if FML does not register
     * it because a mod that it requires is missing.
     *
     * @param loadedMods the mod files that FML found
     * @return the ID of the first mod of the file that declares each config, or {@code another mod} if the file has no
     *     mod, by config name
     */
    static Map<String, String> modConfigs(List<IModFile> loadedMods) {
        var configs = new LinkedHashMap<String, String>();
        for (var file : loadedMods) {
            var info = file.getModFileInfo();
            if (info == null) {
                continue;
            }

            try {
                var mods = info.getMods();
                var owner = mods.isEmpty() ? ANOTHER_MOD : mods.getFirst().getModId();
                for (var entry : info.getConfig().getConfigList(MIXINS)) {
                    entry.<String>getConfigElement(CONFIG).ifPresent(name -> configs.putIfAbsent(name, owner));
                }
            } catch (RuntimeException e) {
                LOGGER.debug("Failed to read the mixin configs of {}: {}", file.getFileName(), e.toString());
            }
        }
        return configs;
    }

    /**
     * Writes the manifest of a game library and the copies into the early folder.
     *
     * @param folder the early folder
     * @param copies the rewritten copy of each config by name
     * @throws IOException if a file cannot be written
     */
    private static void write(Path folder, Map<String, byte[]> copies) throws IOException {
        var manifest = new Manifest();
        var attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.putValue(AUTOMATIC_MODULE_NAME, MODULE_NAME);
        attributes.putValue(MOD_TYPE, GAME_LIBRARY);
        Files.createDirectories(folder.resolve("META-INF"));

        try (var output = Files.newOutputStream(folder.resolve("META-INF/MANIFEST.MF"))) {
            manifest.write(output);
        }

        for (var entry : copies.entrySet()) {
            var target = folder.resolve(entry.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, entry.getValue());
        }
    }

    /**
     * Adds the early folder to the discovery pipeline of FML as a game library.
     *
     * @param pipeline the discovery pipeline
     * @param folder the early folder
     * @return {@code true} if FML added the folder
     */
    private static boolean addFolder(IDiscoveryPipeline pipeline, Path folder) {
        return pipeline.addPath(folder, ModFileDiscoveryAttributes.DEFAULT, IncompatibleFileReporting.WARN_ALWAYS).isPresent();
    }

    /**
     * Deletes the early folders and their lock files that no process holds.
     *
     * @param early the folder that holds the early folders. Nothing happens if it does not exist.
     * @param keep the name of the session to keep, or {@code null} to check every session
     */
    private static void deleteUnused(Path early, @Nullable String keep) {
        if (!Files.isDirectory(early)) {
            return;
        }

        try (var entries = Files.list(early)) {
            for (var folder : entries.filter(Files::isDirectory).toList()) {
                var name = folder.getFileName().toString();
                var lock = early.resolve(name + LOCK_SUFFIX);
                if (!name.equals(keep) && !EarlyMixinConfigs.isInUse(lock)) {
                    EarlyMixinConfigs.deleteRecursively(folder);
                    Files.deleteIfExists(lock);
                }
            }
        } catch (IOException | UncheckedIOException e) {
            LOGGER.debug("Failed to delete the unused early folders in {}: {}", early, e.toString());
        }
    }

    /**
     * Checks if a process holds the lock of an early folder.
     *
     * @param lockFile the lock file of the folder
     * @return {@code true} if the lock is held, so the folder is in use
     */
    private static boolean isInUse(Path lockFile) {
        if (!Files.exists(lockFile)) {
            return false;
        }

        try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE)) {
            var lock = channel.tryLock();
            if (lock == null) {
                return true;
            }

            lock.release();
            return false;
        } catch (OverlappingFileLockException | IOException e) {
            return true;
        }
    }

    /**
     * Deletes a folder and everything in it.
     *
     * @param folder the folder. Nothing happens if it does not exist.
     * @throws IOException if a file cannot be deleted
     */
    private static void deleteRecursively(Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return;
        }

        try (var paths = Files.walk(folder)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * Reads an entry of a jar.
     *
     * @param zip the jar
     * @param name the name of the entry
     * @return the bytes, or {@code null} if the jar has no such entry
     * @throws IOException if the entry cannot be read
     */
    private static @Nullable byte[] readZip(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) {
            return null;
        }

        try (var input = zip.getInputStream(entry)) {
            return input.readAllBytes();
        }
    }

    /**
     * Reads a file from the first folder that has it.
     *
     * @param folders the folders of a dev Tine
     * @param name the path of the file in a folder
     * @return the bytes, or {@code null} if no folder has the file
     * @throws IOException if the file cannot be read
     */
    private static @Nullable byte[] readFolders(List<Path> folders, String name) throws IOException {
        for (var folder : folders) {
            var file = folder.resolve(name);
            if (Files.isDirectory(folder) && Files.isRegularFile(file)) {
                return Files.readAllBytes(file);
            }
        }
        return null;
    }

    /**
     * Checks that a config name is a relative path that stays in the folder of the Tine.
     *
     * @param name the config name
     * @return {@code true} if the name is safe to read and to write into the early folder
     */
    private static boolean isSafeName(String name) {
        if (name.isBlank() || name.startsWith("/") || name.contains("\\")) {
            return false;
        }

        for (var part : name.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param element a JSON element, or {@code null}
     * @return the string of a JSON string, or {@code null} for any other element
     */
    private static @Nullable String string(@Nullable JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }

    /**
     * Names a Tine by its folder and file name for the log, such as {@code mods/example-1.0.0.tine}.
     *
     * @param file the first path of the Tine
     * @return the name of the folder and the file
     */
    private static String describe(Path file) {
        var folder = file.toAbsolutePath().normalize().getParent();
        return folder == null || folder.getFileName() == null ? String.valueOf(file.getFileName()) : folder.getFileName() + "/" + file.getFileName();
    }

    /**
     * Reads an entry of a Tine by its name.
     */
    @FunctionalInterface
    private interface Entries {

        /**
         * Reads an entry.
         *
         * @param name the name of the entry
         * @return the bytes, or {@code null} if the Tine has no such entry
         * @throws IOException if the entry cannot be read
         */
        @Nullable byte[] read(String name) throws IOException;
    }

    /**
     * The parts of a {@code tine.json} that the locator reads.
     *
     * @param id the ID of the Tine
     * @param mixins the names of the mixin configs of the Tine
     */
    private record Metadata(String id, List<String> mixins) {
    }

    /**
     * The ID of a Tine and its mixin configs.
     *
     * @param id the ID of the Tine
     * @param configs the JSON of each config that the Tine has, by the name that its {@code tine.json} lists
     */
    record TineMixins(String id, Map<String, byte[]> configs) {
    }

    /**
     * An open early folder, with the lock that marks it as in use.
     *
     * @param folder the early folder
     * @param lock the lock of the folder
     */
    record Session(Path folder, FileLock lock) implements AutoCloseable {

        /**
         * Releases the lock, so that another process can delete the folder.
         *
         * @throws IOException if the lock file cannot be closed
         */
        @Override
        public void close() throws IOException {
            this.lock.channel().close();
        }
    }
}

package de.waterdu.atlantis.locator;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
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
import org.spongepowered.asm.mixin.MixinEnvironment.CompatibilityLevel;
import org.spongepowered.asm.util.VersionNumber;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
 * Registers the mixin configs of the addons with FML before the game loads, so that an addon mixin can target classes
 * that load before mods, as the mixin of a mod can.
 * <p>
 * It reads the {@code addon.json} of each addon that {@link AddonFolders} finds, and copies each mixin config that it
 * lists into the early folder of this process, {@value #EARLY}/&lt;session&gt;/. In each copy, {@code plugin} names the
 * gate {@value #GATE}, {@value #PLUGIN_KEY} names the plugin of the addon, if it has one, and {@value #ADDON_KEY} names
 * the addon. The lists {@code mixins}, {@code client} and {@code server} move to {@value #MIXINS_KEY},
 * {@value #CLIENT_KEY} and {@value #SERVER_KEY}, and stay in the copy as empty lists. Mixin ignores the keys of
 * Atlantis, so it reads a mixin of the addon only after the gate gives the lists back for an addon that Trident loaded.
 * If the gate cannot load, Mixin reads nothing of the addon. The early folder is a game library, so Mixin finds the
 * copies through the class loader of the game.
 * <p>
 * A config that Mixin could fail to create while FML registers it is left to Trident, which adds it later. An error
 * of Mixin in the registration of FML stops the launch.
 * <p>
 * This class must not use classes of Atlantis or of Minecraft: it runs in the service layer of FML.
 */
final class EarlyMixinConfigs {

    /**
     * The mixin config plugin that each copy names. It runs Trident's discovery and gives the mixin lists back to
     * Mixin for each addon that Trident loaded.
     */
    static final String GATE = "de.waterdu.atlantis.trident.AddonMixinGate";

    /**
     * The key in a copy that names the plugin of the addon.
     */
    static final String PLUGIN_KEY = "atlantisPlugin";

    /**
     * The key in a copy that names the addon.
     */
    static final String ADDON_KEY = "atlantisAddon";

    /**
     * The key in a copy that holds the {@code mixins} list of the config.
     */
    static final String MIXINS_KEY = "atlantisMixins";

    /**
     * The key in a copy that holds the {@code client} list of the config.
     */
    static final String CLIENT_KEY = "atlantisClient";

    /**
     * The key in a copy that holds the {@code server} list of the config.
     */
    static final String SERVER_KEY = "atlantisServer";

    /**
     * The folder in the config folder that holds the early folder of each process.
     */
    static final String EARLY = AddonFolders.DIRECTORY + "/.cache/early";

    /**
     * The name of the module of the early folder in the game layer.
     */
    static final String MODULE_NAME = "atlantis.trident.early";

    private static final Logger LOGGER = LoggerFactory.getLogger(EarlyMixinConfigs.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();
    private static final Pattern ID = Pattern.compile("[a-z0-9_][a-z0-9_.-]*");
    private static final String ADDON_METADATA = "addon.json";
    private static final String PLUGIN = "plugin";
    private static final String PARENT = "parent";
    private static final String MIXINS = "mixins";
    private static final String INJECTORS = "injectors";
    private static final String OVERWRITES = "overwrites";
    private static final String MIN_VERSION = "minVersion";
    private static final String REQUIRED_FEATURES = "requiredFeatures";
    private static final String COMPATIBILITY_LEVEL = "compatibilityLevel";
    private static final String LOGGER_FIELD = "logger";
    private static final Map<String, String> MOVED_LISTS = Map.of(MIXINS, MIXINS_KEY, "client", CLIENT_KEY, "server", SERVER_KEY);
    private static final Map<String, ValueType> CONFIG_TYPES = Map.ofEntries(
            Map.entry(PARENT, ValueType.STRING),
            Map.entry("target", ValueType.STRING),
            Map.entry(MIN_VERSION, ValueType.STRING),
            Map.entry(REQUIRED_FEATURES, ValueType.NAMES),
            Map.entry(COMPATIBILITY_LEVEL, ValueType.STRING),
            Map.entry("required", ValueType.BOOLEAN),
            Map.entry("priority", ValueType.INTEGER),
            Map.entry("mixinPriority", ValueType.INTEGER),
            Map.entry("package", ValueType.STRING),
            Map.entry(MIXINS, ValueType.STRINGS),
            Map.entry("client", ValueType.STRINGS),
            Map.entry("server", ValueType.STRINGS),
            Map.entry("setSourceFile", ValueType.BOOLEAN),
            Map.entry("refmap", ValueType.STRING),
            Map.entry("refmapWrapper", ValueType.STRING),
            Map.entry("verbose", ValueType.BOOLEAN),
            Map.entry(PLUGIN, ValueType.STRING),
            Map.entry(INJECTORS, ValueType.OBJECT),
            Map.entry(OVERWRITES, ValueType.OBJECT)
    );
    private static final Map<String, ValueType> INJECTOR_TYPES = Map.of(
            "defaultRequire", ValueType.INTEGER,
            "defaultGroup", ValueType.STRING,
            "namespace", ValueType.STRING,
            "injectionPoints", ValueType.STRINGS,
            "dynamicSelectors", ValueType.STRINGS,
            "maxShiftBy", ValueType.INTEGER
    );
    private static final Map<String, ValueType> OVERWRITE_TYPES = Map.of(
            "conformVisibility", ValueType.BOOLEAN,
            "requireAnnotations", ValueType.BOOLEAN
    );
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
     * Registers the mixin configs of the addons with FML. It adds the early folder to the pipeline as a game library,
     * and registers each config with the ID of its addon. A config whose name a mod file declares is skipped. Without a
     * config, it adds nothing. Each problem with an addon is logged. {@link EarlyMixinConfigLocator} catches the other
     * errors, so that they do not fail the launch.
     * <p>
     * Pinned to FML loader 4.0.45 (NeoForge 21.1): it uses
     * {@link DeferredMixinConfigRegistration#addMixinConfig(String, String)}, which takes configs until FML prepares
     * Mixin for the launch. FML registers the configs of the mods later, in {@code LoadingModList.addMixinConfigs}, and
     * decorates each config with its mod ID. A name registered twice gets two decorations, which Mixin refuses with an
     * exception, so a name that a mod file declares must never be registered here. A config that is named only with the
     * program argument {@code --mixin.config}, as in some development runs, is not known here, so no addon can use its
     * name.
     *
     * @param configDir the config folder of the game
     * @param modsDir the mods folder of the game
     * @param loadedMods the mod files that FML found
     * @param pipeline the discovery pipeline of FML
     * @return the names of the registered configs
     */
    static Set<String> register(Path configDir, Path modsDir, List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        var modConfigs = EarlyMixinConfigs.modConfigs(loadedMods);
        return EarlyMixinConfigs.register(configDir, modsDir, modConfigs, RunningMixin.current(), folder -> EarlyMixinConfigs.addFolder(pipeline, folder), DeferredMixinConfigRegistration::addMixinConfig);
    }

    /**
     * Registers the mixin configs of the addons. A config whose name a mod or an earlier addon declares is skipped with
     * the error text of {@code AddonMixins.register}, and is not copied. Without a config, it adds no folder, and only
     * deletes the early folders that no process holds.
     *
     * @param configDir the config folder of the game
     * @param modsDir the mods folder of the game
     * @param modConfigs the mod that declares each mixin config of a mod file, by config name
     * @param mixin the running Mixin, which decides which configs it can create
     * @param addFolder adds the early folder as a game library, and tells if it was added
     * @param addConfig registers a config by its name, with the ID of its addon
     * @return the names of the registered configs, in the order of registration
     */
    static Set<String> register(Path configDir, Path modsDir, Map<String, String> modConfigs, RunningMixin mixin, Predicate<Path> addFolder, BiConsumer<String, String> addConfig) {
        var owners = new LinkedHashMap<String, String>();
        var copies = new LinkedHashMap<String, byte[]>();
        for (var source : AddonFolders.sources(configDir, modsDir)) {
            var addon = EarlyMixinConfigs.read(source);
            if (addon != null) {
                EarlyMixinConfigs.copy(addon, modConfigs, mixin, owners, copies);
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
            LOGGER.warn("Failed to write the early addon mixin configs to {}, so they apply only to classes that load later: {}", configDir.resolve(EARLY), e.toString());
            return Set.of();
        }

        if (!addFolder.test(folder)) {
            LOGGER.warn("FML did not add {}, so the addon mixin configs apply only to classes that load later", folder);
            return Set.of();
        }

        copies.keySet().forEach(name -> addConfig.accept(name, owners.get(name)));
        LOGGER.info("Registered {} addon mixin config(s) early: {}", copies.size(), String.join(", ", copies.keySet()));
        return Collections.unmodifiableSet(new LinkedHashSet<>(copies.keySet()));
    }

    /**
     * Reads the ID and the mixin configs of an addon. An addon without an {@code addon.json} is skipped without a
     * warning, because Trident reports it.
     *
     * @param paths the jar of the addon, or the folders and jars of a dev addon
     * @return the ID and the configs, or {@code null} if the addon has no valid {@code addon.json}. A broken
     *     {@code addon.json} is logged with one warning. A listed config that the addon does not have is logged with a
     *     warning and left out.
     */
    static @Nullable AddonConfigs read(List<Path> paths) {
        var first = paths.getFirst();
        if (paths.size() != 1 || !Files.isRegularFile(first)) {
            return EarlyMixinConfigs.read(first, name -> EarlyMixinConfigs.readPaths(paths, name));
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
     * under {@value #PLUGIN_KEY} and the addon ID under {@value #ADDON_KEY}, moves each mixin list to its key of
     * Atlantis with an empty list in its place, and keeps every other key and its order.
     *
     * @param config the JSON of the config
     * @param addonId the ID of the addon
     * @return the JSON of the copy, in UTF-8, with {@code \n} line endings
     * @throws IllegalArgumentException if the config is not a JSON object, has the key {@code logger}, or has a value
     *     of a type that Mixin cannot read
     */
    static byte[] rewrite(byte[] config, String addonId) {
        return EarlyMixinConfigs.rewrite(EarlyMixinConfigs.parse(config), addonId);
    }

    /**
     * Rewrites a parsed mixin config for the early folder, as {@link #rewrite(byte[], String)} does.
     *
     * @param config the config
     * @param addonId the ID of the addon
     * @return the JSON of the copy, in UTF-8, with {@code \n} line endings
     * @throws IllegalArgumentException if the config has the key {@code logger}, or a value of a type that Mixin
     *     cannot read
     */
    private static byte[] rewrite(JsonObject config, String addonId) {
        if (config.has(LOGGER_FIELD)) {
            throw new IllegalArgumentException("Mixin cannot read the key " + LOGGER_FIELD);
        }

        EarlyMixinConfigs.checkTypes(config, CONFIG_TYPES, "");

        var result = new JsonObject();
        var moved = new JsonObject();
        String plugin = null;
        for (var entry : config.entrySet()) {
            var key = entry.getKey();
            var value = entry.getValue();
            var movedKey = MOVED_LISTS.get(key);
            if (key.equals(PLUGIN)) {
                plugin = EarlyMixinConfigs.text(value);
                result.addProperty(PLUGIN, GATE);
            } else if (movedKey != null && value.isJsonArray()) {
                result.add(key, new JsonArray());
                moved.add(movedKey, value);
            } else if (!key.equals(PLUGIN_KEY) && !key.equals(ADDON_KEY) && !MOVED_LISTS.containsValue(key)) {
                result.add(key, value);
            }
        }

        if (!result.has(PLUGIN)) {
            result.addProperty(PLUGIN, GATE);
        }

        if (plugin != null && !plugin.isBlank()) {
            result.addProperty(PLUGIN_KEY, plugin);
        }

        moved.entrySet().forEach(entry -> result.add(entry.getKey(), entry.getValue()));
        result.addProperty(ADDON_KEY, addonId);
        return (GSON.toJson(result) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Parses a mixin config.
     *
     * @param config the JSON of the config
     * @return the config
     * @throws IllegalArgumentException if the config is not a JSON object
     */
    private static JsonObject parse(byte[] config) {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(new String(config, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }

        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("the config is not a JSON object");
        }

        return parsed.getAsJsonObject();
    }

    /**
     * Checks that each known key of a JSON object has a value that the Gson of Mixin can read into its field.
     * <p>
     * Checked against sponge-mixin 0.16.4 (Mixin 0.8.7): the keys and types are those of the {@code @SerializedName}
     * fields of {@code MixinConfig}, {@code MixinConfig.InjectorOptions} and {@code MixinConfig.OverwriteOptions}.
     * {@code MixinConfig.create} reads them with a plain {@code Gson}, and {@code Config.create} turns each error into
     * a {@code MixinInitialisationError}. The locator does not read the config with {@code MixinConfig} itself: the
     * class is private to Mixin, and each instance changes the global state of Mixin. The field
     * {@code MixinConfig.logger} is not transient and has no {@code @SerializedName}, so Gson also reads the key
     * {@code logger}, and fails for each value: {@link #rewrite(JsonObject, String)} refuses that key.
     *
     * @param json the JSON object
     * @param types the type of each known key
     * @param prefix the path of the object in the config, for the error text
     * @throws IllegalArgumentException if a value has a type that Mixin cannot read
     */
    private static void checkTypes(JsonObject json, Map<String, ValueType> types, String prefix) {
        for (var entry : json.entrySet()) {
            var type = types.get(entry.getKey());
            var value = entry.getValue();
            if (type == null || value.isJsonNull()) {
                continue;
            }

            if (!EarlyMixinConfigs.accepts(type, value)) {
                throw new IllegalArgumentException(prefix + entry.getKey() + " is not " + type.description());
            }

            if (entry.getKey().equals(INJECTORS)) {
                EarlyMixinConfigs.checkTypes(value.getAsJsonObject(), INJECTOR_TYPES, INJECTORS + ".");
            } else if (entry.getKey().equals(OVERWRITES)) {
                EarlyMixinConfigs.checkTypes(value.getAsJsonObject(), OVERWRITE_TYPES, OVERWRITES + ".");
            }
        }
    }

    /**
     * Checks if the Gson of Mixin can read a value into a field of a type. A string field takes any JSON primitive, a
     * boolean field takes a boolean or a string, and an {@code int} field takes a number or a string that is a whole
     * number in the range of {@code int}.
     *
     * @param type the type of the field
     * @param value the value, not JSON {@code null}
     * @return {@code true} if Mixin can read the value
     */
    private static boolean accepts(ValueType type, JsonElement value) {
        return switch (type) {
            case STRING -> value.isJsonPrimitive();
            case BOOLEAN -> value.isJsonPrimitive() && !value.getAsJsonPrimitive().isNumber();
            case INTEGER -> value.isJsonPrimitive() && !value.getAsJsonPrimitive().isBoolean() && EarlyMixinConfigs.isInteger(value.getAsString());
            case STRINGS -> value.isJsonArray() && value.getAsJsonArray().asList().stream().allMatch(element -> element.isJsonNull() || element.isJsonPrimitive());
            case NAMES -> value.isJsonArray() && value.getAsJsonArray().asList().stream().allMatch(JsonElement::isJsonPrimitive);
            case OBJECT -> value.isJsonObject();
        };
    }

    /**
     * Checks if a text is a whole number in the range of {@code int}, as {@code JsonReader.nextInt} of Gson reads it.
     *
     * @param text the text
     * @return {@code true} if the text is a whole number in the range of {@code int}
     */
    private static boolean isInteger(String text) {
        try {
            var number = Double.parseDouble(text);
            return (int) number == number;
        } catch (NumberFormatException e) {
            return false;
        }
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
        try {
            EarlyMixinConfigs.deleteRecursively(folder);
            Files.createDirectories(folder);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }

        EarlyMixinConfigs.deleteUnused(early, name);
        return new Session(folder, lock);
    }

    /**
     * Closes the early folders of this process, which releases their locks. Only tests need this.
     *
     * @throws IOException if a lock cannot be released
     */
    static synchronized void resetForTesting() throws IOException {
        for (var session : SESSIONS.values()) {
            session.close();
        }

        SESSIONS.clear();
    }

    /**
     * Reads the ID from the {@code addon.json} of an addon file, without a log.
     *
     * @param file the addon file
     * @return the ID, or {@code null} if the file has no valid {@code addon.json}
     */
    static @Nullable String idOf(Path file) {
        try (var zip = new ZipFile(file.toFile())) {
            var metadata = EarlyMixinConfigs.readZip(zip, ADDON_METADATA);
            return metadata == null ? null : EarlyMixinConfigs.metadata(metadata).id();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Reads the ID and the configs of an addon through a reader of its entries.
     *
     * @param file the first path of the addon, which names it in the log
     * @param entries reads an entry of the addon by its name
     * @return the ID and the configs, or {@code null} if the addon has no valid {@code addon.json}
     */
    private static @Nullable AddonConfigs read(Path file, Entries entries) {
        Metadata metadata;
        try {
            var bytes = entries.read(ADDON_METADATA);
            if (bytes == null) {
                LOGGER.debug("{} has no {}", EarlyMixinConfigs.describe(file), ADDON_METADATA);
                return null;
            }

            metadata = EarlyMixinConfigs.metadata(bytes);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Skipping the mixin configs of {}, because its {} is not valid: {}", EarlyMixinConfigs.describe(file), ADDON_METADATA, e.getMessage());
            return null;
        }

        var configs = new LinkedHashMap<String, byte[]>();
        for (var name : metadata.mixins()) {
            if (!EarlyMixinConfigs.isSafeName(name)) {
                LOGGER.warn("Skipping mixin config {} of {}, because its name is not a safe path", name, EarlyMixinConfigs.describe(file));
                continue;
            }

            byte[] config;
            try {
                config = entries.read(name);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Skipping mixin config {} of {}, because it cannot be read: {}", name, EarlyMixinConfigs.describe(file), e.toString());
                continue;
            }

            if (config == null) {
                LOGGER.warn("Skipping mixin config {} of {}, because the addon does not have it", name, EarlyMixinConfigs.describe(file));
                continue;
            }

            configs.put(name, config);
        }

        return new AddonConfigs(metadata.id(), Collections.unmodifiableMap(configs));
    }

    /**
     * Parses the ID and the names of the mixin configs from an {@code addon.json}.
     *
     * @param bytes the JSON of the {@code addon.json}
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
            throw new IllegalArgumentException(ADDON_METADATA + " is not a JSON object");
        }

        var json = parsed.getAsJsonObject();
        var id = EarlyMixinConfigs.string(json.get("id"));
        if (id == null || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid addon ID '" + id + "'");
        }

        var version = EarlyMixinConfigs.string(json.get("version"));
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("invalid version '" + version + "' for addon " + id);
        }

        var mixins = json.get(MIXINS);
        var names = new ArrayList<String>();
        if (mixins != null && !mixins.isJsonNull()) {
            if (!mixins.isJsonArray()) {
                throw new IllegalArgumentException("mixins of addon " + id + " is not a list");
            }

            for (var element : mixins.getAsJsonArray()) {
                var name = EarlyMixinConfigs.string(element);
                if (name == null) {
                    throw new IllegalArgumentException("mixins of addon " + id + " has an entry that is not a string");
                }

                names.add(name);
            }
        }

        return new Metadata(id, List.copyOf(names));
    }

    /**
     * Claims and rewrites the configs of an addon. A config whose name a mod declares, or an earlier addon claimed, is
     * skipped with the error text of {@code AddonMixins.register}. The other configs are claimed, but these are not
     * copied, so that Trident adds them later:
     * <ul>
     * <li>a config that is not a JSON object, has the key {@code logger}, has a value of a type that Mixin cannot
     *     read, or has a value that the checks fail to read, such as a {@code minVersion} with a part above
     *     32767</li>
     * <li>a config that Mixin could fail to create, see {@link #reasonToLeave(JsonObject, RunningMixin)}</li>
     * <li>a config whose {@code parent} is not a copied config of the same addon, or whose parents form a loop. Mixin
     *     could not read such a parent from the early folder, or would throw an error.</li>
     * </ul>
     *
     * @param addon the addon
     * @param modConfigs the mod that declares each mixin config of a mod file, by config name
     * @param mixin the running Mixin
     * @param owners the owning addon of each claimed config name. This method adds to it.
     * @param copies the rewritten copy of each config by name. This method adds to it.
     */
    private static void copy(AddonConfigs addon, Map<String, String> modConfigs, RunningMixin mixin, Map<String, String> owners, Map<String, byte[]> copies) {
        var parents = new LinkedHashMap<String, String>();
        var own = new LinkedHashMap<String, byte[]>();
        for (var entry : addon.configs().entrySet()) {
            var name = entry.getKey();
            var mod = modConfigs.get(name);
            if (mod != null) {
                LOGGER.error("Skipping mixin config {} of addon {}, the mod {} already registers a mixin config with that name", name, addon.id(), mod);
                continue;
            }

            var owner = owners.putIfAbsent(name, addon.id());
            if (owner != null) {
                LOGGER.error("Skipping mixin config {} of addon {}, addon {} already declares it", name, addon.id(), owner);
                continue;
            }

            JsonObject config;
            byte[] copy;
            String reason;
            try {
                config = EarlyMixinConfigs.parse(entry.getValue());
                copy = EarlyMixinConfigs.rewrite(config, addon.id());
                reason = EarlyMixinConfigs.reasonToLeave(config, mixin);
            } catch (RuntimeException e) {
                LOGGER.warn("Leaving mixin config {} of addon {} to Trident, it is not valid: {}", name, addon.id(), e.getMessage() == null ? e.toString() : e.getMessage());
                continue;
            }

            if (reason != null) {
                LOGGER.info("Leaving mixin config {} of addon {} to Trident, {}", name, addon.id(), reason);
                continue;
            }

            own.put(name, copy);
            var parent = EarlyMixinConfigs.text(config.get(PARENT));
            if (parent != null && !parent.isEmpty()) {
                parents.put(name, parent);
            }
        }

        var copied = Set.copyOf(own.keySet());
        for (var name : List.copyOf(own.keySet())) {
            var reason = EarlyMixinConfigs.reasonToLeaveParent(name, parents, copied, addon.configs().keySet());
            if (reason != null) {
                own.remove(name);
                LOGGER.info("Leaving mixin config {} of addon {} to Trident, {}", name, addon.id(), reason);
            }
        }

        copies.putAll(own);
    }

    /**
     * Finds why Mixin could fail to create a config while FML registers it, before Trident can serve the classes of
     * the addon. A child of such a config follows it, because its parent is then not copied.
     * <p>
     * Checked against sponge-mixin 0.16.4 (Mixin 0.8.7), {@code MixinConfig.postInit}:
     * <ul>
     * <li>{@code initExtensions} loads each class of {@code injectors.injectionPoints} and
     *     {@code injectors.dynamicSelectors} at once, and only logs a class that it does not find</li>
     * <li>{@code checkVersion} throws for a required config whose {@code minVersion} is above the running Mixin</li>
     * <li>{@code checkFeatures} throws for a required config with a {@code requiredFeatures} entry that is not
     *     active</li>
     * <li>{@code initCompatibilityLevel} throws for a {@code compatibilityLevel} that is not a level of Mixin, that
     *     Mixin cannot change to from its current level, or that the Java or the ASM of the process does not support
     *     ({@link RunningMixin#isSupported(String, double, RunningMixin.AsmCheck)})</li>
     * </ul>
     * A config that is not required is left to Trident for the version and the features too: Mixin does not apply it
     * there either.
     *
     * @param config the config, with values of the types that Mixin reads
     * @param mixin the running Mixin
     * @return the reason for the log, or {@code null} if Mixin can create the config
     * @throws IllegalArgumentException if {@code minVersion} has a part above 32767, which
     *     {@code VersionNumber.parse} refuses
     */
    private static @Nullable String reasonToLeave(JsonObject config, RunningMixin mixin) {
        var injectors = config.get(INJECTORS);
        if (injectors != null && injectors.isJsonObject() && (EarlyMixinConfigs.hasEntries(injectors.getAsJsonObject().get("injectionPoints")) || EarlyMixinConfigs.hasEntries(injectors.getAsJsonObject().get("dynamicSelectors")))) {
            return "it names injection points or dynamic selectors, which Mixin loads before Trident can serve them";
        }

        var minVersion = EarlyMixinConfigs.text(config.get(MIN_VERSION));
        if (minVersion != null && VersionNumber.parse(minVersion).compareTo(VersionNumber.parse(mixin.version())) > 0) {
            return "it needs Mixin " + minVersion + ", and Mixin " + mixin.version() + " runs";
        }

        var features = config.get(REQUIRED_FEATURES);
        if (features != null && features.isJsonArray()) {
            var missing = new ArrayList<String>();
            for (var feature : features.getAsJsonArray()) {
                var id = feature.getAsString().trim().toUpperCase(Locale.ROOT);
                if (!mixin.features().contains(id)) {
                    missing.add(id);
                }
            }

            if (!missing.isEmpty()) {
                return "it needs the Mixin features " + String.join(", ", missing) + ", which are not active";
            }
        }

        var compatibility = EarlyMixinConfigs.text(config.get(COMPATIBILITY_LEVEL));
        return compatibility == null ? null : EarlyMixinConfigs.reasonToLeaveLevel(compatibility, mixin);
    }

    /**
     * Finds why Mixin could refuse the compatibility level of a config, as {@code MixinConfig.initCompatibilityLevel}
     * of sponge-mixin 0.16.4 (Mixin 0.8.7) does. A level that the process does not support is always refused. Mixin
     * checks the support only for a level above its current level, but each level below a supported level is
     * supported too.
     *
     * @param name the compatibility level of the config
     * @param mixin the running Mixin
     * @return the reason for the log, or {@code null} if Mixin accepts the level
     */
    private static @Nullable String reasonToLeaveLevel(String name, RunningMixin mixin) {
        CompatibilityLevel level;
        try {
            level = CompatibilityLevel.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return "its compatibility level " + name + " is not a level of Mixin";
        }

        var current = mixin.compatibility();
        if (level == current) {
            return null;
        }

        if (!mixin.supported().contains(level)) {
            return "its compatibility level " + level + " needs a later Java or ASM";
        }

        var tooOld = current.isAtLeast(level) && !current.canSupport(level);
        return tooOld || !current.canElevateTo(level) ? "Mixin cannot change from compatibility level " + current + " to " + level : null;
    }

    /**
     * Finds why the parent of a config cannot be read from the early folder: a parent that is not copied, or parents
     * that form a loop.
     *
     * @param name the name of the config
     * @param parents the parent of each config that names one
     * @param copied the configs of the addon that are copied
     * @param configs the configs of the addon
     * @return the reason for the log, or {@code null} if each parent of the config is copied
     */
    private static @Nullable String reasonToLeaveParent(String name, Map<String, String> parents, Set<String> copied, Set<String> configs) {
        var parent = parents.get(name);
        if (parent == null) {
            return null;
        }

        if (!copied.contains(parent)) {
            return configs.contains(parent) ? "its parent " + parent + " is left to Trident" : "its parent " + parent + " is not a mixin config of the addon";
        }

        var seen = new HashSet<String>();
        seen.add(name);
        var current = parent;
        while (current != null) {
            if (!seen.add(current)) {
                return "its parents form a loop";
            }

            if (!copied.contains(current)) {
                return "its parent " + parent + " is left to Trident";
            }

            current = parents.get(current);
        }
        return null;
    }

    /**
     * @param element a JSON element, or {@code null}
     * @return {@code true} if the element is a JSON array with at least one entry
     */
    private static boolean hasEntries(@Nullable JsonElement element) {
        return element != null && element.isJsonArray() && !element.getAsJsonArray().isEmpty();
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
     * Reads a file from the first folder or jar that has it.
     *
     * @param paths the folders and jars of a dev addon
     * @param name the path of the file in a folder or jar
     * @return the bytes, or {@code null} if no folder or jar has the file
     * @throws IOException if the file cannot be read
     */
    private static @Nullable byte[] readPaths(List<Path> paths, String name) throws IOException {
        for (var path : paths) {
            if (Files.isRegularFile(path)) {
                try (var zip = new ZipFile(path.toFile())) {
                    var bytes = EarlyMixinConfigs.readZip(zip, name);
                    if (bytes != null) {
                        return bytes;
                    }
                }
            } else if (Files.isRegularFile(path.resolve(name))) {
                return Files.readAllBytes(path.resolve(name));
            }
        }
        return null;
    }

    /**
     * Checks that a config name is a relative path that stays in the folder of the addon. A name that the system reads
     * in another way, such as one with a drive letter on Windows, is not safe.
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

        try {
            var folder = Path.of(CONFIG);
            return folder.resolve(name).normalize().startsWith(folder);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    /**
     * @param element a JSON element, or {@code null}
     * @return the string of a JSON string, or {@code null} for any other element
     */
    private static @Nullable String string(@Nullable JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }

    /**
     * Reads a value as the Gson of Mixin reads it into a string field.
     *
     * @param element a JSON element, or {@code null}
     * @return the text of a JSON primitive, or {@code null} for any other element
     */
    private static @Nullable String text(@Nullable JsonElement element) {
        return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    /**
     * Names an addon by its folder and file name for the log, such as {@code mods/example-1.0.0.addon}.
     *
     * @param file the first path of the addon
     * @return the name of the folder and the file
     */
    private static String describe(Path file) {
        var folder = file.toAbsolutePath().normalize().getParent();
        return folder == null || folder.getFileName() == null ? String.valueOf(file.getFileName()) : folder.getFileName() + "/" + file.getFileName();
    }

    /**
     * Reads an entry of an addon by its name.
     */
    @FunctionalInterface
    private interface Entries {

        /**
         * Reads an entry.
         *
         * @param name the name of the entry
         * @return the bytes, or {@code null} if the addon has no such entry
         * @throws IOException if the entry cannot be read
         */
        @Nullable byte[] read(String name) throws IOException;
    }

    /**
     * The parts of an {@code addon.json} that the locator reads.
     *
     * @param id the ID of the addon
     * @param mixins the names of the mixin configs of the addon
     */
    private record Metadata(String id, List<String> mixins) {}

    /**
     * The type of a field of a Mixin config, as the Gson of Mixin reads it.
     */
    private enum ValueType {

        /**
         * A {@code String} field.
         */
        STRING("a string"),

        /**
         * A {@code boolean} or {@code Boolean} field.
         */
        BOOLEAN("true or false"),

        /**
         * An {@code int} field.
         */
        INTEGER("a whole number"),

        /**
         * A {@code List<String>} field whose entries can be {@code null}.
         */
        STRINGS("a list of strings"),

        /**
         * A {@code List<String>} field whose entries Mixin reads as names, so that a {@code null} entry fails.
         */
        NAMES("a list of names"),

        /**
         * A field of an object type.
         */
        OBJECT("an object");

        private final String description;

        /**
         * Creates a type.
         *
         * @param description the description of the type for the error text
         */
        ValueType(String description) {
            this.description = description;
        }

        /**
         * @return the description of the type for the error text
         */
        String description() {
            return this.description;
        }
    }

    /**
     * The ID of an addon and its mixin configs.
     *
     * @param id the ID of the addon
     * @param configs the JSON of each config that the addon has, by the name that its {@code addon.json} lists
     */
    record AddonConfigs(String id, Map<String, byte[]> configs) {}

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

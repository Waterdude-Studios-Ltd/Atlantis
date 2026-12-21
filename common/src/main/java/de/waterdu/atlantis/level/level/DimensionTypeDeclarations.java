package de.waterdu.atlantis.level.level;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.dimension.DimensionType;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Declares dimension types before the server loads its registries, so that levels created at runtime can use them.
 * Dimension types come from code ({@link AtlantisLevelRegistry#declareDimensionType}) and from the file
 * {@code dimension_types.json} in the Atlantis config directory. The client receives the dimension type registry when
 * it joins, so a dimension type cannot be added while players are connected.
 */
@Bootstrapped
public final class DimensionTypeDeclarations {

    /**
     * The name of the file with the declared dimension types, in the Atlantis config directory.
     */
    public static final String FILE_NAME = "dimension_types.json";

    private static final Map<ResourceLocation, DimensionType> DECLARED = Collections.synchronizedMap(new LinkedHashMap<>());

    private DimensionTypeDeclarations() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Listens for {@link UEvent#REGISTRY_INJECT} to add the declared dimension types. The priority is
     * {@link UEvent.Priority#HIGH}, so that listeners at {@link UEvent.Priority#HIGHEST} can still declare types, and
     * the types exist before the levels of {@code levels.json} (normal priority) are injected.
     */
    @Entrypoint
    @SuppressWarnings("unused")
    private static void bootstrap() {
        Mods.modLoader().event(UEvent.REGISTRY_INJECT).listen(UEvent.Priority.HIGH, DimensionTypeDeclarations::onRegistryInject);
    }

    /**
     * Declares a dimension type from code. Call this during mod initialization, before the server starts.
     *
     * @param key the key of the dimension type
     * @param type the dimension type
     * @return the registry key of the dimension type
     * @throws IllegalStateException if a server runs, or if a dimension type with this key is already declared
     */
    static ResourceKey<DimensionType> declare(ResourceLocation key, DimensionType type) {
        if (DimensionTypeDeclarations.serverRuns()) {
            throw new IllegalStateException("Cannot declare the dimension type " + key + " while a server runs. Declare it during mod initialization, or use RuntimeDimensionTypes.add.");
        }

        synchronized (DECLARED) {
            if (DECLARED.containsKey(key)) {
                throw new IllegalStateException("The dimension type " + key + " is already declared");
            }

            DECLARED.put(key, type);
        }

        var owner = AddonOwnership.callerAddon();
        if (owner != null) {
            AddonRegistries.markRestartRequired(owner, "declared the dimension type " + key);
        }

        return ResourceKey.create(Registries.DIMENSION_TYPE, key);
    }

    /**
     * Checks if a server runs. A mod can declare types during its own initialization, before Atlantis has
     * bootstrapped and can tell, so that counts as no server.
     *
     * @return {@code true} if a server runs
     */
    private static boolean serverRuns() {
        try {
            return ServerUtils.server() != null;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    /**
     * Gets the dimension types declared from code.
     *
     * @return an unmodifiable copy of the declared dimension types, by key, in the order of their declaration
     */
    public static Map<ResourceLocation, DimensionType> declared() {
        synchronized (DECLARED) {
            return Collections.unmodifiableMap(new LinkedHashMap<>(DECLARED));
        }
    }

    /**
     * Gets the path of {@code dimension_types.json}.
     *
     * @return the path of the file in the Atlantis config directory
     */
    public static Path file() {
        return Mods.modLoader().configDir().resolve(Atlantis.ID).resolve(FILE_NAME);
    }

    /**
     * Adds the dimension types from code and from {@code dimension_types.json} to the dimension type registry. A key
     * that the registry already has is not changed and gives a warning. Other registries are ignored.
     *
     * @param event the registry injection event
     * @return always {@link InteractionResult#PASS}
     */
    static InteractionResult onRegistryInject(RegistryInjectEventPayload event) {
        if (!event.isForRegistry(Registries.DIMENSION_TYPE)) {
            return InteractionResult.PASS;
        }

        var all = new LinkedHashMap<ResourceLocation, DimensionType>(DimensionTypeDeclarations.declared());
        DimensionTypeDeclarations.readOrCreate(DimensionTypeDeclarations.file()).forEach((key, type) -> {
            if (all.putIfAbsent(key, type) != null) {
                AtlantisLogger.warn("The dimension type {} in {} is also declared from code. The declaration from code is used.", key, FILE_NAME);
            }
        });

        all.forEach((key, type) -> {
            var resourceKey = ResourceKey.create(Registries.DIMENSION_TYPE, key);
            if (event.contains(resourceKey)) {
                AtlantisLogger.warn("The dimension type {} already exists. Atlantis does not replace it.", key);
                return;
            }

            event.register(resourceKey, DimensionTypeDeclarations.ownInstance(event, resourceKey, type));
        });

        if (!all.isEmpty()) {
            AtlantisLogger.info("Declared {}", TextUtils.count(all.size(), "dimension type", "dimension types"));
        }

        return InteractionResult.PASS;
    }

    /**
     * Reads the dimension types from the file. If the file does not exist, it creates the file with an empty object.
     *
     * @param file the path of the file
     * @return the dimension types that could be read, by key. It is empty if the file cannot be read.
     */
    static Map<ResourceLocation, DimensionType> readOrCreate(Path file) {
        if (!Files.exists(file)) {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, "{}\n", StandardCharsets.UTF_8);
            } catch (IOException e) {
                AtlantisLogger.error("Cannot create " + file, e);
            }
            return Map.of();
        }

        try {
            return DimensionTypeDeclarations.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            AtlantisLogger.error("Cannot read " + file + ". No dimension types are declared from it.", e);
            return Map.of();
        }
    }

    /**
     * Parses dimension types from JSON. The JSON is an object that maps each key to a dimension type in the format
     * that data packs use. Entries that cannot be parsed are skipped with an error.
     *
     * @param json the JSON text
     * @return the dimension types that could be parsed, by key
     */
    static Map<ResourceLocation, DimensionType> parse(String json) {
        var result = new LinkedHashMap<ResourceLocation, DimensionType>();
        JsonObject root;
        try {
            var element = JsonParser.parseString(json);
            if (!element.isJsonObject()) {
                AtlantisLogger.error("{} must contain a JSON object. No dimension types are declared from it.", FILE_NAME);
                return result;
            }

            root = element.getAsJsonObject();
        } catch (JsonParseException e) {
            AtlantisLogger.error(FILE_NAME + " is not valid JSON. No dimension types are declared from it.", e);
            return result;
        }

        for (var entry : root.entrySet()) {
            var key = ResourceLocation.tryParse(entry.getKey());
            if (key == null) {
                AtlantisLogger.error("Skipped the dimension type {} in {}: the key is not valid", entry.getKey(), FILE_NAME);
                continue;
            }

            var decoded = DimensionType.DIRECT_CODEC.parse(JsonOps.INSTANCE, entry.getValue());
            var error = decoded.error();
            if (error.isPresent()) {
                AtlantisLogger.error("Skipped the dimension type {} in {}: {}", key, FILE_NAME, error.get().message());
                continue;
            }

            result.put(key, decoded.getOrThrow());
        }

        return result;
    }

    /**
     * Stores a dimension type that was added at runtime in {@code dimension_types.json}, so that it is declared at
     * the next start. The entry is marked with {@code "atlantis:source": "runtime"}, which the codec ignores. A
     * failure is logged; the type then exists only until the server stops.
     *
     * @param key the key of the dimension type
     * @param type the dimension type
     */
    public static void storeRuntime(ResourceLocation key, DimensionType type) {
        var file = DimensionTypeDeclarations.file();
        try {
            var root = Files.exists(file) ? JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject() : new JsonObject();
            var entry = DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, type).getOrThrow().getAsJsonObject();
            entry.addProperty("atlantis:source", "runtime");
            root.add(key.toString(), entry);
            Files.createDirectories(file.getParent());
            var temporary = file.resolveSibling(FILE_NAME + ".tmp");
            Files.writeString(temporary, new GsonBuilder().setPrettyPrinting().create().toJson(root), StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Cannot store the runtime dimension type " + key + " in " + file + ". It exists only until the server stops.", e);
        }
    }

    /**
     * Checks if two dimension types encode to the same JSON. {@link DimensionType#equals} is not enough, because the
     * int providers in it, such as {@code UniformInt}, compare by identity.
     *
     * @param first the first dimension type
     * @param second the second dimension type
     * @return {@code true} if both encode the same
     */
    public static boolean sameType(DimensionType first, DimensionType second) {
        if (first == second) {
            return true;
        }

        var encodedFirst = DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, first).result();
        var encodedSecond = DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, second).result();
        return encodedFirst.isPresent() && encodedFirst.equals(encodedSecond);
    }

    /**
     * Makes a new instance of a dimension type with the same values, by encoding and decoding it.
     *
     * @param type the dimension type
     * @return a new instance that encodes the same
     */
    public static DimensionType copyOf(DimensionType type) {
        var encoded = DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, type).getOrThrow();
        return DimensionType.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
    }

    /**
     * Gets the instance of a dimension type to register under a key. A registry maps its values to keys and IDs by
     * identity, so an instance that the registry already holds under another key is copied.
     *
     * @param event the registry injection event of the dimension type registry
     * @param key the key to register
     * @param type the dimension type, or {@code null}
     * @return the dimension type, or a copy if the registry has no entry with the key but holds the instance
     */
    static @Nullable DimensionType ownInstance(RegistryInjectEventPayload event, ResourceKey<DimensionType> key, @Nullable DimensionType type) {
        if (type == null || event.contains(key) || !event.containsValue(type)) {
            return type;
        }

        return DimensionTypeDeclarations.copyOf(type);
    }

    /**
     * Removes the dimension types declared from code. Tests call this.
     */
    static void clearForTesting() {
        DECLARED.clear();
    }
}

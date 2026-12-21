package de.waterdu.atlantis.gametest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import de.waterdu.atlantis.level.level.AtlantisLevel;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.level.DimensionTypeDeclarations;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.java.collection.Pair;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.List;
import java.util.OptionalLong;

/**
 * The Atlantis levels that the test mod registers before the server loads its registries. This lets the tests check
 * REGISTRY_INJECT without writing Atlantis' level config first.
 */
public final class GameTestLevels {

    public static final ResourceKey<Level> INJECTED_KEY = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "injected"));

    /**
     * The key of a second level with the unique dimension type.
     */
    public static final ResourceKey<Level> SECOND_KEY = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "injected_second"));

    /**
     * The keys of two levels whose dimension type function gives one shared instance.
     */
    public static final List<ResourceKey<Level>> SHARED_KEYS = List.of(
            ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "shared_first")),
            ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "shared_second"))
    );

    private static AtlantisLevel injected;
    private static AtlantisLevel second;

    /**
     * The key of the dimension type that the test mod declares from code before the registries load.
     */
    public static final ResourceKey<DimensionType> DECLARED_TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "declared_type"));

    /**
     * The key of a second dimension type that the test mod declares with the same instance as {@link #DECLARED_TYPE}.
     */
    public static final ResourceKey<DimensionType> DECLARED_AGAIN_TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "declared_again_type"));

    /**
     * The key of the dimension type that the test mod writes into {@code dimension_types.json} before the registries
     * load.
     */
    public static final ResourceKey<DimensionType> FILE_TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "file_type"));

    /**
     * Creates a dimension type with a height that no vanilla type has.
     *
     * @param minY the lowest block
     * @param height the height
     * @return the dimension type
     */
    public static DimensionType dimensionType(int minY, int height) {
        return new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0, true, false, minY, height, height, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F, new DimensionType.MonsterSettings(false, false, ConstantInt.ZERO, 0));
    }

    /**
     * Prevents instantiation.
     */
    private GameTestLevels() {}

    /**
     * @return the injected level, or {@code null} before {@link #registerOnce()} runs
     */
    public static AtlantisLevel injected() {
        return injected;
    }

    /**
     * @return the second injected level, or {@code null} before {@link #registerOnce()} runs
     */
    public static AtlantisLevel second() {
        return second;
    }

    /**
     * Builds the injected levels and listens for {@link UEvent#REGISTRY_INJECT} to inject them, and to declare
     * {@link #DECLARED_TYPE} and {@link #DECLARED_AGAIN_TYPE} from code and write {@link #FILE_TYPE} into {@code dimension_types.json} just before
     * Atlantis reads its declarations. That runs when the registries load, because Atlantis may not have bootstrapped
     * yet when the tests are collected. Calls after the first do nothing.
     */
    static synchronized void registerOnce() {
        if (injected != null) {
            return;
        }

        ListenerEvent.of(UEvent.REGISTRY_INJECT).listen(UEvent.Priority.HIGHEST, event -> {
            if (event.isForRegistry(Registries.DIMENSION_TYPE) && !DimensionTypeDeclarations.declared().containsKey(DECLARED_TYPE.location())) {
                var declared = dimensionType(-16, 272);
                AtlantisLevelRegistry.declareDimensionType(DECLARED_TYPE.location().getNamespace(), DECLARED_TYPE.location().getPath(), declared);
                AtlantisLevelRegistry.declareDimensionType(DECLARED_AGAIN_TYPE.location().getNamespace(), DECLARED_AGAIN_TYPE.location().getPath(), declared);
                GameTestLevels.writeFileType();
            }
            return InteractionResult.PASS;
        });

        injected = GameTestLevels.inject(INJECTED_KEY, AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE);
        second = GameTestLevels.inject(SECOND_KEY, AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE);

        var shared = dimensionType(-32, 288);
        var function = AtlantisLevelRegistry.registerDimensionType(AtlantisGameTests.NAMESPACE, "shared", (level, args) -> Pair.of(ResourceKey.create(Registries.DIMENSION_TYPE, level.levelKey().location()), shared));
        SHARED_KEYS.forEach(key -> GameTestLevels.inject(key, function));
    }

    /**
     * Builds a superflat stone level and listens for {@link UEvent#REGISTRY_INJECT} to inject it.
     *
     * @param key the key of the level
     * @param dimensionType the key of the dimension type function
     * @return the level
     */
    private static AtlantisLevel inject(ResourceKey<Level> key, ResourceLocation dimensionType) {
        var level = AtlantisLevel.builder(key.location().getNamespace(), key.location().getPath())
                .chunkGenerator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone")
                .dimensionType(dimensionType)
                .build(false);
        var onRegistryInject = onRegistryInject();
        ListenerEvent.of(UEvent.REGISTRY_INJECT).listen(event -> {
            try {
                return (InteractionResult) onRegistryInject.invoke(level, event);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Could not inject the GameTest level " + key.location(), e);
            }
        });

        return level;
    }

    /**
     * Writes {@link #FILE_TYPE} into {@code dimension_types.json}, keeping the other entries, so that the startup path
     * that reads the file runs with an entry.
     */
    private static void writeFileType() {
        var file = DimensionTypeDeclarations.file();
        try {
            var root = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject() : new JsonObject();
            root.add(FILE_TYPE.location().toString(), DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, dimensionType(-48, 320)).getOrThrow());
            Files.createDirectories(file.getParent());
            Files.writeString(file, root.toString());
        } catch (IOException e) {
            throw new IllegalStateException("Could not write " + file, e);
        }
    }

    /**
     * Gets the private {@code onRegistryInject} method of {@link AtlantisLevel} and makes it accessible.
     *
     * @return the accessible method
     * @throws IllegalStateException if the method does not exist
     */
    private static Method onRegistryInject() {
        try {
            var method = AtlantisLevel.class.getDeclaredMethod("onRegistryInject", RegistryInjectEventPayload.class);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }
}

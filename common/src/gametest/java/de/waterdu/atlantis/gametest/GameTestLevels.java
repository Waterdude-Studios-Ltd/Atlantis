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
import java.util.OptionalLong;

/**
 * An Atlantis level that the test mod registers before the server loads its registries. This lets the tests check
 * REGISTRY_INJECT without writing Atlantis' level config first.
 */
public final class GameTestLevels {

    public static final ResourceKey<Level> INJECTED_KEY = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "injected"));

    private static AtlantisLevel injected;

    /**
     * The key of the dimension type that the test mod declares from code before the registries load.
     */
    public static final ResourceKey<DimensionType> DECLARED_TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "declared_type"));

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
     * Builds the injected level and listens for {@link UEvent#REGISTRY_INJECT} to inject it, and to declare
     * {@link #DECLARED_TYPE} from code and write {@link #FILE_TYPE} into {@code dimension_types.json} just before
     * Atlantis reads its declarations. That runs when the registries load, because Atlantis may not have bootstrapped
     * yet when the tests are collected. Calls after the first do nothing.
     */
    static synchronized void registerOnce() {
        if (injected != null) {
            return;
        }

        ListenerEvent.of(UEvent.REGISTRY_INJECT).listen(UEvent.Priority.HIGHEST, event -> {
            if (event.isForRegistry(Registries.DIMENSION_TYPE) && !DimensionTypeDeclarations.declared().containsKey(DECLARED_TYPE.location())) {
                AtlantisLevelRegistry.declareDimensionType(DECLARED_TYPE.location().getNamespace(), DECLARED_TYPE.location().getPath(), dimensionType(-16, 272));
                GameTestLevels.writeFileType();
            }
            return InteractionResult.PASS;
        });

        injected = AtlantisLevel.builder(INJECTED_KEY.location().getNamespace(), INJECTED_KEY.location().getPath())
                .chunkGenerator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone")
                .dimensionType(AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE)
                .build(false);
        var onRegistryInject = onRegistryInject();
        ListenerEvent.of(UEvent.REGISTRY_INJECT).listen(event -> {
            try {
                return (InteractionResult) onRegistryInject.invoke(injected, event);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Could not inject the GameTest level", e);
            }
        });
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

package de.waterdu.atlantis.level.level;

import com.google.common.collect.Lists;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.level.level.impl.AtlantisChunkGenerator;
import de.waterdu.atlantis.level.level.impl.VoidStructureGridChunkGenerator;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.java.collection.Pair;
import de.waterdu.atlantis.util.level.ChunkGeneratorFunction;
import de.waterdu.atlantis.util.level.LevelElementFunction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.flat.FlatLayerInfo;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;

import org.jspecify.annotations.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Registers elements that an AtlantisLevel uses.
 */
@Bootstrapped
public final class AtlantisLevelRegistry {

    private static final ChunkGeneratorFunction NULL_CHUNK_GENERATOR_FUNCTION = (level, biomes, args) -> null;
    private static final LevelElementFunction<DimensionType> NULL_DIMENSION_TYPE_FUNCTION = (level, args) -> null;

    private static final Map<ResourceLocation, ChunkGeneratorFunction> CHUNK_GENERATORS = new HashMap<>();
    private static final Map<ResourceLocation, LevelElementFunction<DimensionType>> DIMENSION_TYPES = new HashMap<>();

    /**
     * Five layers of one block in the void biome, without structures.
     * The optional argument is the block id. The default is stone.
     */
    public static final ResourceLocation SUPERFLAT_CHUNK_GENERATOR;
    /**
     * Void that places one structure in a grid.
     * The arguments are the distance between structures in chunks, then the structure id.
     */
    public static final ResourceLocation VOID_STRUCTURE_GRID_CHUNK_GENERATOR;
    /**
     * Empty chunks in the void biome, without structures. It takes no arguments. Copied levels use it for the chunks
     * that the copy does not contain.
     */
    public static final ResourceLocation VOID_CHUNK_GENERATOR;
    /**
     * Uses the vanilla overworld dimension type. It takes no arguments. Its function gives the overworld key without a
     * value, so the level uses the entry that the registry already has.
     */
    public static final ResourceLocation OVERWORLD_DIMENSION_TYPE;
    /**
     * Registers a new dimension type with the id of the level. It uses overworld effects and builds from Y 0 to Y 255.
     * It takes no arguments.
     */
    public static final ResourceLocation UNIQUE_OVERWORLD_DIMENSION_TYPE;

    static {
        SUPERFLAT_CHUNK_GENERATOR = AtlantisLevelRegistry.putChunkGenerator(Atlantis.ID, "superflat", (level, biomes, args) -> {
            var block = AtlantisLevelRegistry.superflatBlock(args);
            var biome = biomes.getter().getOrThrow(Biomes.THE_VOID);
            return new AtlantisChunkGenerator(new FlatLevelGeneratorSettings(Optional.empty(), biome, List.of()).withBiomeAndLayers(Lists.newArrayList(new FlatLayerInfo(5, block)), Optional.empty(), biome));
        });

        VOID_STRUCTURE_GRID_CHUNK_GENERATOR = AtlantisLevelRegistry.putChunkGenerator(Atlantis.ID, "structure_grid", (level, biomes,args) -> new VoidStructureGridChunkGenerator(Integer.parseInt(args[0]), args[1], biomes));
        VOID_CHUNK_GENERATOR = AtlantisLevelRegistry.putChunkGenerator(Atlantis.ID, "void", (level, biomes, args) -> new AtlantisChunkGenerator(new FlatLevelGeneratorSettings(Optional.empty(), biomes.getter().getOrThrow(Biomes.THE_VOID), List.of())));
        OVERWORLD_DIMENSION_TYPE = AtlantisLevelRegistry.putDimensionType("minecraft", "overworld", (level, args) -> Pair.of(BuiltinDimensionTypes.OVERWORLD, null));
        UNIQUE_OVERWORLD_DIMENSION_TYPE = AtlantisLevelRegistry.putDimensionType("atlantis", "unique", (level, args) -> Pair.of(ResourceKey.create(Registries.DIMENSION_TYPE, level.levelKey().location()), AtlantisLevelRegistry.makeUniqueOverworld()));
    }

    private AtlantisLevelRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Creates the dimension type of a level with {@link #UNIQUE_OVERWORLD_DIMENSION_TYPE}. Each level needs an
     * instance of its own, because a registry maps its values by identity.
     *
     * @return a new dimension type
     */
    private static DimensionType makeUniqueOverworld() {
        return new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0, false, false, 0, 256, 256, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 16, new DimensionType.MonsterSettings(false, false, ConstantInt.ZERO, 0));
    }

    /**
     * Gets the block of the superflat chunk generator from its arguments.
     *
     * @param args the arguments of the chunk generator. The first is the block id.
     * @return the block, or stone if there is no argument or the block id is not valid or not known
     */
    static Block superflatBlock(String... args) {
        if (args.length == 0) {
            return Blocks.STONE;
        }

        var id = ResourceLocation.tryParse(args[0]);
        if (id == null) {
            return Blocks.STONE;
        }

        return BuiltInRegistries.BLOCK.getOptional(id).orElse(Blocks.STONE);
    }

    /**
     * Creates a key from the namespace and the path, both in lower case.
     *
     * @param namespace the namespace of the key
     * @param path the path of the key
     * @return the new key
     */
    private static ResourceLocation makeKey(String namespace, String path) {
        return ResourceLocation.fromNamespaceAndPath(namespace.toLowerCase(Locale.ROOT), path.toLowerCase(Locale.ROOT));
    }

    /**
     * Adds a chunk generator function without crediting it to the calling addon. The static initializer uses this for
     * the built-in generators, because an addon can be the first code that loads this class.
     *
     * @param namespace the namespace of the key
     * @param path the path of the key
     * @param chunkGenerator the chunk generator function
     * @return the key
     */
    private static ResourceLocation putChunkGenerator(String namespace, String path, ChunkGeneratorFunction chunkGenerator) {
        var key = AtlantisLevelRegistry.makeKey(namespace, path);
        AtlantisLevelRegistry.CHUNK_GENERATORS.put(key, chunkGenerator);
        return key;
    }

    /**
     * Adds a dimension type function without crediting it to the calling addon. The static initializer uses this for
     * the built-in dimension types, because an addon can be the first code that loads this class.
     *
     * @param namespace the namespace of the key
     * @param path the path of the key
     * @param dimensionType the dimension type function
     * @return the key
     */
    private static ResourceLocation putDimensionType(String namespace, String path, LevelElementFunction<DimensionType> dimensionType) {
        var key = AtlantisLevelRegistry.makeKey(namespace, path);
        AtlantisLevelRegistry.DIMENSION_TYPES.put(key, dimensionType);
        return key;
    }

    /**
     * Registers a new {@link ChunkGenerator}.
     * Do this during mod initialization.
     *
     * @param namespace the namespace of the {@link ResourceLocation} key of this {@link ChunkGenerator}
     * @param path the path of the {@link ResourceLocation} key of this {@link ChunkGenerator}
     * @param chunkGenerator function that converts {@link String} arguments to the {@link ChunkGenerator}
     * @return the {@link ResourceLocation} key of this {@link ChunkGenerator}
     */
    public static ResourceLocation registerChunkGenerator(String namespace, String path, ChunkGeneratorFunction chunkGenerator) {
        var key = AtlantisLevelRegistry.putChunkGenerator(namespace, path, chunkGenerator);
        var owner = AddonOwnership.callerAddon();
        if (owner != null) {
            AddonRegistries.markRestartRequired(owner, "registered the chunk generator " + key);
        }

        return key;
    }

    /**
     * Gets the keys of the registered chunk generators.
     *
     * @return a copy of the keys
     */
    public static Set<ResourceLocation> chunkGeneratorKeys() {
        return Set.copyOf(AtlantisLevelRegistry.CHUNK_GENERATORS.keySet());
    }

    /**
     * Checks if a chunk generator is registered with the key.
     *
     * @param key the key of the chunk generator
     * @return {@code true} if a chunk generator function is registered with the key
     */
    public static boolean hasChunkGenerator(ResourceLocation key) {
        return AtlantisLevelRegistry.CHUNK_GENERATORS.containsKey(key);
    }

    /**
     * Gets a registered {@link ChunkGenerator} if present, or null if not.
     * You can supply arguments if the {@link ChunkGenerator} supports them.
     *
     * @param key the {@link ResourceLocation} key of a {@link ChunkGenerator}
     * @param level the {@link AtlantisLevel} to get it for
     * @param args the {@link String} arguments to pass to the {@link ChunkGenerator}
     * @return a new {@link ChunkGenerator}, if present
     */
    public static @Nullable ChunkGenerator getChunkGenerator(ResourceLocation key, AtlantisLevel level, RegistryOps.RegistryInfo<Biome> biomes, String... args) throws InvalidAtlantisLevelException {
        try {
            return AtlantisLevelRegistry.CHUNK_GENERATORS.getOrDefault(key, AtlantisLevelRegistry.NULL_CHUNK_GENERATOR_FUNCTION).apply(level, biomes, args);
        } catch (Exception e) {
            throw new InvalidAtlantisLevelException("ChunkGenerator", key, e);
        }
    }

    /**
     * Registers a new {@link DimensionType}.
     * Do this during mod initialization.
     *
     * @param namespace the namespace of the {@link ResourceLocation} key of this {@link DimensionType}
     * @param path the path of the {@link ResourceLocation} key of this {@link DimensionType}
     * @param dimensionType function that converts {@link String} arguments to the {@link DimensionType}. If it gives
     *     one instance for more than one key, the first level that registers uses the instance and the others use
     *     copies.
     * @return the {@link ResourceLocation} key of this {@link DimensionType}
     */
    public static ResourceLocation registerDimensionType(String namespace, String path, LevelElementFunction<DimensionType> dimensionType) {
        var key = AtlantisLevelRegistry.putDimensionType(namespace, path, dimensionType);
        var owner = AddonOwnership.callerAddon();
        if (owner != null) {
            AddonRegistries.markRestartRequired(owner, "registered the dimension type " + key);
        }

        return key;
    }

    /**
     * Declares a dimension type that is added to the dimension type registry when the server loads its registries.
     * Levels created at runtime can only use dimension types that exist in the registry, because clients receive the
     * registry when they join. Call this during mod initialization, before the server starts. Admins can also declare
     * dimension types in {@code dimension_types.json}, see {@link DimensionTypeDeclarations}.
     *
     * @param namespace the namespace of the key of the dimension type
     * @param path the path of the key of the dimension type
     * @param dimensionType the dimension type
     * @return the registry key of the dimension type
     * @throws IllegalStateException if a server runs, or if a dimension type with this key is already declared
     */
    public static ResourceKey<DimensionType> declareDimensionType(String namespace, String path, DimensionType dimensionType) {
        return DimensionTypeDeclarations.declare(AtlantisLevelRegistry.makeKey(namespace, path), dimensionType);
    }

    /**
     * Registers every level in {@link AtlantisLevelStorage} for registry injection.
     */
    @Entrypoint
    @SuppressWarnings("unused")
    private static void bootstrap() {
        AtlantisLevelStorage.instance().levels().values().forEach(AtlantisLevel::register);
    }

    /**
     * Gets a registered {@link DimensionType} if present, or null if not.
     * You can supply arguments if the {@link DimensionType} supports them.
     *
     * @param key the {@link ResourceLocation} key of a {@link DimensionType}
     * @param level the {@link AtlantisLevel} to get it for
     * @param args the {@link String} arguments to pass to the {@link DimensionType}
     * @return a new {@link DimensionType}, if present
     */
    public static @Nullable Pair<ResourceKey<DimensionType>, DimensionType> getDimensionType(ResourceLocation key, AtlantisLevel level, String... args) throws InvalidAtlantisLevelException {
        try {
            return AtlantisLevelRegistry.DIMENSION_TYPES.getOrDefault(key, AtlantisLevelRegistry.NULL_DIMENSION_TYPE_FUNCTION).apply(level, args);
        } catch (Exception e) {
            throw new InvalidAtlantisLevelException("DimensionType", key, e);
        }
    }
}

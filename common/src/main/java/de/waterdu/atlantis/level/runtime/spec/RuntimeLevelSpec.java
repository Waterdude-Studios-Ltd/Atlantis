package de.waterdu.atlantis.level.runtime.spec;

import de.waterdu.atlantis.level.runtime.RuntimeLevelException;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Describes a runtime level that {@link RuntimeLevels#create} adds to the running server. Build one with
 * {@link #builder}.
 */
public final class RuntimeLevelSpec {

    private final ResourceKey<Level> key;
    private final LevelSource source;
    private final ResourceKey<DimensionType> dimensionType;
    private final StorageMode storage;
    private final @Nullable Function<ServerPlayer, LevelPosition> exit;
    private final @Nullable String owner;
    private final @Nullable Double worldBorderSize;
    private final @Nullable Duration expireAfter;
    private final @Nullable Instant expireAt;
    private final boolean deleteFilesOnExpiry;
    private final boolean replaceStoredSpec;
    private final boolean reuseExistingFolder;
    private final boolean tiedToOwner;
    private final @Nullable Integer chunkCap;
    private final @Nullable DimensionType newDimensionType;

    /**
     * Creates the spec from a builder.
     *
     * @param builder the builder with the values
     */
    private RuntimeLevelSpec(Builder builder) {
        this.key = builder.key;
        this.source = Objects.requireNonNull(builder.source, "A runtime level needs a source. Call generator(...) on the builder.");
        this.dimensionType = builder.dimensionType;
        this.storage = builder.storage;
        this.exit = builder.exit;
        this.owner = builder.owner;
        this.worldBorderSize = builder.worldBorderSize;
        this.expireAfter = builder.expireAfter;
        this.expireAt = builder.expireAt;
        this.deleteFilesOnExpiry = builder.deleteFilesOnExpiry;
        this.replaceStoredSpec = builder.replaceStoredSpec;
        this.reuseExistingFolder = builder.reuseExistingFolder;
        this.tiedToOwner = builder.tiedToOwner;
        this.chunkCap = builder.chunkCap;
        this.newDimensionType = builder.newDimensionType;
    }

    /**
     * Creates a builder for a level with the given key.
     *
     * @param namespace the namespace of the level key
     * @param path the path of the level key
     * @return the new builder
     */
    public static Builder builder(String namespace, String path) {
        return new Builder(ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(namespace, path)));
    }

    /**
     * Creates a builder for a level with the given key.
     *
     * @param key the level key
     * @return the new builder
     */
    public static Builder builder(ResourceKey<Level> key) {
        return new Builder(key);
    }

    /**
     * Gets the level key.
     *
     * @return the level key
     */
    public ResourceKey<Level> key() {
        return this.key;
    }

    /**
     * Gets the source of the chunks.
     *
     * @return the source of the chunks
     */
    public LevelSource source() {
        return this.source;
    }

    /**
     * Gets the key of the dimension type, which must be in the dimension type registry.
     *
     * @return the key of the dimension type
     */
    public ResourceKey<DimensionType> dimensionType() {
        return this.dimensionType;
    }

    /**
     * Gets where the level keeps its files.
     *
     * @return the storage mode
     */
    public StorageMode storage() {
        return this.storage;
    }

    /**
     * Gets the function that tells where each player goes when the level is removed.
     *
     * @return the function, or {@code null} to send players to the world spawn
     */
    public @Nullable Function<ServerPlayer, LevelPosition> exit() {
        return this.exit;
    }

    /**
     * Gets the owner that was set on the builder.
     *
     * @return the ID of the mod or addon that owns the level, or {@code null} to find the owner from the caller
     */
    public @Nullable String owner() {
        return this.owner;
    }

    /**
     * Gets the size of the world border of the level.
     *
     * @return the diameter of the border in blocks, or {@code null} to follow the border of the overworld
     */
    public @Nullable Double worldBorderSize() {
        return this.worldBorderSize;
    }

    /**
     * Gets the time when the level expires, counted from a given time of creation.
     *
     * @param created the time of creation
     * @return the time of expiry, or {@code null} if the level does not expire
     */
    public @Nullable Instant expiresAt(Instant created) {
        if (this.expireAt != null) {
            return this.expireAt;
        }
        return this.expireAfter == null ? null : created.plus(this.expireAfter);
    }

    /**
     * Checks if the files of a persistent level move to the trash when it expires.
     *
     * @return {@code true} if the files move to the trash when the level expires
     */
    public boolean deleteFilesOnExpiry() {
        return this.deleteFilesOnExpiry;
    }

    /**
     * Checks if this spec replaces a different stored spec of a persistent level with the same key.
     *
     * @return {@code true} if a different stored spec is replaced instead of refused
     */
    public boolean replaceStoredSpec() {
        return this.replaceStoredSpec;
    }

    /**
     * Checks if a persistent level can use a dimension folder that already has data that no runtime level owns.
     *
     * @return {@code true} if existing data in the folder is used
     */
    public boolean reuseExistingFolder() {
        return this.reuseExistingFolder;
    }

    /**
     * Checks if the level is removed when the addon that created it is torn down. This has no effect on levels that a
     * mod created.
     *
     * @return {@code true} if the level is removed with its addon
     */
    public boolean tiedToOwner() {
        return this.tiedToOwner;
    }

    /**
     * Gets the chunk cap of an in-memory level that was set on the builder.
     *
     * @return the maximum number of chunks in memory, or {@code null} for the default from the settings
     */
    public @Nullable Integer chunkCap() {
        return this.chunkCap;
    }

    /**
     * Gets the value of a dimension type that the level adds at runtime if its key does not exist.
     *
     * @return the dimension type, or {@code null} if the level uses an existing dimension type
     */
    public @Nullable DimensionType newDimensionType() {
        return this.newDimensionType;
    }

    /**
     * Builds a {@link RuntimeLevelSpec}. The defaults are the overworld dimension type and {@link StorageMode#TRANSIENT}.
     */
    public static final class Builder {

        private final ResourceKey<Level> key;
        private @Nullable LevelSource source;
        private ResourceKey<DimensionType> dimensionType = BuiltinDimensionTypes.OVERWORLD;
        private StorageMode storage = StorageMode.TRANSIENT;
        private @Nullable Function<ServerPlayer, LevelPosition> exit;
        private @Nullable String owner;
        private @Nullable Double worldBorderSize;
        private @Nullable Duration expireAfter;
        private @Nullable Instant expireAt;
        private boolean deleteFilesOnExpiry;
        private boolean replaceStoredSpec;
        private boolean reuseExistingFolder;
        private boolean tiedToOwner = true;
        private @Nullable Integer chunkCap;
        private @Nullable DimensionType newDimensionType;

        /**
         * Creates a builder for a level with the given key.
         *
         * @param key the level key
         */
        private Builder(ResourceKey<Level> key) {
            this.key = Objects.requireNonNull(key);
        }

        /**
         * Uses a chunk generator registered with
         * {@link de.waterdu.atlantis.level.level.AtlantisLevelRegistry#registerChunkGenerator}.
         *
         * @param key the key of the registered chunk generator
         * @param args the arguments for the chunk generator function
         * @return this builder
         */
        public Builder generator(ResourceLocation key, String... args) {
            this.source = new LevelSource.Generator(key, List.of(args));
            return this;
        }

        /**
         * Uses a chunk generator that the function creates. Levels with this source cannot be persistent.
         *
         * @param factory creates the chunk generator from the registries of the server
         * @return this builder
         */
        public Builder generator(Function<RegistryAccess, ChunkGenerator> factory) {
            this.source = new LevelSource.GeneratorSupplier(factory);
            return this;
        }

        /**
         * Copies the chunks of a level that is not loaded, with the default options.
         *
         * @param source the key of the level to copy
         * @return this builder
         */
        public Builder copyOf(ResourceKey<Level> source) {
            return this.copyOf(source, CopyOptions.defaults());
        }

        /**
         * Copies the chunks of a level that is not loaded.
         *
         * @param source the key of the level to copy
         * @param options the options of the copy
         * @return this builder
         */
        public Builder copyOf(ResourceKey<Level> source, CopyOptions options) {
            this.source = new LevelSource.CopyLevel(source, options);
            return this;
        }

        /**
         * Copies the chunks of a dimension from a {@code .zip} archive.
         *
         * @param archive the path of the archive
         * @param dimension the dimension to copy from a world save, or {@code null} for the overworld
         * @param options the options of the copy
         * @return this builder
         */
        public Builder copyOfArchive(Path archive, @Nullable String dimension, CopyOptions options) {
            this.source = new LevelSource.CopyArchive(archive, dimension, options);
            return this;
        }

        /**
         * Sets the source of the chunks.
         *
         * @param source the source of the chunks
         * @return this builder
         */
        public Builder source(LevelSource source) {
            this.source = Objects.requireNonNull(source);
            return this;
        }

        /**
         * Sets the dimension type. It must be in the dimension type registry when the level is created.
         *
         * @param dimensionType the key of the dimension type
         * @return this builder
         */
        public Builder dimensionType(ResourceKey<DimensionType> dimensionType) {
            this.dimensionType = Objects.requireNonNull(dimensionType);
            this.newDimensionType = null;
            return this;
        }

        /**
         * Uses a dimension type that is added while the server runs if no type with the key exists. This needs
         * {@code runtimeDimensionTypesEnabled} in the settings. Players who enter the level are reconfigured first,
         * which works like a relog. A type with the key that exists is used if it is equal, and refused otherwise. The
         * type is added before the level is created and stays, even if the creation then fails.
         *
         * @param key the key of the dimension type
         * @param dimensionType the dimension type
         * @return this builder
         */
        public Builder newDimensionType(ResourceLocation key, DimensionType dimensionType) {
            this.dimensionType = ResourceKey.create(Registries.DIMENSION_TYPE, key);
            this.newDimensionType = Objects.requireNonNull(dimensionType);
            return this;
        }

        /**
         * Sets the dimension type from its id.
         *
         * @param dimensionType the id of the dimension type, parsed as a {@link ResourceLocation}
         * @return this builder
         */
        public Builder dimensionType(String dimensionType) {
            return this.dimensionType(ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.parse(dimensionType)));
        }

        /**
         * Sets where the level keeps its files.
         *
         * @param storage the storage mode
         * @return this builder
         */
        public Builder storage(StorageMode storage) {
            this.storage = Objects.requireNonNull(storage);
            return this;
        }

        /**
         * Sets where each player goes when the level is removed. If the function fails or gives a level that is not
         * loaded, the player goes to the world spawn.
         *
         * @param exit gives the target position for a player
         * @return this builder
         */
        public Builder exit(Function<ServerPlayer, LevelPosition> exit) {
            this.exit = exit;
            return this;
        }

        /**
         * Sets the owner of the level. Without this, the owner is the calling addon, or Atlantis.
         *
         * @param owner the ID of the mod or addon that owns the level
         * @return this builder
         */
        public Builder owner(String owner) {
            this.owner = owner;
            return this;
        }

        /**
         * Gives the level its own world border. Without this, the border follows the border of the overworld.
         *
         * @param size the diameter of the border in blocks, centered on 0, 0
         * @return this builder
         * @throws IllegalArgumentException if the size is not positive
         */
        public Builder worldBorder(double size) {
            if (!(size > 0)) {
                throw new IllegalArgumentException("The world border size must be positive: " + size);
            }

            this.worldBorderSize = size;
            return this;
        }

        /**
         * Removes the level when the time runs out, counted from its creation. The time is wall-clock time, so it also
         * runs while the server is stopped. A persistent level that expired while the server was stopped is not
         * created again.
         *
         * @param duration the time until the level is removed
         * @return this builder
         * @throws IllegalArgumentException if the duration is not positive
         */
        public Builder expireAfter(Duration duration) {
            if (duration.isNegative() || duration.isZero()) {
                throw new IllegalArgumentException("The expiry must be positive: " + duration);
            }

            this.expireAfter = duration;
            this.expireAt = null;
            return this;
        }

        /**
         * Removes the level at a fixed time.
         *
         * @param time the time when the level is removed
         * @return this builder
         */
        public Builder expireAt(Instant time) {
            this.expireAt = Objects.requireNonNull(time);
            this.expireAfter = null;
            return this;
        }

        /**
         * Moves the files of a persistent level to the trash when it expires. Without this, the files stay.
         *
         * @return this builder
         */
        public Builder deleteFilesOnExpiry() {
            this.deleteFilesOnExpiry = true;
            return this;
        }

        /**
         * Replaces a different stored spec of a persistent level with the same key. Without this, the creation fails
         * with {@link RuntimeLevelException.Reason#SPEC_MISMATCH}, so that a changed generator never builds new chunks
         * next to old ones by mistake.
         *
         * @return this builder
         */
        public Builder replaceStoredSpec() {
            this.replaceStoredSpec = true;
            return this;
        }

        /**
         * Lets a persistent level use a dimension folder that already has data that no runtime level owns, for
         * example the folder of a level that was removed before. Without this, the creation fails with
         * {@link RuntimeLevelException.Reason#FOLDER_IN_USE}.
         *
         * @return this builder
         */
        public Builder reuseExistingFolder() {
            this.reuseExistingFolder = true;
            return this;
        }

        /**
         * Sets if the level is removed when the addon that created it is torn down. The default is {@code true}. A
         * tied persistent level keeps its files and its stored spec, is not created again by Atlantis at startup, and
         * is used again when the addon creates it with the same spec. An untied level stays when its addon is torn
         * down; if it uses classes of the addon, the addon then needs a restart before it can be reloaded or unloaded.
         * This has no effect on levels that a mod created.
         *
         * @param tiedToOwner {@code true} to remove the level with its addon
         * @return this builder
         */
        public Builder tiedToOwner(boolean tiedToOwner) {
            this.tiedToOwner = tiedToOwner;
            return this;
        }

        /**
         * Sets how many chunks an in-memory level may keep in memory. The world border, plus the view distance around
         * it, must fit in the cap. When the level goes over the cap anyway, {@code RUNTIME_LEVEL_CAP_REACHED} fires.
         * Without this, the default from the settings is used.
         *
         * @param chunkCap the maximum number of chunks in memory
         * @return this builder
         * @throws IllegalArgumentException if the cap is not positive
         */
        public Builder chunkCap(int chunkCap) {
            if (chunkCap <= 0) {
                throw new IllegalArgumentException("The chunk cap must be positive: " + chunkCap);
            }

            this.chunkCap = chunkCap;
            return this;
        }

        /**
         * Builds the spec.
         *
         * @return the new spec
         * @throws NullPointerException if no source is set
         */
        public RuntimeLevelSpec build() {
            return new RuntimeLevelSpec(this);
        }
    }
}

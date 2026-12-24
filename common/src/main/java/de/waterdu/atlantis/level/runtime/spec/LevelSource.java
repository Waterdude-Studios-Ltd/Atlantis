package de.waterdu.atlantis.level.runtime.spec;

import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

/**
 * Tells where the chunks of a runtime level come from.
 */
public sealed interface LevelSource permits LevelSource.Generator, LevelSource.GeneratorSupplier, LevelSource.CopyLevel, LevelSource.CopyArchive {

    /**
     * Checks if the source can be stored, so that a persistent level can be created again after a restart.
     *
     * @return {@code true} if the source can be stored
     */
    boolean isSerializable();

    /**
     * Generates chunks with a chunk generator registered with
     * {@link AtlantisLevelRegistry#registerChunkGenerator}.
     *
     * @param key the key of the registered chunk generator
     * @param args the arguments for the chunk generator function
     */
    record Generator(ResourceLocation key, List<String> args) implements LevelSource {

        /**
         * Creates the source with a copy of the arguments.
         *
         * @param key the key of the registered chunk generator
         * @param args the arguments for the chunk generator function
         */
        public Generator {
            args = List.copyOf(args);
        }

        /**
         * Can be stored, because it has only a key and strings.
         *
         * @return always {@code true}
         */
        @Override
        public boolean isSerializable() {
            return true;
        }
    }

    /**
     * Gets the source of the chunk generator of the level. For a copy, this is the generator for the chunks that the
     * copy does not contain.
     *
     * @return the generator source
     */
    default LevelSource generatorSource() {
        return this;
    }

    /**
     * Copies the chunks of a level that is not loaded, for example a startup level that failed to load, or a
     * persistent runtime level that was removed with its files kept. A loaded level cannot be copied yet.
     *
     * @param source the key of the level to copy
     * @param options the options of the copy
     */
    record CopyLevel(ResourceKey<Level> source, CopyOptions options) implements LevelSource {

        /**
         * Can be stored, because its generator for missing chunks can be stored. After a restart, the level uses its
         * own copied files and does not copy again.
         *
         * @return always {@code true}
         */
        @Override
        public boolean isSerializable() {
            return true;
        }

        /**
         * Gets the generator for the chunks that the copy does not contain.
         *
         * @return the generator of the options
         */
        @Override
        public LevelSource generatorSource() {
            return this.options.generator();
        }
    }

    /**
     * Copies the chunks of a dimension from a {@code .zip} archive. The archive is a single dimension folder (with
     * {@code region}, {@code entities} and {@code poi} at its root or in one top-level folder) or a full world save
     * (with {@code level.dat}), in which case {@code dimension} picks the dimension.
     *
     * @param archive the path of the archive
     * @param dimension the dimension to copy from a world save, for example {@code minecraft:the_nether}, or
     *     {@code null} for the overworld
     * @param options the options of the copy
     */
    record CopyArchive(Path archive, @Nullable String dimension, CopyOptions options) implements LevelSource {

        /**
         * Can be stored, because its generator for missing chunks can be stored. After a restart, the level uses its
         * own copied files and does not extract again.
         *
         * @return always {@code true}
         */
        @Override
        public boolean isSerializable() {
            return true;
        }

        /**
         * Gets the generator for the chunks that the copy does not contain.
         *
         * @return the generator of the options
         */
        @Override
        public LevelSource generatorSource() {
            return this.options.generator();
        }
    }

    /**
     * Generates chunks with a chunk generator that a function creates. It cannot be stored, so only levels that are
     * not persistent can use it.
     *
     * @param factory creates the chunk generator from the registries of the server
     */
    record GeneratorSupplier(Function<RegistryAccess, ChunkGenerator> factory) implements LevelSource {

        /**
         * Cannot be stored, because it holds a function.
         *
         * @return always {@code false}
         */
        @Override
        public boolean isSerializable() {
            return false;
        }
    }
}

package de.waterdu.atlantis.level.runtime.spec;

import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;

import java.util.List;
import java.util.Objects;

/**
 * Options for a runtime level that copies the chunks of another level or of an archive.
 *
 * @param includeData {@code true} to also copy the {@code data} folder, except the forced chunks in
 *     {@code chunks.dat}. The default is {@code false}, because saved data such as raids belongs to the source.
 * @param generator the chunk generator for chunks that the copy does not contain. The default is
 *     {@link AtlantisLevelRegistry#VOID_CHUNK_GENERATOR}.
 * @param allowHeightMismatch {@code true} to copy chunks with blocks outside the height of the dimension type of the
 *     level. Those blocks are lost. The default is {@code false}, which refuses such a copy.
 */
public record CopyOptions(boolean includeData, LevelSource.Generator generator, boolean allowHeightMismatch) {

    /**
     * Creates the options.
     *
     * @param includeData {@code true} to also copy the {@code data} folder, except {@code chunks.dat}
     * @param generator the chunk generator for chunks that the copy does not contain
     * @param allowHeightMismatch {@code true} to copy chunks with blocks outside the height of the dimension type
     */
    public CopyOptions {
        Objects.requireNonNull(generator);
    }

    /**
     * Gets the default options: no data folder, the void generator for missing chunks, and no height mismatch.
     *
     * @return the default options
     */
    public static CopyOptions defaults() {
        return new CopyOptions(false, new LevelSource.Generator(AtlantisLevelRegistry.VOID_CHUNK_GENERATOR, List.of()), false);
    }

    /**
     * Copies these options with the {@code data} folder included or not.
     *
     * @param includeData {@code true} to also copy the {@code data} folder, except {@code chunks.dat}
     * @return the new options
     */
    public CopyOptions withIncludeData(boolean includeData) {
        return new CopyOptions(includeData, this.generator, this.allowHeightMismatch);
    }

    /**
     * Copies these options with another generator for missing chunks.
     *
     * @param generator the chunk generator for chunks that the copy does not contain
     * @return the new options
     */
    public CopyOptions withGenerator(LevelSource.Generator generator) {
        return new CopyOptions(this.includeData, generator, this.allowHeightMismatch);
    }

    /**
     * Copies these options with height mismatches allowed or not.
     *
     * @param allowHeightMismatch {@code true} to copy chunks with blocks outside the height of the dimension type
     * @return the new options
     */
    public CopyOptions withAllowHeightMismatch(boolean allowHeightMismatch) {
        return new CopyOptions(this.includeData, this.generator, allowHeightMismatch);
    }
}

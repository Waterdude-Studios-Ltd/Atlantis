package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.level.runtime.spec.StorageMode;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link MemoryLevels} and the chunk cap of {@link RuntimeLevelSpec}.
 */
@MinecraftBootstrapped
class MemoryLevelsTest {

    /**
     * Forgets the registered levels.
     */
    @AfterEach
    void clear() {
        MemoryLevels.clear();
    }

    /**
     * Creates a runtime level for an in-memory spec.
     *
     * @param path the path of the key
     * @return the runtime level
     */
    private static RuntimeLevel level(String path) {
        var spec = RuntimeLevelSpec.builder("test", path).generator(AtlantisLevelRegistry.VOID_CHUNK_GENERATOR).storage(StorageMode.MEMORY).worldBorder(64).build();
        return new RuntimeLevel(spec, "test", null);
    }

    /**
     * Checks that only the IO of registered levels is blocked, and reads only for levels that are not copies.
     */
    @Test
    void blocksOnlyRegisteredLevels() {
        var generated = level("generated");
        var copied = level("copied");
        MemoryLevels.register(generated, true, 100);
        MemoryLevels.register(copied, false, 100);

        assertThat(MemoryLevels.blocksWrites(new RegionStorageInfo("world", generated.key(), "chunk"))).isTrue();
        assertThat(MemoryLevels.blocksReads(new RegionStorageInfo("world", generated.key(), "entities"))).isTrue();
        assertThat(MemoryLevels.blocksWrites(new RegionStorageInfo("world", copied.key(), "poi"))).isTrue();
        assertThat(MemoryLevels.blocksReads(new RegionStorageInfo("world", copied.key(), "chunk"))).isFalse();
        assertThat(MemoryLevels.blocksWrites(new RegionStorageInfo("world", Level.OVERWORLD, "chunk"))).isFalse();
        assertThat(MemoryLevels.blocksReads(new RegionStorageInfo("world", Level.OVERWORLD, "chunk"))).isFalse();

        MemoryLevels.unregister(generated.key(), null);
        assertThat(MemoryLevels.blocksWrites(new RegionStorageInfo("world", generated.key(), "chunk"))).isFalse();
    }

    /**
     * Checks the estimate of the chunks that an in-memory level can load, which counts the view distance plus 2 around
     * the border.
     */
    @Test
    void estimateCountsTheViewDistanceAroundTheBorder() {
        assertThat(MemoryLevels.estimateChunks(64, 0)).isEqualTo(81);
        assertThat(MemoryLevels.estimateChunks(64, 10)).isEqualTo(29L * 29);
        assertThat(MemoryLevels.estimateChunks(65, 0)).isEqualTo(100);
    }

    /**
     * Checks that the estimate of a border that is larger than the game allows is the estimate of the largest border,
     * and does not overflow.
     */
    @Test
    void estimateOfAHugeBorderDoesNotOverflow() {
        var largest = MemoryLevels.estimateChunks(WorldBorder.MAX_SIZE, 10);

        assertThat(largest).isGreaterThan(1_000_000_000_000L);
        assertThat(MemoryLevels.estimateChunks(Double.MAX_VALUE, 10)).isEqualTo(largest);
        assertThat(MemoryLevels.estimateChunks(Double.POSITIVE_INFINITY, 10)).isEqualTo(largest);
    }

    /**
     * Checks that the chunk cap must be positive and defaults to the settings.
     */
    @Test
    void chunkCap() {
        var builder = RuntimeLevelSpec.builder("test", "cap").generator(AtlantisLevelRegistry.VOID_CHUNK_GENERATOR);

        assertThat(builder.build().chunkCap()).isNull();
        assertThat(builder.chunkCap(500).build().chunkCap()).isEqualTo(500);
        assertThatThrownBy(() -> builder.chunkCap(0)).isInstanceOf(IllegalArgumentException.class);
    }
}

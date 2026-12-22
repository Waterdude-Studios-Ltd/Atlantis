package de.waterdu.atlantis.level.chunk;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link AtlantisChunkStorage} keeps a chunk in one of its two sets only.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AtlantisChunkStorageTest {

    private static final AtlantisChunk CHUNK = new AtlantisChunk("mod", ConfigurableLevel.of("minecraft:overworld"), 3, 4);

    /**
     * Checks that a permanent load of a transient chunk makes the chunk permanent.
     */
    @Test
    void aPermanentLoadReplacesTheTransientEntry() {
        var storage = new AtlantisChunkStorage();

        storage.addChunk(CHUNK, false);
        storage.addChunk(CHUNK, true);

        assertThat(storage.permanentChunks()).containsExactly(CHUNK);
        assertThat(storage.transientChunks()).isEmpty();
    }

    /**
     * Checks that a transient load of a permanent chunk keeps the chunk permanent.
     */
    @Test
    void aTransientLoadKeepsThePermanentEntry() {
        var storage = new AtlantisChunkStorage();

        storage.addChunk(CHUNK, true);
        storage.addChunk(CHUNK, false);

        assertThat(storage.permanentChunks()).containsExactly(CHUNK);
        assertThat(storage.transientChunks()).isEmpty();
    }
}

package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that a server start writes no rows of {@link Database} storage.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class DatabaseWriteAfterReadTest {

    /**
     * Checks that database storage does not write its rows after a read, so that a start does not write rows that did
     * not change, and does not put this server's copy over the rows of other servers.
     */
    @Test
    void aStartWritesNoRows() {
        assertThat(new Database("jdbc:mysql://localhost:1/none", "start", 1).writeAfterRead()).isFalse();
    }
}

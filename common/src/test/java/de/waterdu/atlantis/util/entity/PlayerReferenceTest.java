package de.waterdu.atlantis.util.entity;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link PlayerReference}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PlayerReferenceTest {

    /**
     * Checks that a player whose name is not in the name cache has the name {@code "?"}, and that a known name is
     * used.
     */
    @Test
    void anUnknownNameIsAQuestionMark() {
        StorageTestConfigs.registerFor(Atlantis.ID, UUIDNameCache.class, "uuids.json", new Volatile());
        var known = UUID.randomUUID();
        UUIDNameCache.add("Steve", known);

        assertThat(PlayerReference.get(UUID.randomUUID()).name()).isEqualTo("?");
        assertThat(PlayerReference.get(known).name()).isEqualTo("Steve");
    }
}

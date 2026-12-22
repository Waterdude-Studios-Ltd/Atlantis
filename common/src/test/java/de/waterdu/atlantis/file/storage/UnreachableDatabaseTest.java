package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the registration of a config whose database cannot be reached: the data is not available, and the calls of the
 * config still work.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class UnreachableDatabaseTest {

    /**
     * Checks that the config registers with an {@link Unavailable} storage, and that a joining player has no data.
     */
    @Test
    void theConfigRegistersWithoutItsData() {
        var config = StorageTestConfigs.register(DatabaseFixtures.PlayerRecord.class, "unreachable", unreachable());
        var player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(UUID.randomUUID());

        AtlantisConfig.onPlayerJoin(player);

        assertThat(config.storage()).isInstanceOf(Unavailable.class);
        assertThat(AtlantisConfigProxy.of(StorageTestConfigs.MOD).loadedData(DatabaseFixtures.PlayerRecord.class, player.getUUID())).isNull();
    }

    /**
     * Checks that a config that is registered already stays when it registers again and its database cannot be reached.
     * This was so before the config of a new class got an {@link Unavailable} storage, and must stay so.
     */
    @Test
    void aRegisteredConfigStays() {
        var config = StorageTestConfigs.register(DatabaseFixtures.PlayerRecord.class, "again", new Volatile());

        assertThat(StorageTestConfigs.register(DatabaseFixtures.PlayerRecord.class, "again", unreachable())).isSameAs(config);
    }

    /**
     * Creates a storage of a database on a port that nothing listens on.
     *
     * @return the storage
     */
    private static Database unreachable() {
        return new Database("jdbc:mysql://127.0.0.1:1/", "unreachable", 0, 1, 500, 600000, 0);
    }
}

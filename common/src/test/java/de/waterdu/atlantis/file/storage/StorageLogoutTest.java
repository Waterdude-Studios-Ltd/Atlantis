package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static de.waterdu.atlantis.file.StorageTestConfigs.awaitUntil;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests how {@link Storage#onPlayerLeave} saves and evicts the data of a player that logs out.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class StorageLogoutTest {

    private Settings.EvictionMode previousEviction;

    /**
     * Makes every config evict player data at logout.
     */
    @BeforeEach
    void evictAlways() {
        this.previousEviction = Settings.get().getPlayerDataEvictionAlgorithm();
        Settings.get().setPlayerDataEvictionAlgorithm(Settings.EvictionMode.ALWAYS);
    }

    /**
     * Restores the eviction setting.
     */
    @AfterEach
    void restoreEviction() {
        Settings.get().setPlayerDataEvictionAlgorithm(this.previousEviction);
    }

    /**
     * Checks that data whose logout write fails stays in memory and waits for the next save.
     */
    @Test
    void dataStaysInMemoryWhenTheLogoutWriteFails() {
        var storage = new WriteResults(false);
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);

        storage.onPlayerLeave(config, player(data.uuid()));

        awaitUntil("the logout write runs", () -> storage.writes.get() == 1);
        awaitUntil("the data is queued again", () -> config.markSaved(data.uuid()));
        assertThat(config.uuidDataMap()).containsKey(data.uuid());
    }

    /**
     * Checks that data whose logout write succeeds is evicted.
     */
    @Test
    void dataIsEvictedWhenTheLogoutWriteSucceeds() {
        var storage = new WriteResults(true);
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);

        storage.onPlayerLeave(config, player(data.uuid()));

        awaitUntil("the data is evicted", () -> !config.uuidDataMap().containsKey(data.uuid()));
    }

    /**
     * Creates a mocked player with the given UUID.
     *
     * @param uuid the UUID of the player
     * @return the player
     */
    private static ServerPlayer player(UUID uuid) {
        var player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(uuid);
        return player;
    }

    /**
     * Keeps data in memory, and completes every specific write with a fixed result.
     */
    static class WriteResults extends Volatile {

        private final boolean result;
        private final AtomicInteger writes = new AtomicInteger();

        /**
         * Creates a storage whose specific writes complete with the given result.
         *
         * @param result the result of every specific write
         */
        WriteResults(boolean result) {
            this.result = result;
        }

        /**
         * Counts the write and completes it with the fixed result.
         *
         * @param config the config of the data
         * @param data the data instance to write
         * @param <T> the configuration type
         * @return a future of the fixed result
         */
        @Override
        public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
            this.writes.incrementAndGet();
            return CompletableFuture.completedFuture(this.result);
        }
    }
}

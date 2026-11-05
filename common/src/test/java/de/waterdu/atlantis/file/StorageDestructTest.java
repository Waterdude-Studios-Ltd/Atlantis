package de.waterdu.atlantis.file;

import de.waterdu.atlantis.file.ConfigFixtures.SampleConfiguration;
import de.waterdu.atlantis.file.ConfigFixtures.SampleData;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that storages release their resources once when the game ends.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class StorageDestructTest {

    /**
     * Checks that a storage that two configs share is destructed once, and that a second call does nothing.
     */
    @Test
    void aSharedStorageIsDestructedOnce() {
        var shared = new CountingStorage();
        var own = new CountingStorage();
        StorageTestConfigs.register(SampleConfiguration.class, "first.json", shared);
        StorageTestConfigs.register(SampleData.class, "second", shared);
        StorageTestConfigs.register(ConfigFixtures.SampleNamedData.class, "third", own);

        AtlantisConfig.destructAll();
        AtlantisConfig.destructAll();

        assertThat(shared.destructs.get()).isEqualTo(1);
        assertThat(own.destructs.get()).isEqualTo(1);
    }

    /**
     * Checks that a dedicated server destructs the storages when it stops. The test loader is a dedicated server.
     *
     * @param loader the test mod loader
     */
    @Test
    void aDedicatedServerDestructsTheStoragesWhenItStops(TestModLoader loader) {
        var storage = new CountingStorage();
        StorageTestConfigs.register(SampleData.class, "data", storage);

        loader.onServerStopped();

        assertThat(storage.destructs.get()).isEqualTo(1);
    }

    /**
     * Checks that a config that registers again replaces the old one for logins, and that the old storage releases
     * its resources.
     */
    @Test
    void registeringAgainReplacesTheOldConfig() {
        var old = new CountingStorage();
        var first = StorageTestConfigs.register(ConfigFixtures.SamplePlayerData.class, "players", old);
        var second = StorageTestConfigs.register(ConfigFixtures.SamplePlayerData.class, "players", new CountingStorage());

        assertThat(AtlantisConfig.playerConfigs()).contains(second).doesNotContain(first);
        assertThat(old.destructs.get()).isEqualTo(1);
    }

    /**
     * Keeps data in memory, and counts how often it is destructed.
     */
    static class CountingStorage extends Volatile {

        private final AtomicInteger destructs = new AtomicInteger();

        /**
         * Counts the call.
         *
         * @param config the config that uses this storage
         * @param <T> the configuration type
         */
        @Override
        public <T extends Configuration> void destruct(Config<T> config) {
            this.destructs.incrementAndGet();
        }
    }
}

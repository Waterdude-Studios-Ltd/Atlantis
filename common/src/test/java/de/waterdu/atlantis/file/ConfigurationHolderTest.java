package de.waterdu.atlantis.file;

import de.waterdu.atlantis.file.ConfigFixtures.SampleConfiguration;
import de.waterdu.atlantis.file.storage.Flatfile;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;

import static de.waterdu.atlantis.file.ConfigTestSupport.register;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Tests {@link ConfigurationHolder}, in particular a fetch while the configs of the mod are not ready, which reads the
 * config from storage and invalidates the holder.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ConfigurationHolderTest {

    /**
     * Checks that a fetch from a storage whose read completes at once does not recurse.
     */
    @Test
    void aFetchWhileNotReadyFromAnInstantStorageDoesNotRecurse() {
        register(SampleConfiguration.class, new Volatile());
        AtlantisConfig.markUnready(ConfigFixtures.MOD);

        var configuration = ConfigurationHolder.of(ConfigFixtures.MOD, SampleConfiguration.class).get();

        assertThat(configuration).isNotNull();
    }

    /**
     * Checks that a fetch from a storage that reads on another thread does not deadlock.
     */
    @Test
    void aFetchWhileNotReadyFromAnAsyncStorageDoesNotDeadlock() {
        register(SampleConfiguration.class, new Flatfile());
        AtlantisConfig.markUnready(ConfigFixtures.MOD);

        var configuration = assertTimeoutPreemptively(Duration.ofSeconds(60), () -> ConfigurationHolder.of(ConfigFixtures.MOD, SampleConfiguration.class).get());

        assertThat(configuration).isNotNull();
    }

    /**
     * Checks that an invalidation makes the next fetch get the configuration again.
     */
    @Test
    void anInvalidationFetchesAgain() {
        var config = register(SampleConfiguration.class, new Volatile());
        var holder = ConfigurationHolder.of(ConfigFixtures.MOD, SampleConfiguration.class);
        var first = holder.get();
        var replacement = new SampleConfiguration();
        config.container().set(config, replacement);

        ConfigurationHolder.invalidateOf(SampleConfiguration.class);

        assertThat(holder.get()).isSameAs(replacement).isNotSameAs(first);
    }
}

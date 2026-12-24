package de.waterdu.atlantis.file;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.button.Decorations;
import de.waterdu.atlantis.ui.test.TestPage;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static de.waterdu.atlantis.file.ConfigTestSupport.await;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link AtlantisData}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AtlantisDataTest {

    /**
     * Checks that a read of the {@link Decorations} config maps the decorations, also when the read completes before
     * any other code could add a task for it.
     */
    @Test
    void aReadOfTheDecorationsMapsThem() {
        AtlantisData.listenForDecorationReads();
        var config = ConfigTestSupport.registerFor(Atlantis.ID, Decorations.class, "ui", new Volatile());
        config.put(new Decorations(TestPage.class.getName()));

        await(config.read());

        assertThat(AtlantisData.decorations(TestPage.class)).isNotNull();
    }

    /**
     * Checks that the thread count of the settings applies when their read ends, and that nothing applies before. The configs
     * are ready before that, and then the settings still give their defaults.
     */
    @Test
    void theSettingsApplyAfterTheirRead() {
        var size = Atlantis.THREAD_POOL.getPool().getCorePoolSize();
        var read = new CompletableFuture<Boolean>();
        var stored = new Settings();
        stored.setThreads(size + 3);
        stored.setUseAsyncAutosaver(false);
        stored.setLeaderboardRecalculateGapSeconds(0);
        ConfigTestSupport.registerFor(Atlantis.ID, Settings.class, "atlantis.aon", new Volatile() {

            /**
             * Gives the stored settings when the test ends the read.
             *
             * @param config the config of the settings
             * @param skipNulls has no effect
             * @param <T> the configuration type
             * @return the read of the test
             */
            @Override
            @SuppressWarnings("unchecked")
            public <T extends Configuration> CompletableFuture<Boolean> read(Config<T> config, boolean skipNulls) {
                return read.thenApply(result -> {
                    config.container().set(config, (T) stored);
                    return result;
                });
            }
        });
        AtlantisConfig.postRegistration(Atlantis.ID);

        try {
            AtlantisData.applySettingsWhenRead(60_000L);
            assertThat(Atlantis.THREAD_POOL.getPool().getCorePoolSize()).as("while the read runs").isEqualTo(size);

            read.complete(true);
            assertThat(Atlantis.THREAD_POOL.getPool().getCorePoolSize()).as("after the read").isEqualTo(size + 3);
        } finally {
            Atlantis.THREAD_POOL.setSize(size);
        }
    }

    /**
     * Checks that one warning says that the settings did not apply when their read does not end.
     */
    @Test
    void aReadThatNeverEndsGivesOneWarning() {
        ConfigTestSupport.registerFor(Atlantis.ID, Settings.class, "atlantis.aon", new Volatile() {

            /**
             * Starts a read that never ends.
             *
             * @param config the config of the settings
             * @param skipNulls has no effect
             * @param <T> the configuration type
             * @return a future that does not complete
             */
            @Override
            public <T extends Configuration> CompletableFuture<Boolean> read(Config<T> config, boolean skipNulls) {
                return new CompletableFuture<>();
            }
        });
        AtlantisConfig.postRegistration(Atlantis.ID);

        try (var log = LogCapture.atlantis()) {
            AtlantisData.applySettingsWhenRead(10L);

            ConfigTestSupport.awaitUntil("the warning", () -> !AtlantisDataTest.warnings(log).isEmpty());
            assertThat(AtlantisDataTest.warnings(log)).hasSize(1).first().asString().contains("have not applied yet");
        }
    }

    /**
     * Gets the warnings about the settings file. A task that another test left can log other warnings.
     *
     * @param log the captured log
     * @return the messages
     */
    private static List<String> warnings(LogCapture log) {
        return log.events(Level.WARN).stream().map(event -> event.getMessage().getFormattedMessage()).filter(message -> message.contains("atlantis.aon")).toList();
    }

    /**
     * Checks that the automatic thread count is two per Atlantis mod plus one, but never less than
     * {@link Atlantis#DEFAULT_THREADS}.
     *
     * @param atlantisMods the number of Atlantis mods
     * @param threads the expected thread count
     */
    @ParameterizedTest
    @CsvSource({
            "0, 4",
            "1, 4",
            "2, 5",
            "5, 11",
    })
    void automaticThreadCountNeverDropsBelowTheDefault(int atlantisMods, int threads) {
        assertThat(AtlantisData.automaticThreadCount(atlantisMods)).isEqualTo(threads).isGreaterThanOrEqualTo(Atlantis.DEFAULT_THREADS);
    }
}

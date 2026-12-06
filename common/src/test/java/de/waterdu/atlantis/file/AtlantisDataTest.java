package de.waterdu.atlantis.file;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.Decorations;
import de.waterdu.atlantis.ui.test.TestPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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

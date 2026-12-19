package de.waterdu.atlantis.file;

import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Flatfile;
import de.waterdu.atlantis.file.storage.Storage;
import de.waterdu.atlantis.file.storage.Unavailable;
import de.waterdu.atlantis.file.storage.Volatile;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the rules for the storage that a provider config chooses, such as the storage of the player data of an addon
 * that its settings choose.
 */
class ProvidedStorageTest {

    private static final String MOD = "provided_test";

    /**
     * Checks that a provider with its defaults, as on a new server without a file, gives its default choice.
     */
    @Test
    void aProviderWithoutAFileGivesItsDefaultChoice() {
        var storage = AtlantisConfigFinder.provide(MOD, Settings.class, "playerStorage", new Settings(), Map.of());

        assertThat(storage).isInstanceOf(Volatile.class);
    }

    /**
     * Checks that a provider that reads its file gives the storage of the file, with the mod ID when the method takes
     * it.
     */
    @Test
    void aProviderGivesTheStorageOfItsFile() {
        var settings = new Settings();
        settings.useDatabase = true;

        var storage = AtlantisConfigFinder.provide(MOD, Settings.class, "playerStorage", settings, Map.of());

        assertThat(storage).isSameAs(Settings.DATABASE);
        assertThat(settings.mod).isEqualTo(MOD);
    }

    /**
     * Checks that a provider whose file fails to read gives no storage of its defaults, but an unavailable storage.
     */
    @Test
    void aFileThatFailsToReadMakesTheDataUnavailable() {
        var settings = new Settings();

        var storage = AtlantisConfigFinder.provide(MOD, Settings.class, "playerStorage", settings, Map.of("config.json", "Expected BEGIN_OBJECT"));

        assertThat(storage).isInstanceOf(Unavailable.class);
        assertThat(((Unavailable) storage).reason()).contains("config.json");
        assertThat(settings.mod).as("the provider was not asked").isNull();
    }

    /**
     * Checks that a provider config that could not be read makes the data unavailable.
     */
    @Test
    void aProviderThatCouldNotBeReadMakesTheDataUnavailable() {
        var storage = AtlantisConfigFinder.provide(MOD, Settings.class, "playerStorage", null, Map.of());

        assertThat(storage).isInstanceOf(Unavailable.class);
    }

    /**
     * Checks that a provider that throws, as for a database that cannot be reached, or that gives {@code null}, makes
     * the data unavailable.
     */
    @Test
    void aProviderThatFailsMakesTheDataUnavailable() {
        var throwing = AtlantisConfigFinder.provide(MOD, Settings.class, "unreachable", new Settings(), Map.of());
        var none = AtlantisConfigFinder.provide(MOD, Settings.class, "none", new Settings(), Map.of());

        assertThat(throwing).isInstanceOf(Unavailable.class);
        assertThat(((Unavailable) throwing).reason()).contains("Connection refused");
        assertThat(none).isInstanceOf(Unavailable.class);
    }

    /**
     * Checks that a missing provider method, or one that gives no storage, keeps the default storage, as before. It is
     * a fault of the code, the same at each start.
     */
    @Test
    void aFaultOfTheCodeKeepsTheDefaultStorage() {
        assertThat(AtlantisConfigFinder.provide(MOD, Settings.class, "missing", new Settings(), Map.of())).isInstanceOf(Flatfile.class);
        assertThat(AtlantisConfigFinder.provide(MOD, Settings.class, "notAStorage", new Settings(), Map.of())).isInstanceOf(Flatfile.class);
    }

    /**
     * A provider config, as the settings of an addon that choose the storage of its player data.
     */
    public static final class Settings implements Configuration {

        static final Storage DATABASE = new Volatile();

        private boolean useDatabase;
        private String mod;

        public Storage playerStorage(String modId) {
            this.mod = modId;
            return this.useDatabase ? DATABASE : new Volatile();
        }

        public Storage unreachable() {
            throw new IllegalStateException("Connection refused");
        }

        public Storage none() {
            return null;
        }

        public String notAStorage() {
            return "flatfile";
        }
    }
}

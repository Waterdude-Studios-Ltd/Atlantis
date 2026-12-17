package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.auto.BasicConfiguration;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.mod.Mods;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the loads of the configs of a Tine in its unit tests: {@link TineTesting#clearConfigs()} gives back the load
 * state from before {@link TineTesting#configs(Class[])}, and {@link TineTesting#beginLoad(String)} starts a load that
 * the test ends.
 */
class TineTestingLoadsTest {

    private static final String MOD = "tine_testing_loads";
    private static final AtlantisConfigProxy.Impl CONFIG = AtlantisConfigProxy.of(MOD);

    /**
     * Starts each test without a mod loader, as a Tine test starts.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        TineTesting.bootstrap();
    }

    /**
     * Removes the configs and the mod loader, so that the other tests of Atlantis start as before.
     */
    @AfterEach
    void reset() {
        TineTesting.clearConfigs();
        Mods.resetForTesting();
    }

    /**
     * Checks that the configs of a test load at once, and that {@link TineTesting#clearConfigs()} makes the Tine load
     * again as before its first load, so that the order of the test classes does not matter.
     */
    @Test
    void clearConfigsGivesBackTheStateBeforeTheFirstLoad() {
        var first = CONFIG.loaded();

        assertThat(CONFIG.isLoading()).isTrue();

        TineTesting.configs(LoadSettings.class);

        assertThat(CONFIG.isLoading()).isFalse();
        assertThat(CONFIG.loaded()).isCompletedWithValue(true);

        TineTesting.clearConfigs();

        assertThat(CONFIG.isLoading()).isTrue();
        assertThat(CONFIG.loaded()).isSameAs(first).isNotDone();
    }

    /**
     * Checks that a load that the test begins keeps the Tine loading, and that the tasks that wait for it run when the
     * test completes or fails it.
     */
    @Test
    void aLoadThatTheTestBeginsEndsWhenTheTestEndsIt() {
        TineTesting.configs(LoadSettings.class);
        var load = TineTesting.beginLoad(MOD);
        var waited = CONFIG.loaded().thenApply(success -> success ? "loaded" : "failed");

        assertThat(CONFIG.isLoading()).isTrue();
        assertThat(waited).isNotDone();

        load.complete();

        assertThat(waited).isCompletedWithValue("loaded");
        assertThat(CONFIG.isLoading()).isFalse();

        var failed = TineTesting.beginLoad(MOD);
        var after = CONFIG.loaded();
        failed.fail();

        assertThat(after).isCompletedWithValue(false);
        assertThat(CONFIG.isLoading()).isFalse();
    }

    /**
     * Checks that a load that the test begins without configs is undone by {@link TineTesting#clearConfigs()}.
     */
    @Test
    void clearConfigsUndoesALoadWithoutConfigs() {
        TineTesting.beginLoad(MOD).complete();

        assertThat(CONFIG.isLoading()).isFalse();

        TineTesting.clearConfigs();

        assertThat(CONFIG.isLoading()).isTrue();
    }

    /**
     * The settings of a Tine.
     */
    @BasicConfiguration(mod = MOD)
    public static final class LoadSettings implements Configuration {

        private int rows = 3;
    }
}

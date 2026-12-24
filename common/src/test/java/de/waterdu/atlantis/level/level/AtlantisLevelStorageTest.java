package de.waterdu.atlantis.level.level;

import com.google.gson.JsonDeserializer;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import net.minecraft.world.InteractionResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests which levels {@link AtlantisLevelStorage} has at the start of the game.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AtlantisLevelStorageTest {

    private static final String EXAMPLE = "atlantis:example";
    private static final String OWNER = "level_storage_test";
    private static final String ON = "create_default_atlantis_level: true\n";

    private final CountDownLatch slowRead = new CountDownLatch(1);
    private Path dir;

    /**
     * Finds the config classes, as the start of the game does.
     *
     * @param loader the test loader
     */
    @BeforeEach
    void start(TestModLoader loader) throws IOException {
        this.dir = AtlantisConfig.dirOf(Atlantis.ID).toPath();
        Files.createDirectories(this.dir);
        loader.annotated(FileBackedObject.class, Settings.class, AtlantisLevelStorage.class);
        Bootstrapper.bootstrap(loader);
        AtlantisConfigFinder.find();
    }

    /**
     * Lets a read that waits go on and waits for the end of the reads, so that none of them runs in a later test. Then removes
     * the type adapter of the test, which other tests would else read the settings with.
     */
    @AfterEach
    void release() {
        this.slowRead.countDown();
        assertThat(AtlantisConfig.reads(Atlantis.ID)).succeedsWithin(Duration.ofSeconds(60));
        AtlantisConfig.invalidateAddon(OWNER);
    }

    /**
     * Checks that the setting makes the example level, and stores it.
     */
    @Test
    void theSettingMakesTheExampleLevel() throws IOException {
        this.write("atlantis.aon", ON);

        assertThat(AtlantisLevelStorage.instance().levels()).containsOnlyKeys(EXAMPLE);
        assertThat(this.levels()).contains(EXAMPLE);
    }

    /**
     * Checks that a second registration of the settings, whose read does not end, does not lose the example level. This guards
     * against such a registration inside {@code instance()}, where nobody waits for the read and the settings give their
     * defaults, and it does the one that follows at the start of the game.
     */
    @Test
    void aSecondRegistrationOfTheSettingsDoesNotLoseTheExampleLevel() throws IOException {
        this.write("atlantis.aon", ON);
        this.holdTheSecondRegistration();

        assertThat(AtlantisLevelStorage.instance().levels()).containsOnlyKeys(EXAMPLE);

        AtlantisConfigFinder.init(false);
        assertThat(AtlantisConfig.find(Atlantis.ID, AtlantisLevelStorage.class).lastRead()).succeedsWithin(Duration.ofSeconds(60));
        assertThat(AtlantisLevelStorage.instance().levels()).containsOnlyKeys(EXAMPLE);
        assertThat(this.levels()).contains(EXAMPLE);
    }

    /**
     * Checks that a file without levels, as a start with the setting off writes it, counts as missing.
     *
     * @param content the content of the file
     */
    @ParameterizedTest
    @ValueSource(strings = {"{\n  \"levels\": {}\n}", "{}", ""})
    void aFileWithoutLevelsGetsTheExampleLevel(String content) throws IOException {
        this.write("atlantis.aon", ON);
        this.write(AtlantisLevelStorage.FILE_NAME, content);

        assertThat(AtlantisLevelStorage.instance().levels()).containsOnlyKeys(EXAMPLE);
        assertThat(this.levels()).contains(EXAMPLE);
    }

    /**
     * Checks that a file without levels gets none while the setting is off.
     */
    @Test
    void aFileWithoutLevelsStaysWithTheSettingOff() throws IOException {
        this.write("atlantis.aon", "create_default_atlantis_level: false\n");
        this.write(AtlantisLevelStorage.FILE_NAME, "{\n  \"levels\": {}\n}");

        assertThat(AtlantisLevelStorage.instance().levels()).isEmpty();
        assertThat(this.levels()).doesNotContain(EXAMPLE);
    }

    /**
     * Checks that a file with another level keeps exactly its levels.
     */
    @Test
    void aFileWithALevelStays() throws IOException {
        this.write("atlantis.aon", ON);
        this.write(AtlantisLevelStorage.FILE_NAME, "{\"levels\": {\"my:arena\": {\"level\": \"my:arena\", \"chunk_generator\": \"atlantis:superflat\", \"dimension_type\": \"minecraft:overworld\"}}}");

        assertThat(AtlantisLevelStorage.instance().levels()).containsOnlyKeys("my:arena");
        assertThat(this.levels()).contains("my:arena").doesNotContain(EXAMPLE);
    }

    /**
     * Checks that a file that cannot be read keeps its bytes.
     */
    @Test
    void aBrokenFileStays() throws IOException {
        var broken = "{\"levels\": {\"my:arena\": {";
        this.write("atlantis.aon", ON);
        this.write(AtlantisLevelStorage.FILE_NAME, broken);

        assertThat(AtlantisLevelStorage.instance().levels()).isEmpty();
        assertThat(this.levels()).isEqualTo(broken);
    }

    /**
     * Checks that there is no example level without a settings file.
     */
    @Test
    void noExampleLevelWithoutTheSetting() {
        assertThat(AtlantisLevelStorage.instance().levels()).isEmpty();
    }

    /**
     * Checks that a settings file that cannot be read makes no example level and stays as it is.
     */
    @Test
    void aBrokenSettingsFileMakesNoExampleLevel() throws IOException {
        var broken = "{ create_default_atlantis_level: true, [";
        this.write("atlantis.aon", broken);

        assertThat(AtlantisLevelStorage.instance().levels()).isEmpty();
        assertThat(Files.readString(this.dir.resolve("atlantis.aon"))).isEqualTo(broken);
    }

    /**
     * Holds each read of the settings that starts after they registered for the second time.
     */
    private void holdTheSecondRegistration() {
        var registrations = new AtomicInteger();
        Mods.modLoader().event(UEvent.REGISTER_CONFIG).listen(payload -> {
            if (payload.config().key().equals(Settings.class.getCanonicalName())) {
                registrations.incrementAndGet();
            }
            return InteractionResult.PASS;
        });
        AddonOwnership.runAs(OWNER, () -> AtlantisConfig.registerTypeAdapters(Atlantis.ID, builder -> builder.registerTypeAdapter(Settings.class, (JsonDeserializer<Settings>) (json, type, context) -> {
            if (registrations.get() >= 2) {
                this.await();
            }

            var settings = new Settings();
            settings.setCreateDefaultAtlantisLevel(json.getAsJsonObject().get("create_default_atlantis_level").getAsBoolean());
            return settings;
        })));
    }

    /**
     * Waits until the end of the test.
     */
    private void await() {
        try {
            this.slowRead.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * @return the content of {@code levels.json}
     */
    private String levels() throws IOException {
        return Files.readString(this.dir.resolve(AtlantisLevelStorage.FILE_NAME));
    }

    /**
     * Writes a file in the config folder of Atlantis.
     *
     * @param name the file name
     * @param content the content
     */
    private void write(String name, String content) throws IOException {
        Files.writeString(this.dir.resolve(name), content);
    }
}

package de.waterdu.atlantis;

import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.comment.AonComment;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link Settings}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class SettingsTest {

    /**
     * Checks that {@link Settings#get()} gives the same default settings each time before the Atlantis config is
     * ready.
     */
    @Test
    void defaultsBeforeAtlantisConfigIsReady() {
        var settings = Settings.get();

        assertThat(Settings.get()).isSameAs(settings);
        assertThat(settings.getDataSaveDelay()).isEqualTo(30);
        assertThat(settings.getScheduledTaskDelay()).isEqualTo(500);
    }

    /**
     * Checks that the limits of the decode time stay in a safe range, whatever the file says.
     */
    @Test
    void decodeTimesStayInTheirRange() {
        var settings = new Settings();

        assertThat(settings.getNetworkDecodeMillisPerSecond()).isEqualTo(30);
        assertThat(settings.getNetworkDecodeBurstMillis()).isEqualTo(300);
        assertThat(settings.getNetworkDecodeMessageMillis()).isEqualTo(50);

        settings.setNetworkDecodeMillisPerSecond(0);
        settings.setNetworkDecodeBurstMillis(-1);
        settings.setNetworkDecodeMessageMillis(0);

        assertThat(settings.getNetworkDecodeMillisPerSecond()).isEqualTo(5);
        assertThat(settings.getNetworkDecodeBurstMillis()).isEqualTo(100);
        assertThat(settings.getNetworkDecodeMessageMillis()).isEqualTo(20);

        settings.setNetworkDecodeMessageMillis(Integer.MAX_VALUE);

        assertThat(settings.getNetworkDecodeMessageMillis()).isEqualTo(100);

        settings.setNetworkDecodeMillisPerSecond(Integer.MAX_VALUE);
        settings.setNetworkDecodeBurstMillis(Integer.MAX_VALUE);

        assertThat(settings.getNetworkDecodeMillisPerSecond()).isEqualTo(500);
        assertThat(settings.getNetworkDecodeBurstMillis()).isEqualTo(10_000);
    }

    /**
     * Checks that the limit of the item packets stays in a safe range, and that only zero and less turn it off.
     */
    @Test
    void itemPacketTimeStaysInItsRange() {
        var settings = new Settings();

        assertThat(settings.getNetworkItemPacketMillisPerSecond()).isEqualTo(100);

        settings.setNetworkItemPacketMillisPerSecond(1);
        assertThat(settings.getNetworkItemPacketMillisPerSecond()).isEqualTo(20);

        settings.setNetworkItemPacketMillisPerSecond(Integer.MAX_VALUE);
        assertThat(settings.getNetworkItemPacketMillisPerSecond()).isEqualTo(1_000);

        settings.setNetworkItemPacketMillisPerSecond(0);
        assertThat(settings.getNetworkItemPacketMillisPerSecond()).isZero();

        settings.setNetworkItemPacketMillisPerSecond(-1);
        assertThat(settings.getNetworkItemPacketMillisPerSecond()).isZero();
    }

    /**
     * Checks that {@link Settings#get()} gives the loaded settings after the configs initialize, and that the
     * settings file is written with its comments.
     *
     * @param loader the test mod loader
     * @throws Exception if the file cannot be read or the wait is interrupted
     */
    @Test
    void loadedSettingsOnceAtlantisConfigIsReady(TestModLoader loader) throws Exception {
        var defaults = Settings.get();
        loader.annotated(FileBackedObject.class, Settings.class);
        Bootstrapper.bootstrap(loader);
        AtlantisConfigFinder.find();

        AtlantisConfigFinder.init(false);

        assertThat(Settings.get()).isNotSameAs(defaults);
        var file = AtlantisConfig.dirOf(Atlantis.ID).toPath().resolve("atlantis.aon");
        var deadline = System.currentTimeMillis() + 60_000;
        while (!(Files.exists(file) && Files.readString(file).contains("Atlantis global settings")) && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }

        assertThat(Files.readString(file)).contains("# Atlantis global settings");
    }

    /**
     * Checks that the {@code Default:} line of each commented setting gives the real default value. {@code N/A}
     * stands for an empty text.
     *
     * @throws IllegalAccessException if a field cannot be read
     */
    @Test
    void commentsGiveTheRealDefaults() throws IllegalAccessException {
        var defaults = new Settings();
        var wrong = new ArrayList<String>();
        for (var field : Settings.class.getDeclaredFields()) {
            var comment = field.getAnnotation(AonComment.class);
            if (comment == null || Modifier.isStatic(field.getModifiers())) {
                continue;
            }

            var stated = Arrays.stream(comment.value()).filter(line -> line.startsWith("Default: ")).map(line -> line.substring("Default: ".length())).findFirst();
            if (stated.isEmpty()) {
                continue;
            }

            field.setAccessible(true);
            var value = field.get(defaults);
            if (value instanceof Number || value instanceof Boolean || value instanceof String || value instanceof Enum<?>) {
                var text = String.valueOf(value);
                var matches = text.equalsIgnoreCase(stated.get()) || (text.isEmpty() && stated.get().equals("N/A"));
                if (!matches) {
                    wrong.add(field.getName() + " says " + stated.get() + " but is " + value);
                }
            }
        }

        assertThat(wrong).isEmpty();
    }
}

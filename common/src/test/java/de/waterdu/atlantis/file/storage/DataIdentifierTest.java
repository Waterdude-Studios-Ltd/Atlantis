package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.ConfigFixtures.IdentifiedData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static de.waterdu.atlantis.file.StorageTestConfigs.read;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that data is found by its identifier, and that two instances cannot write one file.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class DataIdentifierTest {

    /**
     * Checks that {@code byIdentifier} finds an instance in memory by its identifier, also through the config proxy.
     */
    @Test
    void byIdentifierFindsTheInstance() {
        var config = StorageTestConfigs.register(IdentifiedData.class, "identified", new Flatfile());
        var rock = new IdentifiedData("rock", 1);
        config.put(rock);

        assertThat(config.byIdentifier("rock")).isSameAs(rock);
        assertThat(AtlantisConfigProxy.of(StorageTestConfigs.MOD).byIdentifier(IdentifiedData.class, "rock")).isSameAs(rock);
        assertThat(config.byIdentifier("water")).isNull();
    }

    /**
     * Checks that a changed identifier finds the instance by the new identifier and not by the old one, and that a
     * save moves the instance to its new file name.
     *
     * @throws InterruptedException if the wait for the write is interrupted
     */
    @Test
    void aChangedIdentifierMovesTheFileName() throws InterruptedException {
        var config = StorageTestConfigs.register(IdentifiedData.class, "renamed", new Flatfile());
        var gym = new IdentifiedData("rock", 1);
        config.put(gym);
        gym.id = "stone";

        assertThat(config.byIdentifier("stone")).isSameAs(gym);
        assertThat(config.byIdentifier("rock")).isNull();
        assertThat(config.filenameDataMap()).containsOnlyKeys("stone.json");

        gym.id = "granite";
        assertThat(await(config.storage().writeSpecific(config, gym))).isTrue();

        assertThat(config.filenameDataMap()).containsOnlyKeys("granite.json");
        assertThat(dir("renamed").resolve("granite.json")).exists();
    }

    /**
     * Checks that a second instance with the identifier of another instance is logged, that its save is refused and
     * logged, and that the file keeps the data of the first instance.
     *
     * @throws InterruptedException if the wait for a write is interrupted
     */
    @Test
    void aSecondInstanceCannotWriteTheFileOfAnother() throws InterruptedException {
        var config = StorageTestConfigs.register(IdentifiedData.class, "duplicates", new Flatfile());
        var first = new IdentifiedData("rock", 1);
        var second = new IdentifiedData("rock", 2);
        config.put(first);
        assertThat(await(config.storage().writeSpecific(config, first))).isTrue();

        try (var log = LogCapture.atlantis()) {
            config.put(second);
            var written = await(config.storage().writeSpecific(config, second));

            assertThat(written).isFalse();
            assertThat(messages(log.events(Level.ERROR))).anySatisfy(message -> assertThat(message).contains("has the identifier 'rock'", first.uuid().toString()));
            assertThat(messages(log.events(Level.ERROR))).anySatisfy(message -> assertThat(message).contains("Did not save", second.uuid().toString(), first.uuid().toString()));
        }

        assertThat(read(dir("duplicates").resolve("rock.json"))).contains("\"value\": 1");
        assertThat(config.byIdentifier("rock")).isSameAs(first);
    }

    /**
     * Checks that the second instance can save after the first instance left its file, also before the save of the first one
     * removes the file.
     *
     * @throws InterruptedException if the wait for a write is interrupted
     */
    @Test
    void theFileIsFreeAfterTheFirstInstanceMoves() throws InterruptedException {
        var config = StorageTestConfigs.register(IdentifiedData.class, "freed", new Flatfile());
        var first = new IdentifiedData("rock", 1);
        var second = new IdentifiedData("rock", 2);
        config.put(first);
        assertThat(await(config.storage().writeSpecific(config, first))).isTrue();
        config.put(second);

        assertThat(config.updateIdentifier(second)).isSameAs(first);

        first.id = "stone";

        assertThat(config.updateIdentifier(second)).isNull();
        assertThat(await(config.storage().writeSpecific(config, second))).isTrue();
        assertThat(read(dir("freed").resolve("rock.json"))).contains("\"value\": 2");
        assertThat(config.byIdentifier("rock")).isSameAs(second);
        assertThat(config.byIdentifier("stone")).isSameAs(first);
    }

    /**
     * Checks that the second instance can save after the first instance is removed from memory.
     *
     * @throws InterruptedException if the wait for a write is interrupted
     */
    @Test
    void theFileIsFreeAfterTheFirstInstanceIsEvicted() throws InterruptedException {
        var config = StorageTestConfigs.register(IdentifiedData.class, "evicted", new Flatfile());
        var first = new IdentifiedData("rock", 1);
        var second = new IdentifiedData("rock", 2);
        config.put(first);
        config.put(second);
        config.evict(first);

        assertThat(await(config.storage().writeSpecific(config, second))).isTrue();
        assertThat(config.byIdentifier("rock")).isSameAs(second);
    }

    /**
     * Checks that a read keeps the instance from the file that is named after its identifier, when files with other
     * names hold instances with the same identifier, and that a full write does not replace that file.
     *
     * @throws Exception if a file cannot be written or a wait fails
     */
    @Test
    void aReadKeepsTheInstanceOfTheNamedFile() throws Exception {
        var config = StorageTestConfigs.register(IdentifiedData.class, "copies", new Flatfile());
        var dir = Files.createDirectories(dir("copies"));
        var owner = UUID.randomUUID();
        Files.writeString(dir.resolve("aaa.json"), json(UUID.randomUUID(), 2));
        Files.writeString(dir.resolve("rock.json"), json(owner, 1));
        Files.writeString(dir.resolve("zzz.json"), json(UUID.randomUUID(), 3));

        try (var log = LogCapture.atlantis()) {
            assertThat(await(config.read())).isTrue();
            assertThat(await(config.write())).isFalse();

            assertThat(messages(log.events(Level.ERROR))).filteredOn(message -> message.contains("has the identifier 'rock'")).hasSize(2);
        }

        var rock = config.byIdentifier("rock");
        assertThat(rock).isNotNull();
        assertThat(rock.uuid()).isEqualTo(owner);
        assertThat(read(dir.resolve("rock.json"))).contains("\"value\": 1");
    }

    /**
     * Makes the JSON of identified data with the identifier {@code rock}.
     *
     * @param uuid the UUID of the data
     * @param value the value of the data
     * @return the JSON
     */
    private static String json(UUID uuid, int value) {
        return "{\"uuid\": \"" + uuid + "\", \"value\": " + value + ", \"id\": \"rock\"}";
    }

    /**
     * Gets the formatted messages of the events.
     *
     * @param events the events
     * @return the messages, in order
     */
    private static List<String> messages(List<LogEvent> events) {
        return events.stream().map(event -> event.getMessage().getFormattedMessage()).toList();
    }

    /**
     * @param path the path of the config
     * @return the data directory of the config
     */
    private static Path dir(String path) {
        return modDir().resolve(path);
    }
}

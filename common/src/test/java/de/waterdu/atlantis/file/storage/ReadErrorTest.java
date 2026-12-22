package de.waterdu.atlantis.file.storage;

import com.google.gson.TypeAdapter;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import de.waterdu.atlantis.file.ConfigFixtures.SampleNamedData;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static de.waterdu.atlantis.file.StorageTestConfigs.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that {@link Flatfile} never takes "could not read" for "nothing stored": an {@link Error} of a type adapter,
 * such as a missing class after an update of another mod, and an old JSON file of data that is AON now.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ReadErrorTest {

    /**
     * Checks that a player whose stored data fails to read with an error gets no new data, and that the file keeps its
     * bytes after the next save.
     *
     * @throws IOException if the file cannot be written or read
     */
    @Test
    void anErrorAtAJoinDoesNotReplaceThePlayerData() throws IOException {
        var config = StorageTestConfigs.register(BrokenPlayerData.class, "broken_players", new Flatfile());
        var uuid = UUID.randomUUID();
        var file = modDir().resolve("broken_players/" + uuid + ".json");
        var stored = "{\"uuid\": \"" + uuid + "\", \"value\": 9, \"broken\": \"linkage\"}";
        Files.writeString(file, stored);

        config.storage().onPlayerJoin(config, player(uuid));
        await(config.flushNow());

        assertThat(file).hasContent(stored);
        assertThat(config.readFailures()).containsOnlyKeys(modDir().relativize(file).toString());
        assertThat(config.uuidDataMap()).doesNotContainKey(uuid);
    }

    /**
     * Checks that the defaults are not written over the file of a configuration that fails to read with an error, also
     * with an error of the virtual machine, which is thrown again.
     *
     * @throws IOException if the file cannot be written or read
     */
    @Test
    void anErrorDoesNotReplaceAConfiguration() throws IOException {
        for (var error : new String[]{"linkage", "memory"}) {
            var config = StorageTestConfigs.register(BrokenConfiguration.class, "broken_" + error + ".json", new Flatfile());
            var file = modDir().resolve("broken_" + error + ".json");
            var stored = "{\"number\": 9, \"broken\": \"" + error + "\"}";
            Files.writeString(file, stored);

            assertThat(await(config.read(true))).isFalse();
            await(config.writeAfterRead());

            assertThat(file).hasContent(stored);
            assertThat(config.hasReadFailures()).isTrue();
        }
    }

    /**
     * Checks that one data file that fails to read with an error does not keep the other files of the folder out of
     * memory, and is recorded.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void anErrorInOneFileDoesNotEndTheReadOfTheFolder() throws IOException {
        var config = StorageTestConfigs.register(BrokenPlayerData.class, "broken_folder", new Flatfile());
        var bad = UUID.randomUUID();
        var good = UUID.randomUUID();
        Files.writeString(modDir().resolve("broken_folder/" + bad + ".json"), "{\"uuid\": \"" + bad + "\", \"broken\": \"linkage\"}");
        Files.writeString(modDir().resolve("broken_folder/" + good + ".json"), "{\"uuid\": \"" + good + "\", \"value\": 4}");

        assertThat(await(config.read(true))).isFalse();

        assertThat(config.uuidDataMap()).containsOnlyKeys(good);
        assertThat(config.readFailures()).hasSize(1);
    }

    /**
     * Checks that player data that is AON now still reads from its old JSON file at a join, and that the next save
     * writes the AON file and removes the JSON file.
     *
     * @throws IOException if the file cannot be written
     */
    @Test
    void aJoinReadsTheOldJsonFileOfAonData() throws IOException {
        var config = StorageTestConfigs.registerAon(NewPlayerData.class, "aon_players", new Flatfile());
        var uuid = UUID.randomUUID();
        var json = modDir().resolve("aon_players/" + uuid + ".json");
        Files.writeString(json, "{\"uuid\": \"" + uuid + "\", \"value\": 9}");

        config.storage().onPlayerJoin(config, player(uuid));

        assertThat(config.uuidDataMap().get(uuid).value).isEqualTo(9);

        assertThat(await(config.write(config.uuidDataMap().get(uuid), true))).isTrue();

        assertThat(read(modDir().resolve("aon_players/" + uuid + ".aon"))).contains("\"value\": 9");
        StorageTestConfigs.awaitUntil("the old file is removed", () -> !Files.exists(json));
    }

    /**
     * Checks that an old JSON file of AON data that fails to read stops the save of new data, because the new AON file
     * would hide it.
     *
     * @throws IOException if the file cannot be written
     */
    @Test
    void anOldJsonFileThatFailsToReadIsNotHidden() throws IOException {
        var config = StorageTestConfigs.registerAon(NewPlayerData.class, "aon_broken", new Flatfile());
        var uuid = UUID.randomUUID();
        var json = modDir().resolve("aon_broken/" + uuid + ".json");
        Files.writeString(json, "{\"uuid\": \"" + uuid + "\", \"value\": [");

        assertThat(config.get(uuid)).failsWithin(60, TimeUnit.SECONDS);
        var created = new NewPlayerData(uuid);
        config.put(created);

        assertThat(await(config.write(created, true))).isFalse();
        assertThat(json).exists();
        assertThat(modDir().resolve("aon_broken/" + uuid + ".aon")).doesNotExist();
    }

    /**
     * Checks that a read by name finds an old JSON file of data that is AON now.
     *
     * @throws IOException if the file cannot be written
     */
    @Test
    void aReadByNameFindsTheOldJsonFileOfAonData() throws IOException {
        var config = StorageTestConfigs.registerAon(SampleNamedData.class, "aon_named", new Flatfile());
        var uuid = UUID.randomUUID();
        Files.writeString(modDir().resolve("aon_named/" + uuid + ".json"), "{\"uuid\": \"" + uuid + "\", \"name\": \"alex\", \"value\": 9}");

        var found = await(config.storage().readFromName(config, "alex"));

        assertThat(found).isNotNull();
        assertThat(found.uuid()).isEqualTo(uuid);
    }

    /**
     * Creates a mocked player with the UUID.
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
     * Player data that a joining player without data gets.
     */
    public static class NewPlayerData extends SamplePlayerData {

        /**
         * Creates data for Gson.
         */
        public NewPlayerData() {}

        /**
         * Creates data for the UUID.
         *
         * @param uuid the UUID of the player
         */
        public NewPlayerData(UUID uuid) {
            super(uuid);
        }

        /**
         * Creates new data for a player who has none.
         *
         * @param player the player
         */
        public NewPlayerData(ServerPlayer player) {
            this(player.getUUID());
        }
    }

    /**
     * Player data with a field whose stored value fails to read with an error. New data does not hold a value.
     */
    public static class BrokenPlayerData extends NewPlayerData {

        @JsonAdapter(ErrorReader.class)
        public String broken = null;

        /**
         * Creates data for Gson.
         */
        public BrokenPlayerData() {}

        /**
         * Creates new data for a player who has none.
         *
         * @param player the player
         */
        public BrokenPlayerData(ServerPlayer player) {
            super(player);
        }
    }

    /**
     * A configuration with a field whose stored value fails to read with an error.
     */
    public static class BrokenConfiguration implements Configuration {

        public int number = 1;

        @JsonAdapter(ErrorReader.class)
        public String broken = null;
    }

    /**
     * Writes strings, and throws an error for each string that it reads.
     */
    public static class ErrorReader extends TypeAdapter<String> {

        /**
         * Writes the value.
         *
         * @param out the writer
         * @param value the value to write
         * @throws IOException if the writer fails
         */
        @Override
        public void write(JsonWriter out, String value) throws IOException {
            out.value(value);
        }

        /**
         * Throws an {@link OutOfMemoryError} for the text {@code memory}, and a {@link NoClassDefFoundError} for any
         * other text.
         *
         * @param in the reader
         * @return nothing
         * @throws IOException if the reader fails
         */
        @Override
        public String read(JsonReader in) throws IOException {
            throw in.nextString().equals("memory") ? new OutOfMemoryError("test") : new NoClassDefFoundError("a/removed/Type");
        }
    }
}

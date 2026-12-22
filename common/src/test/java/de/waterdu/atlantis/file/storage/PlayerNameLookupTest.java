package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the lookup of player data by name in {@link Flatfile}, which has the rule of {@link Database}: the player that
 * the name cache names, else the player with the lowest UUID, without regard to the case.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PlayerNameLookupTest {

    private static final UUID LOW = new UUID(1, 1);
    private static final UUID HIGH = new UUID(-2, 2);

    private Config<StoredNameData> config;

    /**
     * Registers the data and the name cache.
     */
    @BeforeEach
    void register() {
        StorageTestConfigs.nameCache();
        this.config = StorageTestConfigs.register(StoredNameData.class, "names", new Flatfile());
    }

    /**
     * Checks that the lowest UUID wins when two files hold the name and the cache does not know it.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void theLowestUuidWinsWithoutTheCache() throws IOException {
        this.write("a", HIGH, "Steve");
        this.write("b", LOW, "Steve");

        assertThat(await(this.config.storage().readFromName(this.config, "steve")).uuid()).isEqualTo(LOW);
    }

    /**
     * Checks that the player that the cache names wins, also when another file has the name as its file name, and that a
     * player without a file gives nothing, not the data of an older owner of the name.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void theCacheNamesThePlayer() throws IOException {
        this.write("Steve", LOW, "Steve");
        this.write(HIGH.toString(), HIGH, "Steve");
        UUIDNameCache.add("Steve", HIGH);

        assertThat(await(this.config.storage().readFromName(this.config, "steve")).uuid()).isEqualTo(HIGH);

        UUIDNameCache.add("Steve", UUID.randomUUID());
        assertThat(await(this.config.storage().readFromName(this.config, "Steve"))).isNull();
    }

    /**
     * Checks that the player that the cache names is found in a file that is not named after the UUID.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void theFileOfThePlayerCanHaveAnyName() throws IOException {
        this.write("Alex", LOW, "Alex");
        UUIDNameCache.add("Alex", LOW);

        assertThat(await(this.config.storage().readFromName(this.config, "Alex")).uuid()).isEqualTo(LOW);
    }

    /**
     * Writes a data file.
     *
     * @param file the file name without the extension
     * @param uuid the UUID of the player
     * @param name the name of the player
     * @throws IOException if the file cannot be written
     */
    private void write(String file, UUID uuid, String name) throws IOException {
        Files.writeString(modDir().resolve("names/" + file + ".json"), "{\"uuid\": \"" + uuid + "\", \"stored_name\": \"" + name + "\"}");
    }

    /**
     * Player data that stores its name.
     */
    public static class StoredNameData extends SamplePlayerData {

        private String storedName = "";

        /**
         * Creates data for Gson.
         */
        public StoredNameData() {}

        /**
         * @return the stored name
         */
        @Override
        public String name() {
            return this.storedName;
        }
    }
}

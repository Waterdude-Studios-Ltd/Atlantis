package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.Util;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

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
     * Checks that no other file is searched if the player that the cache names has no file with the UUID as its name,
     * because a login does not read such a file either.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void aPlayerWithoutAFileStartsNoSearch() throws IOException {
        this.write("Alex", LOW, "Alex");
        UUIDNameCache.add("Alex", LOW);

        assertThat(await(this.config.storage().readFromName(this.config, "Alex"))).isNull();
        assertThat(this.config.all()).isEmpty();
    }

    /**
     * Checks that a new owner of a name replaces the old owner in the cache, also if the names differ in case, and that
     * a player whose name changes only in case has one entry.
     */
    @Test
    void aNameHasOneOwnerInAnyCase() {
        UUIDNameCache.add("Steve", LOW);

        UUIDNameCache.add("STEVE", HIGH);

        assertThat(UUIDNameCache.find("Steve")).isEqualTo(HIGH);
        assertThat(UUIDNameCache.find("steve")).isEqualTo(HIGH);
        assertThat(UUIDNameCache.get(LOW)).isEmpty();

        UUIDNameCache.add("steve", HIGH);

        assertThat(UUIDNameCache.find("STEVE")).isEqualTo(HIGH);
        assertThat(UUIDNameCache.get(HIGH)).isEqualTo("steve");
        assertThat(UUIDNameCache.get("STEVE")).isEqualTo(Util.NIL_UUID);
    }

    /**
     * Checks that old data of a former owner of a name takes the name neither from its owner nor the present name from
     * the former owner, and that it adds a name and a player that the cache does not know.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void storedDataChangesNoEntry() throws IOException {
        var unknown = UUID.randomUUID();
        this.write(LOW.toString(), LOW, "steve");
        this.write(unknown.toString(), unknown, "Alex");
        UUIDNameCache.add("Steve", HIGH);

        assertThat(await(this.config.get(LOW)).name()).isEqualTo("steve");
        assertThat(UUIDNameCache.find("steve")).isEqualTo(HIGH);
        assertThat(UUIDNameCache.get(HIGH)).isEqualTo("Steve");
        assertThat(UUIDNameCache.get(LOW)).isEmpty();

        assertThat(await(this.config.get(unknown)).name()).isEqualTo("Alex");
        assertThat(UUIDNameCache.find("alex")).isEqualTo(unknown);

        UUIDNameCache.add("Herobrine", unknown);
        this.config.evict(unknown);
        assertThat(await(this.config.get(unknown)).name()).isEqualTo("Alex");
        assertThat(UUIDNameCache.get(unknown)).isEqualTo("Herobrine");
        assertThat(UUIDNameCache.find("Alex")).isNull();
    }

    /**
     * Checks that a join removes the entry of a former owner that an older version left in the file, also if the entry of
     * the player does not change.
     *
     * @throws ReflectiveOperationException if the entries cannot be changed
     */
    @Test
    void aJoinRemovesAnOldPairThatDiffersInCase() throws ReflectiveOperationException {
        PlayerNameLookupTest.load(new ConcurrentHashMap<>(Map.of("STEVE", HIGH, "Steve", LOW)));
        assertThat(UUIDNameCache.find("Steve")).isEqualTo(LOW);

        UUIDNameCache.add("STEVE", HIGH);

        assertThat(UUIDNameCache.find("Steve")).isEqualTo(HIGH);
        assertThat(UUIDNameCache.get(LOW)).isEmpty();
        assertThat(PlayerNameLookupTest.entries()).containsOnlyKeys("STEVE");
    }

    /**
     * Checks that the cache goes through all names once after a load, and not at each join of a player that it knows.
     *
     * @throws ReflectiveOperationException if the entries cannot be changed
     */
    @Test
    void aJoinDoesNotReadAllNames() throws ReflectiveOperationException {
        var scans = new AtomicInteger();
        var names = new ConcurrentHashMap<String, UUID>() {

            /**
             * Counts the use of all names.
             *
             * @return the names
             */
            @Override
            public KeySetView<String, UUID> keySet() {
                scans.incrementAndGet();
                return super.keySet();
            }

            /**
             * Counts the use of all entries.
             *
             * @return the entries
             */
            @Override
            public Set<Map.Entry<String, UUID>> entrySet() {
                scans.incrementAndGet();
                return super.entrySet();
            }
        };
        names.put("Steve", LOW);
        names.put("Alex", HIGH);
        PlayerNameLookupTest.load(names);

        UUIDNameCache.add("Steve", LOW);
        assertThat(scans).hasValueLessThanOrEqualTo(1);
        scans.set(0);
        UUIDNameCache.add("Steve", LOW);
        UUIDNameCache.add("Alex", HIGH);

        assertThat(scans).hasValue(0);
    }

    /**
     * Replaces the name cache with one that has the entries, as a load of its file does.
     *
     * @param entries the UUIDs by name
     * @throws ReflectiveOperationException if the field cannot be changed
     */
    private static void load(Map<String, UUID> entries) throws ReflectiveOperationException {
        var cache = new UUIDNameCache();
        var field = UUIDNameCache.class.getDeclaredField("map");
        field.setAccessible(true);
        field.set(cache, entries);
        var config = Atlantis.CONFIG.<UUIDNameCache>config(UUIDNameCache.class);
        config.container().set(config, cache);
    }

    /**
     * Gets the entries that the name cache saves.
     *
     * @return the UUIDs by name
     * @throws ReflectiveOperationException if the field cannot be read
     */
    @SuppressWarnings("unchecked")
    private static Map<String, UUID> entries() throws ReflectiveOperationException {
        var field = UUIDNameCache.class.getDeclaredField("map");
        field.setAccessible(true);
        return (Map<String, UUID>) field.get(Atlantis.CONFIG.get(UUIDNameCache.class));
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

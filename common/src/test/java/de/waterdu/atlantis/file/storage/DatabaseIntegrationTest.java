package de.waterdu.atlantis.file.storage;

import com.google.gson.GsonBuilder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.BadTypeRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.GrownRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.JsonNamePlayerRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.KeywordRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.NullableRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.PlainNamePlayerRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.PlayerRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.Record;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.ShrunkRecord;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.config.DatabaseSettings;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.Level;
import org.assertj.core.api.Condition;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Database storage against a real MySQL server. Requires Docker. The tests are skipped if Docker is not available.
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class DatabaseIntegrationTest {

    private static final String PASSWORD = "atlantis";
    private static final AtomicInteger TABLES = new AtomicInteger();

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0").withUsername("root").withPassword(PASSWORD);

    private final List<Config<?>> configs = new ArrayList<>();

    /**
     * Destructs the storage of every config that the test registered, which closes its connection pool.
     */
    @AfterEach
    void closePools() {
        this.configs.forEach(config -> config.storage().destruct(config));
    }

    /**
     * Checks that a written record reads back with the same value in every column.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void writesAndReadsEveryColumnType() throws Exception {
        var config = this.register(explicit());
        var record = record("Steve");

        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();
        config.clearAll();
        var read = (Record) await(config.storage().readFromUUID(config, record.uuid()));

        assertSameColumns(read, record);
    }

    /**
     * Checks that inherited columns and columns named after SQL keywords are written and read.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void inheritedAndKeywordColumnsWork() throws Exception {
        var table = "keywords_" + TABLES.incrementAndGet();
        var config = StorageTestConfigs.register(KeywordRecord.class, table, explicit().storage("atlantis_test_" + table));
        assertThat(config).as("config registered (see the log for the database error)").isNotNull();
        this.configs.add(config);
        var record = new KeywordRecord();
        record.setName("Keyword");
        record.order = 3;
        record.key = "k";
        record.rank = 9;

        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();
        config.clearAll();
        var read = (KeywordRecord) await(config.storage().readFromUUID(config, record.uuid()));

        assertThat(read.name()).isEqualTo("Keyword");
        assertThat(read.order).isEqualTo(3);
        assertThat(read.key).isEqualTo("k");
        assertThat(read.rank).isEqualTo(9);
    }

    /**
     * Checks that SQL {@code NULL} reads as {@code null} in a boxed or text field, and keeps the default value of a
     * primitive field.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void nullsReadAsNullOrAsTheDefault() throws Exception {
        var table = "nullable_" + TABLES.incrementAndGet();
        var config = StorageTestConfigs.register(NullableRecord.class, table, explicit().storage("atlantis_test_" + table));
        assertThat(config).as("config registered (see the log for the database error)").isNotNull();
        this.configs.add(config);
        var record = new NullableRecord();
        record.setName("Nullable");
        record.boxed = null;
        record.text = null;
        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();
        execute(config, "UPDATE %s SET `primitive` = NULL WHERE `uuid` = '" + record.uuid() + "'");
        config.clearAll();

        var read = (NullableRecord) await(config.storage().readFromUUID(config, record.uuid()));

        assertThat(read.boxed).isNull();
        assertThat(read.text).isNull();
        assertThat(read.primitive).isEqualTo(7);
    }

    /**
     * Checks that a {@code null} field with the JSON encoder in a column that cannot hold {@code NULL} is written, and
     * reads back as {@code null}.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aNullJsonFieldInANotNullColumnRoundTrips() throws Exception {
        var config = this.register(explicit());
        var record = record("NullTags");
        record.tags = null;

        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();
        config.clearAll();
        var read = (Record) await(config.storage().readFromUUID(config, record.uuid()));

        assertThat(read.tags).isNull();
    }

    /**
     * Checks that a table without a unique index on {@code uuid} gets one, so that a second write of a record updates
     * its row instead of adding another one.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aTableWithoutAUniqueUuidGetsOne() throws Exception {
        var table = "nokey_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        execute(old, "ALTER TABLE %s DROP PRIMARY KEY");
        old.storage().destruct(old);

        var config = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        assertThat(config).as("config registered (see the log for the database error)").isNotNull();
        this.configs.add(config);
        var record = record("Twice");
        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();
        record.level = 99;
        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();

        assertThat(count(config, record.uuid().toString())).isEqualTo(1);
    }

    /**
     * Checks that a table without a unique index on {@code uuid} and with two rows that have the same UUID stops the
     * registration, because the index cannot be added. The config that was registered before stays, and the rows do
     * not change.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aTableWithDuplicateUuidsStopsTheRegistration() throws Exception {
        var table = "duplicates_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        var record = record("First");
        assertThat(await(old.storage().writeSpecific(old, record))).isTrue();
        execute(old, "ALTER TABLE %s DROP PRIMARY KEY");
        execute(old, "ALTER TABLE %s DROP INDEX `name`");
        execute(old, "INSERT INTO %1$s SELECT * FROM %1$s WHERE `uuid` = '" + record.uuid() + "'");

        var registered = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));

        assertThat(registered).isSameAs(old);
        assertThat(count(old, record.uuid().toString())).isEqualTo(2);
        old.storage().destruct(old);
    }

    /**
     * Counts the rows of the table of the config with the given UUID.
     *
     * @param config the config whose table to count
     * @param uuid the UUID to count
     * @return the number of rows
     * @throws SQLException if the query fails
     */
    private static int count(Config<?> config, String uuid) throws SQLException {
        var database = (Database) config.storage();
        var table = Objects.requireNonNull(database.queries()).selectAll.substring("SELECT * FROM ".length());
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            try (var rs = statement.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE `uuid` = '" + uuid + "'")) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /**
     * Checks that a row with a column that fails to decode does not stop a full read: the other rows load, and the row
     * stays out of memory and is recorded, so that no write replaces it.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aColumnThatFailsToDecodeDoesNotStopTheRead() throws Exception {
        var config = this.register(explicit());
        var bad = record("Bad");
        var good = record("Good");
        await(config.storage().writeSpecific(config, bad));
        await(config.storage().writeSpecific(config, good));
        execute(config, "UPDATE %s SET `tags` = '{\"not\": \"a list\"}' WHERE `uuid` = '" + bad.uuid() + "'");
        config.clearAll();

        assertThat(await(config.storage().readAll(config, null, null))).isFalse();

        assertThat(config.uuidDataMap()).containsOnlyKeys(good.uuid());
        assertThat(config.readFailures()).hasSize(1).hasKeySatisfying(new Condition<>(path -> path.endsWith("/" + bad.uuid()), "the bad row"));
        assertThat(await(config.storage().writeSpecific(config, bad))).isFalse();
    }

    /**
     * Runs a statement directly on the database of the config. {@code %s} is replaced with the table of the config.
     *
     * @param config the config whose table the statement changes
     * @param sql the statement
     * @throws SQLException if the statement fails
     */
    private static void execute(Config<?> config, String sql) throws SQLException {
        var database = (Database) config.storage();
        var table = Objects.requireNonNull(database.queries()).selectAll.substring("SELECT * FROM ".length());
        try (var connection = database.connection(); var statement = connection.createStatement()) {
            statement.execute(sql.formatted(table));
        }
    }

    /**
     * Checks that two storages with the same connection settings share one pool, and that the pool stays open while
     * one of them still uses it.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void storagesWithTheSameSettingsShareOnePool() throws Exception {
        var first = this.register(explicit());
        var table = "keywords_" + TABLES.incrementAndGet();
        var second = StorageTestConfigs.register(KeywordRecord.class, table, explicit().storage("atlantis_test_" + table));
        this.configs.add(second);
        var firstStorage = (Database) first.storage();
        var secondStorage = (Database) second.storage();

        assertThat(firstStorage.dataSource()).isNotNull().isSameAs(secondStorage.dataSource());

        firstStorage.destruct(first);

        assertThat(secondStorage.dataSource()).isNotNull();
        assertThat(secondStorage.dataSource().isClosed()).isFalse();
        assertThat(await(second.storage().writeSpecific(second, new KeywordRecord()))).isTrue();
    }

    /**
     * Checks that a storage initializes again after it is destructed.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aStorageInitializesAgainAfterADestruct() throws Exception {
        var table = "again_" + TABLES.incrementAndGet();
        var storage = explicit().storage("atlantis_test_" + table);
        var config = StorageTestConfigs.register(Record.class, table, storage);
        storage.destruct(config);

        var again = StorageTestConfigs.register(Record.class, table, storage);

        assertThat(again).as("config registered again (see the log for the database error)").isNotNull();
        this.configs.add(again);
        assertThat(await(again.storage().writeSpecific(again, record("Again")))).isTrue();
    }

    /**
     * Checks that a table that cannot be created makes the data not available, instead of every write failing later,
     * and that the connection pool is released.
     */
    @Test
    void aTableThatCannotBeCreatedMakesTheDataUnavailable() {
        var table = "bad_" + TABLES.incrementAndGet();
        var storage = explicit().storage("atlantis_test_" + table);

        var config = StorageTestConfigs.register(BadTypeRecord.class, table, storage);

        assertThat(config.storage()).isInstanceOf(Unavailable.class);
        assertThat(await(config.write(new BadTypeRecord()))).isFalse();
        assertThat(storage.dataSource()).isNull();
    }

    /**
     * Checks that each new field of a data class reads as its default value from the rows of an older version, and that
     * an explicit {@code null} still reads as {@code null}, also after another start.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void newFieldsReadAsTheirDefaults() throws Exception {
        var table = "grown_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        var existing = record("Old");
        assertThat(await(old.storage().writeSpecific(old, existing))).isTrue();
        old.storage().destruct(old);

        var config = this.grown(table);
        var empty = new GrownRecord();
        empty.setName("Empty");
        empty.homes = null;
        empty.title = null;
        empty.perks = null;
        assertThat(await(config.storage().writeSpecific(config, empty))).isTrue();
        assertDefaults(config, existing);
        config.storage().destruct(config);

        var again = this.grown(table);
        assertDefaults(again, existing);
        var read = (GrownRecord) await(again.storage().readFromUUID(again, empty.uuid()));
        assertThat(read.homes).isNull();
        assertThat(read.title).isNull();
        assertThat(read.perks).isNull();
    }

    /**
     * Checks that a start that was interrupted after it added a column, and before it stored the default value, is
     * completed by the next start.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void anInterruptedFillOfANewColumnIsCompleted() throws Exception {
        var table = "interrupted_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        var existing = record("Old");
        assertThat(await(old.storage().writeSpecific(old, existing))).isTrue();
        execute(old, "ALTER TABLE %s ADD COLUMN `title` TEXT COMMENT 'atlantis:fill'");
        old.storage().destruct(old);

        assertDefaults(this.grown(table), existing);
    }

    /**
     * Registers {@link GrownRecord} with a new storage on the table.
     *
     * @param table the table name
     * @return the registered config
     */
    private Config<GrownRecord> grown(String table) {
        var config = StorageTestConfigs.register(GrownRecord.class, table, explicit().storage("atlantis_test_" + table));
        this.configs.add(config);
        return config;
    }

    /**
     * Asserts that the row of an older record has the default value of each new field.
     *
     * @param config the config of the table
     * @param existing the older record
     * @throws Exception if the read fails
     */
    private static void assertDefaults(Config<GrownRecord> config, Record existing) throws Exception {
        config.clearAll();
        var read = (GrownRecord) await(config.storage().readFromUUID(config, existing.uuid()));
        var defaults = new GrownRecord();
        assertThat(read.name()).isEqualTo("Old");
        assertThat(read.bonus).isEqualTo(defaults.bonus);
        assertThat(read.homes).isEqualTo(defaults.homes);
        assertThat(read.title).isEqualTo(defaults.title);
        assertThat(read.perks).isEqualTo(defaults.perks);
    }

    /**
     * Checks that a write never changes the row of another UUID that has the same value in a unique column: the first
     * row keeps its data, and the second write fails.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aWriteDoesNotReplaceTheRowOfAnotherUuid() throws Exception {
        var config = this.register(explicit());
        var first = record("Rock");
        var second = record("Rock");
        second.level = 99;
        assertThat(await(config.storage().writeSpecific(config, first))).isTrue();

        assertThat(await(config.storage().writeSpecific(config, second))).isFalse();

        config.clearAll();
        assertSameColumns((Record) await(config.storage().readFromUUID(config, first.uuid())), first);
        assertThat(await(config.storage().readFromUUID(config, second.uuid()))).isNull();
    }

    /**
     * Checks that a player who takes the old name of another player saves, and that the other player keeps their row,
     * also in a table whose name column an older version made unique.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aPlayerNameCanMoveToAnotherPlayer() throws Exception {
        var table = "names_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        old.storage().destruct(old);
        var config = StorageTestConfigs.register(PlayerRecord.class, table, explicit().storage("atlantis_test_" + table));
        this.configs.add(config);
        var first = new PlayerRecord("Steve");
        first.level = 1;
        var second = new PlayerRecord("Steve");
        second.level = 2;

        assertThat(await(config.storage().writeSpecific(config, first))).isTrue();
        assertThat(await(config.storage().writeSpecific(config, second))).isTrue();

        assertThat(level(config, first.uuid().toString())).isEqualTo(1);
        assertThat(level(config, second.uuid().toString())).isEqualTo(2);
    }

    /**
     * Reads the level of a row directly from the database.
     *
     * @param config the config whose table to read
     * @param uuid the UUID of the row
     * @return the level
     * @throws SQLException if the query fails or there is no row
     */
    private static int level(Config<?> config, String uuid) throws SQLException {
        var database = (Database) config.storage();
        var select = Objects.requireNonNull(database.queries()).selectElementUUID;
        try (var connection = database.connection(); var statement = database.prepareStatement(connection, select, List.of(uuid))) {
            try (var rs = statement.executeQuery()) {
                rs.next();
                return rs.getInt("level");
            }
        }
    }

    /**
     * Checks that a new instance that takes the unique name of an instance that is deleted at the same time is saved,
     * although its insert runs before the delete.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aNewInstanceCanTakeTheNameOfADeletedOne() throws Exception {
        var storage = new LateDelete();
        var config = StorageTestConfigs.register(Record.class, "late_" + TABLES.incrementAndGet(), storage);
        this.configs.add(config);
        var first = record("Rock");
        var second = record("Rock");
        config.put(first);
        assertThat(await(config.storage().writeSpecific(config, first))).isTrue();
        storage.waiting = true;

        var delete = config.storage().deleteFromUUID(config, first.uuid());
        var write = config.storage().writeSpecific(config, second);

        await(delete);
        assertThat(await(write)).isTrue();
        assertThat(count(config, first.uuid().toString())).isZero();
        assertThat(count(config, second.uuid().toString())).isEqualTo(1);
    }

    /**
     * A storage whose delete runs only after the insert of another row failed and its row was looked up, or after two
     * seconds.
     */
    private static final class LateDelete extends Database {

        private final CountDownLatch inserted = new CountDownLatch(1);
        private volatile boolean waiting;
        private volatile boolean inserting;

        /**
         * Creates the storage for the MySQL container.
         */
        LateDelete() {
            super("atlantis_test_late", MYSQL.getHost(), MYSQL.getMappedPort(MySQLContainer.MYSQL_PORT), "root", PASSWORD, 2, "useSSL=false", "allowPublicKeyRetrieval=true");
        }

        /**
         * Holds the delete back, and notes the insert and the lookup after it.
         *
         * @param connection the connection to use
         * @param sql the query
         * @param values the values of the parameters
         * @return the statement
         * @throws SQLException if the statement cannot be created
         */
        @Override
        public PreparedStatement prepareStatement(Connection connection, String sql, List<@Nullable String> values) throws SQLException {
            if (this.waiting && sql.startsWith("INSERT")) {
                this.inserting = true;
            } else if (this.inserting && sql.startsWith("SELECT")) {
                this.inserted.countDown();
            } else if (this.waiting && sql.startsWith("DELETE")) {
                try {
                    this.inserted.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            return super.prepareStatement(connection, sql, values);
        }
    }

    /**
     * Checks that the plain index on the name of player data takes the place of the unique one, and that a second start
     * changes nothing.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void theUniqueNameIndexOfPlayerDataBecomesAPlainOne() throws Exception {
        var table = "indexed_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        old.storage().destruct(old);

        for (var start = 0; start < 2; start++) {
            var config = StorageTestConfigs.register(PlayerRecord.class, table, explicit().storage("atlantis_test_" + table));
            assertThat(nameIndexes(config)).containsExactly("atlantis_name plain");
            config.storage().destruct(config);
        }
    }

    /**
     * Lists the indexes on the name column of the table of the config.
     *
     * @param config the config
     * @return the name of each index with {@code plain} or {@code unique}
     * @throws SQLException if the query fails
     */
    private static List<String> nameIndexes(Config<?> config) throws SQLException {
        var database = (Database) config.storage();
        var queries = Objects.requireNonNull(database.queries());
        var select = "SELECT INDEX_NAME, NON_UNIQUE FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME = 'name'";
        var indexes = new ArrayList<String>();
        try (var connection = database.connection(); var statement = database.prepareStatement(connection, select, List.of(queries.database, queries.table))) {
            try (var rs = statement.executeQuery()) {
                while (rs.next()) {
                    indexes.add(rs.getString(1) + (rs.getBoolean(2) ? " plain" : " unique"));
                }
            }
        }
        return indexes;
    }

    /**
     * Checks which row a lookup by a player name gives when two players had the name: the row with the lowest UUID if the
     * name cache does not know the name, else the row of the player that the cache names. Both ignore the case, and the
     * table has no column that the class does not declare.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aPlayerNameGivesOneDefinedRow() throws Exception {
        StorageTestConfigs.nameCache();
        var table = "owners_" + TABLES.incrementAndGet();
        var config = StorageTestConfigs.register(PlayerRecord.class, table, explicit().storage("atlantis_test_" + table));
        this.configs.add(config);
        var low = new PlayerRecord("Steve");
        low.setUUID(new UUID(1, 1));
        var high = new PlayerRecord("Steve");
        high.setUUID(new UUID(-2, 2));
        assertThat(await(config.storage().writeSpecific(config, high))).isTrue();
        assertThat(await(config.storage().writeSpecific(config, low))).isTrue();
        high.level = 7;
        assertThat(await(config.storage().writeSpecific(config, high))).isTrue();

        assertThat(await(config.storage().readFromName(config, "steve")).uuid()).isEqualTo(low.uuid());

        UUIDNameCache.add("Steve", high.uuid());
        config.clearAll();
        assertThat(await(config.storage().readFromName(config, "steve")).uuid()).isEqualTo(high.uuid());
        assertThat(columnTypes(config)).containsOnlyKeys("uuid", "name", "level", "score", "flag", "note", "payload", "tags");
    }

    /**
     * Checks that the table of player data whose name declares no unique key gets the index on the name too.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void everyPlayerTableGetsTheNameIndex() throws Exception {
        var table = "plain_" + TABLES.incrementAndGet();
        var config = StorageTestConfigs.register(PlainNamePlayerRecord.class, table, explicit().storage("atlantis_test_" + table));
        this.configs.add(config);

        assertThat(nameIndexes(config)).containsExactly("atlantis_name plain");
    }

    /**
     * Checks that a name column with a type that cannot have an index is skipped without a line above the debug level,
     * because many tables can have it, and that an index that another server added in the meantime is not a failure.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aNameIndexThatCannotOrNeedNotBeAddedIsNoFailure() throws Exception {
        var json = "json_" + TABLES.incrementAndGet();
        try (var log = LogCapture.atlantis()) {
            var config = StorageTestConfigs.register(JsonNamePlayerRecord.class, json, explicit().storage("atlantis_test_" + json));
            this.configs.add(config);

            assertThat(config.storage()).isInstanceOf(Database.class);
            assertThat(log.events(Level.WARN)).filteredOn(event -> event.getMessage().getFormattedMessage().contains("index")).isEmpty();
            assertThat(log.events(Level.INFO)).filteredOn(event -> event.getMessage().getFormattedMessage().contains("index")).isEmpty();
        }

        var raced = "raced_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(ShrunkRecord.class, raced, explicit().storage("atlantis_test_" + raced));
        execute(old, "ALTER TABLE %s ADD INDEX `atlantis_name` (`level`)");
        old.storage().destruct(old);
        try (var log = LogCapture.atlantis()) {
            this.configs.add(StorageTestConfigs.register(PlainNamePlayerRecord.class, raced, explicit().storage("atlantis_test_" + raced)));

            assertThat(log.events(Level.WARN)).filteredOn(event -> event.getMessage().getFormattedMessage().contains("index")).isEmpty();
        }
    }

    /**
     * Reads the columns of the table of the config.
     *
     * @param config the config
     * @return the type of each column, by name
     * @throws SQLException if the query fails
     */
    private static Map<String, String> columnTypes(Config<?> config) throws SQLException {
        var database = (Database) config.storage();
        var queries = Objects.requireNonNull(database.queries());
        var types = new HashMap<String, String>();
        try (var connection = database.connection(); var statement = database.prepareStatement(connection, Database.Queries.SELECT_COLUMN_DETAILS, List.of(queries.database, queries.table))) {
            try (var rs = statement.executeQuery()) {
                while (rs.next()) {
                    types.put(rs.getString(1), rs.getString(3));
                }
            }
        }
        return types;
    }

    /**
     * Checks that a unique index on the name of player data that cannot be dropped is logged with its effect and the
     * statement that drops it.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aNameIndexThatCannotBeDroppedIsExplained() throws Exception {
        var table = "kept_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        execute(old, "CREATE USER 'limited'@'%%' IDENTIFIED BY 'limited'");
        execute(old, "GRANT SELECT, INSERT, UPDATE, DELETE, CREATE ON *.* TO 'limited'@'%%'");
        old.storage().destruct(old);

        try (var log = LogCapture.atlantis()) {
            var limited = settings("{\"ip\": \"" + MYSQL.getHost() + "\", \"port\": " + MYSQL.getMappedPort(MySQLContainer.MYSQL_PORT) + ", \"username\": \"limited\", \"password\": \"limited\", " + PROPERTIES + "}");
            var config = StorageTestConfigs.register(PlayerRecord.class, table, limited.storage("atlantis_test_" + table));
            this.configs.add(config);

            assertThat(config.storage()).isInstanceOf(Database.class);
            assertThat(log.events(Level.ERROR)).extracting(event -> event.getMessage().getFormattedMessage())
                    .anySatisfy(message -> assertThat(message).contains("old name of another player", "ALTER right", "DROP INDEX `name`"));
            assertThat(await(config.storage().writeSpecific(config, new PlayerRecord("Steve")))).isTrue();
            assertThat(await(config.storage().writeSpecific(config, new PlayerRecord("Steve")))).isFalse();
        }
    }

    /**
     * Checks that a row that an older version of the class inserts after the class got a new field reads the default of
     * the field, and that the completion of an interrupted fill keeps the type that the column has.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void anOlderVersionOfTheClassCanShareTheTable() throws Exception {
        var table = "shared_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        this.configs.add(old);
        execute(old, "ALTER TABLE %s ADD COLUMN `title` VARCHAR(50) COMMENT 'atlantis:fill'");

        var config = this.grown(table);
        var late = record("Old");
        assertThat(await(old.storage().writeSpecific(old, late))).isTrue();

        assertDefaults(config, late);
        assertThat(columnTypes(config)).containsEntry("title", "varchar(50)").containsEntry("perks", "json");
    }

    /**
     * Checks that data that code makes for a player while the database is down never replaces the stored row after it
     * comes back, for a read with {@link Config#now} and with {@link Config#get(UUID)}, and that the next successful read
     * ends this.
     *
     * @param blocking {@code true} to read with {@link Config#now}
     * @throws Exception if a storage operation fails
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRowThatCouldNotBeReadIsNotReplaced(boolean blocking) throws Exception {
        StorageTestConfigs.nameCache();
        try (var link = new Link()) {
            var table = "outage_" + TABLES.incrementAndGet();
            var config = StorageTestConfigs.register(PlayerRecord.class, table, link.settings().storage("atlantis_test_" + table));
            this.configs.add(config);
            var stored = new PlayerRecord("Stored");
            stored.level = 5;
            assertThat(await(config.storage().writeSpecific(config, stored))).isTrue();

            link.down();
            if (blocking) {
                assertThat(config.now(stored.uuid())).isNull();
            } else {
                assertThat(config.get(stored.uuid())).failsWithin(5, TimeUnit.SECONDS);
            }

            link.up(config);
            var created = new PlayerRecord("New");
            created.setUUID(stored.uuid());
            config.put(created);

            assertThat(await(config.write(created, true))).isFalse();
            assertThat(level(config, stored.uuid().toString())).isEqualTo(5);
            assertThat(config.readFailures()).hasSize(1);

            config.evict(stored.uuid());
            var read = await(config.get(stored.uuid()));
            assertThat(read.level).isEqualTo(5);
            assertThat(config.readFailures()).isEmpty();
            read.level = 6;
            assertThat(await(config.write(read, true))).isTrue();
            assertThat(level(config, stored.uuid().toString())).isEqualTo(6);
        }
    }

    /**
     * Checks that data in memory still saves after a direct read of its row failed, and that new data for a player who
     * has no row saves although the read of it failed.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void anOutageDoesNotStopTheSavesOfOtherData() throws Exception {
        StorageTestConfigs.nameCache();
        try (var link = new Link()) {
            var table = "outage_" + TABLES.incrementAndGet();
            var config = StorageTestConfigs.register(PlayerRecord.class, table, link.settings().storage("atlantis_test_" + table));
            this.configs.add(config);
            var loaded = new PlayerRecord("Loaded");
            config.put(loaded);
            assertThat(await(config.write(loaded, true))).isTrue();
            var created = new PlayerRecord("New");

            link.down();
            assertThat(config.readPlayerData(loaded.uuid())).failsWithin(5, TimeUnit.SECONDS);
            assertThat(config.now(created.uuid())).isNull();
            link.up(config);
            loaded.level = 3;
            config.put(created);

            assertThat(await(config.write(loaded, true))).isTrue();
            assertThat(level(config, loaded.uuid().toString())).isEqualTo(3);
            assertThat(await(config.write(created, true))).isTrue();
            created.level = 4;
            assertThat(await(config.write(created, true))).isTrue();
            assertThat(level(config, created.uuid().toString())).isEqualTo(4);
            assertThat(config.readFailures()).isEmpty();
        }
    }

    /**
     * Checks that a full read during an outage protects every row that it did not read: data that code makes for such a
     * row does not replace it, new data saves, and after the next full read everything saves.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aFailedFullReadProtectsEveryRow() throws Exception {
        try (var link = new Link()) {
            var table = "outage_" + TABLES.incrementAndGet();
            var config = StorageTestConfigs.register(Record.class, table, link.settings().storage("atlantis_test_" + table));
            this.configs.add(config);
            var stored = record("Stored");
            assertThat(await(config.storage().writeSpecific(config, stored))).isTrue();

            link.down();
            assertThat(await(config.read())).isFalse();
            link.up(config);
            var created = new Record("Replacement");
            created.setUUID(stored.uuid());
            config.put(created);

            assertThat(await(config.write(created))).isFalse();
            assertThat(level(config, stored.uuid().toString())).isEqualTo(stored.level);
            assertThat(await(config.write(record("Other")))).isTrue();

            assertThat(await(config.read())).isTrue();
            var read = config.uuidDataMap().get(stored.uuid());
            assertSameColumns(read, stored);
            read.level = 99;
            assertThat(await(config.write(read))).isTrue();
            assertThat(level(config, stored.uuid().toString())).isEqualTo(99);
        }
    }

    /**
     * Checks that a full read that fails does not stop the saves of data that was read or inserted while it ran, and that
     * a row that nothing read stays protected.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aFailedFullReadKeepsWhatWasReadWhileItRan() throws Exception {
        StorageTestConfigs.nameCache();
        var storage = new KilledFullRead();
        var config = StorageTestConfigs.register(PlayerRecord.class, "killed_" + TABLES.incrementAndGet(), storage);
        this.configs.add(config);
        var joining = new PlayerRecord("Joining");
        var untouched = new PlayerRecord("Untouched");
        untouched.level = 5;
        assertThat(await(config.storage().writeSpecific(config, joining))).isTrue();
        assertThat(await(config.storage().writeSpecific(config, untouched))).isTrue();

        var fullRead = config.read();
        var joined = await(config.get(joining.uuid()));
        var created = new PlayerRecord("Created");
        assertThat(await(config.get(created.uuid()))).isNull();
        config.put(created);
        assertThat(await(config.write(created, true))).isTrue();
        storage.kill.countDown();
        assertThat(await(fullRead)).isFalse();

        joined.level = 3;
        created.level = 4;
        var replacement = new PlayerRecord("Replacement");
        replacement.setUUID(untouched.uuid());
        config.put(replacement);

        assertThat(await(config.write(joined, true))).isTrue();
        assertThat(level(config, joined.uuid().toString())).isEqualTo(3);
        assertThat(await(config.write(created, true))).isTrue();
        assertThat(level(config, created.uuid().toString())).isEqualTo(4);
        assertThat(await(config.write(replacement, true))).isFalse();
        assertThat(level(config, untouched.uuid().toString())).isEqualTo(5);
    }

    /**
     * Checks that a write from before a full read, which lands while the full read runs, does not count as a read of its
     * row: the instance is no longer in memory.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void anOldWriteDuringAFailedFullReadProtectsItsRow() throws Exception {
        StorageTestConfigs.nameCache();
        var storage = new KilledFullRead();
        var config = StorageTestConfigs.register(PlayerRecord.class, "killed_" + TABLES.incrementAndGet(), storage);
        this.configs.add(config);
        var stored = new PlayerRecord("Stored");
        stored.level = 5;

        var fullRead = config.read();
        assertThat(await(config.storage().writeSpecific(config, stored))).isTrue();
        storage.kill.countDown();
        assertThat(await(fullRead)).isFalse();
        var replacement = new PlayerRecord("Replacement");
        replacement.setUUID(stored.uuid());
        config.put(replacement);

        assertThat(await(config.write(replacement, true))).isFalse();
        assertThat(level(config, stored.uuid().toString())).isEqualTo(5);
    }

    /**
     * Checks that a reload during an outage changes nothing for an online player: the object that code held before it saves
     * and stays at the next login, and a reload after the outage keeps the changes that nothing saved.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aFailedReloadKeepsTheProgressOfAnOnlinePlayer() throws Exception {
        StorageTestConfigs.nameCache();
        try (var link = new Link()) {
            var table = "outage_" + TABLES.incrementAndGet();
            var config = StorageTestConfigs.register(PlayerRecord.class, table, link.settings().storage("atlantis_test_" + table));
            this.configs.add(config);
            var stored = new PlayerRecord("Stored");
            var other = new PlayerRecord("Other");
            assertThat(await(config.storage().writeSpecific(config, stored))).isTrue();
            assertThat(await(config.storage().writeSpecific(config, other))).isTrue();
            config.login(player(stored.uuid()));
            var held = await(config.get(stored.uuid()));

            link.down();
            assertThat(await(config.read())).isFalse();
            link.up(config);
            held.level = 6;
            config.write(held);
            assertThat(await(config.flushNow())).isTrue();
            assertThat(level(config, held.uuid().toString())).isEqualTo(6);

            held.level = 7;
            config.write(held);
            config.login(player(held.uuid()));
            assertThat(config.uuidDataMap().get(held.uuid())).isSameAs(held);
            assertThat(await(config.flushNow())).isTrue();

            held.level = 8;
            assertThat(await(config.read())).isTrue();
            assertThat(config.readFailures()).isEmpty();
            assertThat(config.uuidDataMap().get(held.uuid())).isSameAs(held);
            assertThat(config.uuidDataMap()).containsKey(other.uuid());
            assertThat(await(config.logout(player(held.uuid())))).isTrue();
            assertThat(level(config, held.uuid().toString())).isEqualTo(8);
        }
    }

    /**
     * Checks that new data that code made for a player during an outage gives way to the stored row at the next login of
     * the player, and that new data of a player without a row stays.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void theNextLoginUsesTheStoredRowAgain() throws Exception {
        StorageTestConfigs.nameCache();
        try (var link = new Link()) {
            var table = "outage_" + TABLES.incrementAndGet();
            var config = StorageTestConfigs.register(PlayerRecord.class, table, link.settings().storage("atlantis_test_" + table));
            this.configs.add(config);
            var stored = new PlayerRecord("Stored");
            stored.level = 5;
            assertThat(await(config.storage().writeSpecific(config, stored))).isTrue();
            var replacement = new PlayerRecord("Replacement");
            replacement.setUUID(stored.uuid());
            var created = new PlayerRecord("Created");

            link.down();
            assertThat(config.now(stored.uuid())).isNull();
            assertThat(config.now(created.uuid())).isNull();
            config.write(replacement);
            config.write(created);
            config.login(player(created.uuid()));
            assertThat(config.uuidDataMap().get(created.uuid())).isSameAs(created);
            link.up(config);
            assertThat(await(config.write(replacement, true))).isFalse();

            config.login(player(stored.uuid()));
            assertThat(config.uuidDataMap()).doesNotContainKey(stored.uuid());
            assertThat(config.queuedSaves()).doesNotContain(stored.uuid());
            var read = await(config.get(stored.uuid()));
            assertThat(read.level).isEqualTo(5);
            read.level = 6;
            assertThat(await(config.write(read, true))).isTrue();
            assertThat(level(config, stored.uuid().toString())).isEqualTo(6);
        }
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
     * A storage whose full read runs until the test kills it, and then fails.
     */
    private static final class KilledFullRead extends Database {

        private final CountDownLatch kill = new CountDownLatch(1);

        /**
         * Creates the storage for the MySQL container.
         */
        KilledFullRead() {
            super("atlantis_test_killed", MYSQL.getHost(), MYSQL.getMappedPort(MySQLContainer.MYSQL_PORT), "root", PASSWORD, 4, "useSSL=false", "allowPublicKeyRetrieval=true");
        }

        /**
         * Holds the query of all rows until the test kills it.
         *
         * @param connection the connection to use
         * @param sql the query
         * @param values the values of the parameters
         * @return the statement
         * @throws SQLException if the statement cannot be created, or if it is the query of all rows
         */
        @Override
        public PreparedStatement prepareStatement(Connection connection, String sql, List<@Nullable String> values) throws SQLException {
            if (this.queries() != null && sql.equals(this.queries().selectAll)) {
                try {
                    this.kill.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }

                throw new SQLException("Query execution was interrupted");
            }

            return super.prepareStatement(connection, sql, values);
        }
    }

    /**
     * A connection to the MySQL container that a test can cut and restore. It forwards a local port to the container.
     */
    private static final class Link implements AutoCloseable {

        private final int port;
        private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        private volatile ServerSocket server;

        /**
         * Opens the port.
         *
         * @throws IOException if no port can be opened
         */
        Link() throws IOException {
            this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            this.port = this.server.getLocalPort();
            this.accept(this.server);
        }

        /**
         * @return settings that connect through this link, with a short connection timeout
         */
        DatabaseSettings settings() {
            return DatabaseIntegrationTest.settings("{\"ip\": \"127.0.0.1\", \"port\": " + this.port + ", \"username\": \"root\", \"password\": \"" + PASSWORD + "\", \"connectionTimeout\": 1000, " + PROPERTIES + "}");
        }

        /**
         * Closes the port and every connection.
         *
         * @throws IOException if the port cannot be closed
         */
        void down() throws IOException {
            this.server.close();
            for (var socket : this.sockets) {
                socket.close();
            }

            this.sockets.clear();
        }

        /**
         * Opens the port again, and waits until both connections of the pool work, so that no later query meets a
         * connection of before the outage.
         *
         * @param config the config whose storage uses this link
         * @throws IOException if the port cannot be opened
         */
        void up(Config<?> config) throws IOException {
            this.server = new ServerSocket();
            this.server.setReuseAddress(true);
            this.server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), this.port));
            this.accept(this.server);
            StorageTestConfigs.awaitUntil("the database is back", () -> Link.works((Database) config.storage()));
        }

        /**
         * Uses both connections of the pool at the same time.
         *
         * @param database the storage
         * @return {@code true} if both work
         */
        private static boolean works(Database database) {
            try (var first = database.connection(); var second = database.connection()) {
                for (var connection : List.of(first, second)) {
                    try (var statement = connection.createStatement()) {
                        statement.execute("SELECT 1");
                    }
                }

                return true;
            } catch (SQLException e) {
                return false;
            }
        }

        /**
         * Accepts connections until the socket closes.
         *
         * @param server the socket of the port
         */
        private void accept(ServerSocket server) {
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try {
                        var client = server.accept();
                        var database = new Socket(MYSQL.getHost(), MYSQL.getMappedPort(MySQLContainer.MYSQL_PORT));
                        this.sockets.add(client);
                        this.sockets.add(database);
                        this.copy(client, database);
                        this.copy(database, client);
                    } catch (IOException e) {
                        Thread.yield();
                    }
                }
            });
        }

        /**
         * Copies the bytes of one socket to the other until one of them closes, then closes both.
         *
         * @param from the socket to read
         * @param to the socket to write
         */
        private void copy(Socket from, Socket to) {
            Thread.ofVirtual().start(() -> {
                try (from; to) {
                    from.getInputStream().transferTo(to.getOutputStream());
                } catch (IOException e) {
                    Thread.yield();
                }
            });
        }

        /**
         * Closes the port and every connection.
         *
         * @throws IOException if the port cannot be closed
         */
        @Override
        public void close() throws IOException {
            this.down();
        }
    }

    /**
     * Checks that a write that changes nothing succeeds on a connection that counts only the rows that changed. The old
     * upsert did this too, and the update and insert in its place must keep it.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aWriteWithoutAChangeSucceedsWithAffectedRows() throws Exception {
        var url = "jdbc:mysql://root:" + PASSWORD + "@" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(MySQLContainer.MYSQL_PORT) + "/?useAffectedRows=true";
        var config = this.register(settings("{\"url\": \"" + url + "\", " + PROPERTIES + "}"));
        var record = record("Same");

        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();
        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();

        assertThat(count(config, record.uuid().toString())).isEqualTo(1);
    }

    /**
     * Checks that new fields of a data class get columns in a table that an older version of the class created, and
     * that the rows that were already there read with the default values of the new fields.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void newFieldsAreAddedToAnExistingTable() throws Exception {
        var table = "migrated_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        var existing = record("Old");
        assertThat(await(old.storage().writeSpecific(old, existing))).isTrue();
        old.storage().destruct(old);

        var config = StorageTestConfigs.register(NullableRecord.class, table, explicit().storage("atlantis_test_" + table));
        assertThat(config).as("config registered (see the log for the database error)").isNotNull();
        this.configs.add(config);
        var added = new NullableRecord();
        added.setName("New");
        added.boxed = 11;

        assertThat(await(config.storage().writeSpecific(config, added))).isTrue();
        config.clearAll();
        var readOld = (NullableRecord) await(config.storage().readFromUUID(config, existing.uuid()));
        var readNew = (NullableRecord) await(config.storage().readFromUUID(config, added.uuid()));

        assertThat(readOld.name()).isEqualTo("Old");
        assertThat(readOld.primitive).isEqualTo(7);
        assertThat(readOld.boxed).isEqualTo(5);
        assertThat(readOld.text).isEqualTo("text");
        assertThat(readNew.boxed).isEqualTo(11);
    }

    /**
     * Checks that a table that an older version of a class made fits a class that dropped fields, made a field
     * nullable and dropped a unique key: a row with a {@code null} field saves, two rows with the same name save, and
     * the old row still reads.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aShrunkClassFitsAnExistingTable() throws Exception {
        var table = "shrunk_" + TABLES.incrementAndGet();
        var old = StorageTestConfigs.register(Record.class, table, explicit().storage("atlantis_test_" + table));
        var existing = record("Same");
        assertThat(await(old.storage().writeSpecific(old, existing))).isTrue();
        old.storage().destruct(old);

        var config = StorageTestConfigs.register(ShrunkRecord.class, table, explicit().storage("atlantis_test_" + table));
        assertThat(config).as("config registered (see the log for the database error)").isNotNull();
        this.configs.add(config);
        var added = new ShrunkRecord();
        added.setName("Same");

        assertThat(await(config.storage().writeSpecific(config, added))).isTrue();
        config.clearAll();
        var readOld = (ShrunkRecord) await(config.storage().readFromUUID(config, existing.uuid()));
        var readNew = (ShrunkRecord) await(config.storage().readFromUUID(config, added.uuid()));

        assertThat(readOld.name()).isEqualTo("Same");
        assertThat(readNew.name()).isEqualTo("Same");
        assertThat(readNew.level).isNull();
    }

    /**
     * Checks that a table whose name has characters that are not valid in a plain SQL name still works.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void tableNamesWithHyphensWork() throws Exception {
        var config = this.register(explicit(), "records-with-hyphens-" + TABLES.incrementAndGet());
        var record = record("Hyphen");

        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();
        config.clearAll();

        assertSameColumns((Record) await(config.storage().readFromUUID(config, record.uuid())), record);
    }

    /**
     * Checks that a record reads by its name, and that an unknown name gives {@code null}.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void readsByName() throws Exception {
        var config = this.register(explicit());
        var record = record("Alex");
        await(config.storage().writeSpecific(config, record));
        config.clearAll();

        assertThat(((Record) await(config.storage().readFromName(config, "Alex"))).uuid()).isEqualTo(record.uuid());
        assertThat(await(config.storage().readFromName(config, "Nobody"))).isNull();
    }

    /**
     * Checks that a name with SQL injection in it does not match a row.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void namesAreEscapedInLookups() throws Exception {
        var config = this.register(explicit());
        await(config.storage().writeSpecific(config, record("Steve")));

        assertThat(await(config.storage().readFromName(config, "x' OR '1'='1"))).isNull();
    }

    /**
     * Checks that a second write of the same record updates its row.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void writingAgainUpdatesTheRow() throws Exception {
        var config = this.register(explicit());
        var record = record("Steve");
        await(config.storage().writeSpecific(config, record));
        record.level = 99;
        record.tags = List.of("changed");

        await(config.storage().writeSpecific(config, record));
        config.clearAll();
        var read = (Record) await(config.storage().readFromUUID(config, record.uuid()));

        assertThat(read.level).isEqualTo(99);
        assertThat(read.tags).containsExactly("changed");
    }

    /**
     * Checks that a full read loads every row of the table into the config.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void readLoadsEveryRow() throws Exception {
        var config = this.register(explicit());
        for (var name : List.of("a", "b", "c")) {
            var record = record(name);
            config.put(record);
        }

        assertThat(await(config.storage().write(config))).isTrue();
        StorageTestConfigs.awaitUntil("all rows are written", () -> {
            config.clearAll();
            await(config.storage().read(config, false));
            return config.all().size() == 3;
        });

        assertThat(config.all()).extracting(record -> ((Record) record).name()).containsExactlyInAnyOrder("a", "b", "c");
    }

    /**
     * Checks that a delete returns the record and removes it from the config and from the table.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void deleteRemovesTheRow() throws Exception {
        var config = this.register(explicit());
        var record = record("Steve");
        config.put(record);
        await(config.storage().writeSpecific(config, record));

        assertThat(await(config.storage().deleteFromUUID(config, record.uuid()))).isSameAs(record);
        assertThat(config.uuidDataMap()).isEmpty();
        assertThat(await(config.storage().readFromUUID(config, record.uuid()))).isNull();
    }

    /**
     * Checks that settings with a JDBC URL connect, and that a record writes and reads through them.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void urlSettingsConnect() throws Exception {
        var url = "jdbc:mysql://root:" + PASSWORD + "@" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(MySQLContainer.MYSQL_PORT) + "/";
        var config = this.register(settings("{\"url\": \"" + url + "\", " + PROPERTIES + "}"));
        var record = record("Steve");

        assertThat(await(config.storage().writeSpecific(config, record))).isTrue();
        config.clearAll();
        assertThat(await(config.storage().readFromUUID(config, record.uuid()))).isNotNull();
    }

    private static final String PROPERTIES = "\"connections\": 2, \"properties\": {\"useSSL\": \"false\", \"allowPublicKeyRetrieval\": \"true\"}";

    /**
     * Creates settings with the host, port and credentials of the MySQL container as separate fields.
     *
     * @return the database settings
     */
    private static DatabaseSettings explicit() {
        return settings("{\"ip\": \"" + MYSQL.getHost() + "\", \"port\": " + MYSQL.getMappedPort(MySQLContainer.MYSQL_PORT)
                + ", \"username\": \"root\", \"password\": \"" + PASSWORD + "\", " + PROPERTIES + "}");
    }

    /**
     * Parses database settings with {@link DatabaseSettings.TypeAdapter}.
     *
     * @param json the settings as JSON
     * @return the parsed settings
     */
    private static DatabaseSettings settings(String json) {
        return new GsonBuilder().registerTypeAdapter(DatabaseSettings.class, new DatabaseSettings.TypeAdapter()).create().fromJson(json, DatabaseSettings.class);
    }

    /**
     * Registers a {@link Record} config with a new table and database, and tracks it so that its pool closes after
     * the test. Fails the test if the config does not register.
     *
     * @param settings the database settings to use
     * @return the registered config
     */
    private Config<Record> register(DatabaseSettings settings) {
        return this.register(settings, "records_" + TABLES.incrementAndGet());
    }

    /**
     * Registers {@link Record} with a new database storage, in the given table.
     *
     * @param settings the settings of the database
     * @param table the table name
     * @return the registered config
     */
    private Config<Record> register(DatabaseSettings settings, String table) {
        var config = StorageTestConfigs.register(Record.class, table, settings.storage("atlantis_test_" + TABLES.incrementAndGet()));
        assertThat(config).as("config registered (see the log for the database error)").isNotNull();
        this.configs.add(config);

        return config;
    }

    /**
     * Creates a record with a value in every column. The text values contain quotes and backslashes.
     *
     * @param name the name of the record
     * @return the record
     */
    private static Record record(String name) {
        var record = new Record(name);
        record.level = 12;
        record.score = 2.5;
        record.flag = true;
        record.note = "O'Brien \\' \\";
        record.payload = "binary \\ 'data'";
        record.tags = List.of("a", "b");
        return record;
    }

    /**
     * Asserts that the read record is not {@code null} and has the same value in every column as the expected record.
     *
     * @param read the record read from the database
     * @param expected the record that was written
     */
    private static void assertSameColumns(Record read, Record expected) {
        assertThat(read).isNotNull();
        assertThat(read.uuid()).isEqualTo(expected.uuid());
        assertThat(read.name()).isEqualTo(expected.name());
        assertThat(read.level).isEqualTo(expected.level);
        assertThat(read.score).isEqualTo(expected.score);
        assertThat(read.flag).isEqualTo(expected.flag);
        assertThat(read.note).isEqualTo(expected.note);
        assertThat(read.payload).isEqualTo(expected.payload);
        assertThat(read.tags).isEqualTo(expected.tags);
    }
}

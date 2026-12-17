package de.waterdu.atlantis.file.storage;

import com.google.gson.GsonBuilder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.BadTypeRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.KeywordRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.NullableRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.Record;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.ShrunkRecord;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.config.DatabaseSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
     * Checks that a column that fails to decode does not stop a full read. The other rows and columns still load.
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

        assertThat(await(config.storage().readAll(config, null, null))).isTrue();

        assertThat(config.uuidDataMap()).containsKeys(bad.uuid(), good.uuid());
        assertThat(((Record) config.uuidDataMap().get(bad.uuid())).name()).isEqualTo("Bad");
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
     * Checks that a table that cannot be created stops the config from registering, instead of every write failing
     * later.
     */
    @Test
    void aTableThatCannotBeCreatedStopsTheRegistration() {
        var table = "bad_" + TABLES.incrementAndGet();
        var storage = explicit().storage("atlantis_test_" + table);

        assertThatThrownBy(() -> StorageTestConfigs.register(BadTypeRecord.class, table, storage)).isInstanceOf(NullPointerException.class);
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

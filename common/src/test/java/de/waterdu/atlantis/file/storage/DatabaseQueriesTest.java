package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.AutoIncrementRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.KeywordRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.NullableRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.PlayerRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.Record;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.ShrunkRecord;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Checks the SQL that Database generates, without a database.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class DatabaseQueriesTest {

    private static final String DB = "testdb";
    private static final String TABLE = "`" + DB + "`.`mod_records`";

    /**
     * Checks that the schema has one element per annotated field, with the correct types and keys.
     */
    @Test
    void schemaHasOneElementPerAnnotatedField() {
        var schema = Database.Schema.of("mod", "records", Record.class);

        assertThat(schema.table()).isEqualTo("mod_records");
        assertThat(schema.elements()).extracting(Database.Schema.Element::name)
                .containsExactlyInAnyOrder("uuid", "name", "level", "score", "flag", "note", "payload", "tags");
        assertThat(schema.autoIncrementElements()).isZero();
        var uuid = element(schema, "uuid");
        assertThat(uuid.type()).isEqualTo("VARCHAR(36)");
        assertThat(uuid.primaryKey()).isTrue();
        assertThat(uuid.uniqueKey()).isTrue();
        assertThat(element(schema, "name").uniqueKey()).isTrue();
        assertThat(element(schema, "tags").type()).isEqualTo("JSON");
    }

    /**
     * Checks that the schema of a subclass has the columns of its superclass first, including private fields.
     */
    @Test
    void schemaIncludesTheFieldsOfSuperclasses() {
        var schema = Database.Schema.of("mod", "keywords", KeywordRecord.class);

        assertThat(schema.elements()).extracting(Database.Schema.Element::name)
                .containsExactly("uuid", "name", "level", "score", "flag", "note", "payload", "tags", "order", "key", "rank");
    }

    /**
     * Checks the {@code CREATE DATABASE} and {@code CREATE TABLE} statements, with every name in backticks.
     */
    @Test
    void createStatements() {
        var queries = queries(Record.class);

        assertThat(queries.createDatabase).isEqualTo("CREATE DATABASE IF NOT EXISTS `" + DB + "`");
        assertThat(queries.createTable).startsWith("CREATE TABLE IF NOT EXISTS " + TABLE + " (").endsWith(")");
        assertThat(queries.createTable)
                .contains("`uuid` VARCHAR(36) NOT NULL PRIMARY KEY")
                .contains("`name` VARCHAR(30) NOT NULL UNIQUE")
                .contains("`level` INT NOT NULL")
                .contains("`payload` BLOB NOT NULL")
                .contains("`tags` JSON NOT NULL");
    }

    /**
     * Checks that an added column can hold {@code NULL}, keeps a unique key and never becomes a primary key.
     */
    @Test
    void addedColumnsCanHoldNull() {
        var schema = schema(Record.class);
        var queries = Database.Queries.of(DB, schema);

        assertThat(queries.addColumn(element(schema, "level"))).isEqualTo("ALTER TABLE " + TABLE + " ADD COLUMN `level` INT");
        assertThat(queries.addColumn(element(schema, "name"))).isEqualTo("ALTER TABLE " + TABLE + " ADD COLUMN `name` VARCHAR(30) UNIQUE");
        assertThat(queries.addColumn(element(schema, "uuid"))).isEqualTo("ALTER TABLE " + TABLE + " ADD COLUMN `uuid` VARCHAR(36)");
    }

    /**
     * Checks that an added column whose field can be {@code null} is marked until its rows have the default value, and
     * that a primitive field needs no mark.
     */
    @Test
    void addedColumnsOfNullableFieldsAreMarked() {
        var schema = schema(NullableRecord.class);
        var queries = Database.Queries.of(DB, schema);

        assertThat(queries.addColumn(element(schema, "text"))).isEqualTo("ALTER TABLE " + TABLE + " ADD COLUMN `text` TEXT COMMENT 'atlantis:fill'");
        assertThat(queries.fillColumn(element(schema, "text"))).isEqualTo("UPDATE " + TABLE + " SET `text` = ? WHERE `text` IS NULL");
        assertThat(queries.finishColumn(element(schema, "text"), "varchar(50)", "it's")).isEqualTo("ALTER TABLE " + TABLE + " MODIFY COLUMN `text` varchar(50) NULL DEFAULT (_utf8mb4 X'69742773')");
        assertThat(queries.addColumn(element(schema, "primitive"))).isEqualTo("ALTER TABLE " + TABLE + " ADD COLUMN `primitive` INT");
    }

    /**
     * Checks that the name of player data is not unique, although its field declares a unique key, and that the index
     * of an older version is dropped.
     */
    @Test
    void theNameOfPlayerDataIsNotUnique() {
        var schema = schema(PlayerRecord.class);

        assertThat(element(schema, "name").uniqueKey()).isFalse();
        assertThat(Database.Queries.uniqueIndexesToDrop(schema, Map.of("name", List.of("name")))).containsExactly("name");
    }

    /**
     * Checks that the insert has one parameter per column and never changes a row that exists, and that the update sets
     * every column except the UUID, in the row of the UUID only.
     */
    @Test
    void insertAndUpdateHaveOneParameterPerColumn() {
        var queries = queries(Record.class);

        assertThat(queries.insertElement).isEqualTo("INSERT INTO " + TABLE
                + " (`uuid`, `name`, `level`, `score`, `flag`, `note`, `payload`, `tags`) VALUES (?, ?, ?, ?, ?, ?, ?, ?)");
        assertThat(queries.updateElement).isEqualTo("UPDATE " + TABLE
                + " SET `name` = ?, `level` = ?, `score` = ?, `flag` = ?, `note` = ?, `payload` = ?, `tags` = ? WHERE `uuid` = ?");
    }

    /**
     * Checks that the values of the insert parameters are the encoded fields, in column order, and that text is passed
     * as it is, without escapes.
     */
    @Test
    void valuesAreTheEncodedFieldsInColumnOrder() {
        var config = StorageTestConfigs.register(Record.class, "records", new Volatile());
        var record = record();
        record.note = "O'Brien said \\' OR 1=1 --";

        var values = queries(Record.class).values(config, record, schema(Record.class));

        assertThat(values).hasSize(8);
        assertThat(values.subList(0, 7)).containsExactly(record.uuid().toString(), "Steve", "12", "2.5", "1", "O'Brien said \\' OR 1=1 --", "binary");
        assertThat(values.get(7)).isNotNull().satisfies(json -> assertThat(json.replaceAll("\\s", "")).isEqualTo("[\"a\",\"b\"]"));
    }

    /**
     * Checks that a {@code null} field gives a {@code null} value, which is stored as SQL {@code NULL} and not as the
     * text {@code null}, when its column can hold {@code NULL}.
     */
    @Test
    void aNullFieldInANullableColumnGivesANullValue() {
        var config = StorageTestConfigs.register(Record.class, "records", new Volatile());
        var record = record();
        record.note = null;

        var values = queries(Record.class).values(config, record, schema(Record.class), Set.of("note"));

        assertThat(values.get(5)).isNull();
    }

    /**
     * Checks that a {@code null} field with the JSON encoder gives the text {@code null} when its column cannot hold
     * {@code NULL}, so that the write does not fail, and the value reads back as {@code null}.
     */
    @Test
    void aNullJsonFieldInANotNullColumnGivesTheTextNull() {
        var config = StorageTestConfigs.register(Record.class, "records", new Volatile());
        var record = record();
        record.tags = null;

        var values = queries(Record.class).values(config, record, schema(Record.class), Set.of());

        assertThat(values.get(7)).isEqualTo("null");
    }

    /**
     * Checks that a {@code null} field with the JSON encoder also gives the text {@code null} when its column was added
     * later and can hold {@code NULL}, so that it differs from a row that is older than the column.
     */
    @Test
    void aNullJsonFieldInAnAddedColumnGivesTheTextNull() {
        var config = StorageTestConfigs.register(Record.class, "records", new Volatile());
        var record = record();
        record.tags = null;

        var values = queries(Record.class).values(config, record, schema(Record.class), Set.of("tags"));

        assertThat(values.get(7)).isEqualTo("null");
    }

    /**
     * Checks that a {@code null} field with another encoder fails the write when its column cannot hold {@code NULL},
     * with a message that names the field.
     */
    @Test
    void aNullTextFieldInANotNullColumnFailsTheWrite() {
        var config = StorageTestConfigs.register(Record.class, "records", new Volatile());
        var record = record();
        record.note = null;

        assertThatIllegalArgumentException()
                .isThrownBy(() -> queries(Record.class).values(config, record, schema(Record.class), Set.of()))
                .withMessageContaining("note");
    }

    /**
     * Checks that names with special characters, names that are SQL keywords, and backticks in names are valid.
     */
    @Test
    void namesAreQuotedWithBackticks() {
        assertThat(Database.Queries.quote("my-mod")).isEqualTo("`my-mod`");
        assertThat(Database.Queries.quote("order")).isEqualTo("`order`");
        assertThat(Database.Queries.quote("a`b")).isEqualTo("`a``b`");

        var queries = Database.Queries.of("my-mod", schema(Record.class));

        assertThat(queries.createDatabase).isEqualTo("CREATE DATABASE IF NOT EXISTS `my-mod`");
        assertThat(queries.selectAll).isEqualTo("SELECT * FROM `my-mod`.`mod_records`");
    }

    /**
     * Checks that an auto-increment column is declared in the table but left out of the insert statement and its
     * values.
     */
    @Test
    void autoIncrementColumnsAreLeftToTheDatabase() {
        var config = StorageTestConfigs.register(AutoIncrementRecord.class, "auto", new Volatile());
        var schema = Database.Schema.of("mod", "auto", AutoIncrementRecord.class);
        var queries = Database.Queries.of(DB, schema);
        var record = new AutoIncrementRecord();

        assertThat(schema.autoIncrementElements()).isEqualTo(1);
        assertThat(queries.createTable).contains("`id` INT NOT NULL AUTO_INCREMENT PRIMARY KEY");
        assertThat(queries.insertElement).isEqualTo("INSERT INTO `" + DB + "`.`mod_auto` (`uuid`, `name`) VALUES (?, ?)");
        assertThat(queries.updateElement).isEqualTo("UPDATE `" + DB + "`.`mod_auto` SET `name` = ? WHERE `uuid` = ?");
        assertThat(queries.values(config, record, schema)).containsExactly(record.uuid().toString(), "");
        assertThat(Database.Queries.updateValues(schema, queries.values(config, record, schema), record.uuid())).containsExactly("", record.uuid().toString());
    }

    /**
     * Checks the select and delete statements by UUID and by name, and the select-all statement.
     */
    @Test
    void lookupsByUuidAndName() {
        var queries = queries(Record.class);

        assertThat(queries.selectElementUUID).isEqualTo("SELECT * FROM " + TABLE + " WHERE `uuid` = ?");
        assertThat(queries.deleteElementUUID).isEqualTo("DELETE FROM " + TABLE + " WHERE `uuid` = ?");
        assertThat(queries.selectElementName).isEqualTo("SELECT * FROM " + TABLE + " WHERE `name` = ?");
        assertThat(queries.selectAll).isEqualTo("SELECT * FROM " + TABLE);
    }

    /**
     * Creates a record named {@code Steve} with fixed column values.
     *
     * @return the record
     */
    private static Record record() {
        var record = new Record("Steve");
        record.level = 12;
        record.score = 2.5;
        record.flag = true;
        record.payload = "binary";
        record.tags = List.of("a", "b");
        return record;
    }

    /**
     * Creates the schema of a class for the {@code records} table of the mod {@code mod}.
     *
     * @param type the data class
     * @return the schema
     */
    private static Database.Schema schema(Class<?> type) {
        return Database.Schema.of("mod", "records", type);
    }

    /**
     * Creates queries for the test database and the schema of a class.
     *
     * @param type the data class
     * @return the queries
     */
    private static Database.Queries queries(Class<?> type) {
        return Database.Queries.of(DB, schema(type));
    }

    /**
     * Checks which columns of a table that {@link Record} made must hold {@code NULL} for {@link ShrunkRecord}: the
     * level, whose field allows {@code null} now, and the columns that no field uses and that have no default. The
     * primary key, the name and a column with a default stay.
     */
    @Test
    void columnsToRelaxForAShrunkClass() {
        var schema = Database.Schema.of("mod", "records", ShrunkRecord.class);
        var columns = List.of(
                new Database.Column("uuid", false, "varchar(36)", true, false),
                new Database.Column("name", false, "varchar(16)", false, false),
                new Database.Column("level", false, "int", false, false),
                new Database.Column("score", false, "double", false, false),
                new Database.Column("flag", false, "tinyint(1)", false, true),
                new Database.Column("note", true, "text", false, false)
        );

        assertThat(Database.Queries.columnsToRelax(schema, columns)).extracting(Database.Column::name).containsExactly("level", "score");
    }

    /**
     * Checks the statement that lets a column hold {@code NULL}, with the type of the column.
     */
    @Test
    void relaxColumnKeepsTheType() {
        var schema = Database.Schema.of("mod", "records", ShrunkRecord.class);
        var queries = Database.Queries.of(DB, schema);

        assertThat(queries.relaxColumn(new Database.Column("score", false, "double", false, false)))
                .isEqualTo("ALTER TABLE " + TABLE + " MODIFY COLUMN `score` double NULL");
    }

    /**
     * Checks that the unique index of a field without {@code uniqueKey} and of a column that no field uses are
     * dropped, and that the index on uuid, an index that the class declares and indexes on more columns stay.
     */
    @Test
    void uniqueIndexesToDrop() {
        var indexes = new LinkedHashMap<String, List<String>>();
        indexes.put("name", List.of("name"));
        indexes.put("uuid", List.of("uuid"));
        indexes.put("payload", List.of("payload"));
        indexes.put("pair", List.of("name", "level"));

        assertThat(Database.Queries.uniqueIndexesToDrop(Database.Schema.of("mod", "records", ShrunkRecord.class), indexes)).containsExactly("name", "payload");
        assertThat(Database.Queries.uniqueIndexesToDrop(Database.Schema.of("mod", "records", Record.class), indexes)).containsExactly("payload");
        assertThat(Database.Queries.of(DB, Database.Schema.of("mod", "records", Record.class)).dropIndex("name"))
                .isEqualTo("ALTER TABLE " + TABLE + " DROP INDEX `name`");
    }

    /**
     * Finds an element of a schema by its name.
     *
     * @param schema the schema to search
     * @param name the name of the element
     * @return the element
     * @throws java.util.NoSuchElementException if the schema has no element with that name
     */
    private static Database.Schema.Element element(Database.Schema schema, String name) {
        return schema.elements().stream().filter(element -> element.name().equals(name)).findFirst().orElseThrow();
    }
}

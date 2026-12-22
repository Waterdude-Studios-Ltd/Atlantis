package de.waterdu.atlantis.file.storage;

import com.google.gson.Gson;
import de.waterdu.atlantis.file.ClassHolder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ReadFailureException;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.java.ReflectionUtils;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests that {@link Database} storage keeps a row that does not decode, and that a failed query does not give
 * {@code null}, so that no new data replaces the row.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class DatabaseReadFailureTest {

    /**
     * Checks that a read by UUID of a row with a column that does not decode fails with a
     * {@link ReadFailureException}, records the row, and that a save of new data for the UUID sends no query.
     *
     * @throws SQLException if a stub fails
     */
    @Test
    void aRowThatDoesNotDecodeIsNotReplaced() throws SQLException {
        var uuid = UUID.randomUUID();
        var storage = new StubDatabase(StubDatabase.row(uuid, "[broken"));
        var config = StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage);

        var read = storage.readFromUUID(config, uuid);

        assertThat(read).failsWithin(60, TimeUnit.SECONDS).withThrowableThat().havingCause().isInstanceOf(ReadFailureException.class);
        assertThat(config.readFailures()).containsOnlyKeys(storage.table() + "/" + uuid);
        assertThat(config.uuidDataMap()).doesNotContainKey(uuid);
        var created = new DatabaseFixtures.Record("steve");
        created.setUUID(uuid);
        assertThat(await(storage.writeSpecific(config, created))).isFalse();
        verify(storage.statement, never()).executeUpdate();
    }

    /**
     * Checks that a full read leaves a row with a column that does not decode out of memory, completes with
     * {@code false} and records the row.
     *
     * @throws SQLException if a stub fails
     */
    @Test
    void aFullReadSkipsAndRecordsARowThatDoesNotDecode() throws SQLException {
        var uuid = UUID.randomUUID();
        var storage = new StubDatabase(StubDatabase.row(uuid, "[broken"));
        var config = StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage);

        assertThat(await(config.read())).isFalse();

        assertThat(config.all()).isEmpty();
        assertThat(config.readFailures()).containsOnlyKeys(storage.table() + "/" + uuid);
    }

    /**
     * Checks that a row that decodes again after a fix is read, and that its failure is no longer recorded.
     *
     * @throws SQLException if a stub fails
     */
    @Test
    void aFixedRowReadsAgain() throws SQLException {
        var uuid = UUID.randomUUID();
        var storage = new StubDatabase(StubDatabase.row(uuid, "[broken"));
        var config = StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage);
        assertThat(storage.readFromUUID(config, uuid)).failsWithin(60, TimeUnit.SECONDS);

        storage.rows = StubDatabase.row(uuid, "[\"a\"]");

        assertThat(await(storage.readFromUUID(config, uuid))).isNotNull();
        assertThat(config.readFailures()).isEmpty();
    }

    /**
     * Checks that a read by UUID whose query fails completes with the error, not with {@code null}, so that a login
     * does not make new data that replaces the row.
     */
    @Test
    void aFailedQueryIsNotAnEmptyResult() {
        var storage = new StubDatabase(null);
        var config = StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage);

        var read = storage.readFromUUID(config, UUID.randomUUID());

        assertThat(read).failsWithin(60, TimeUnit.SECONDS).withThrowableThat().havingCause().isInstanceOf(SQLException.class);
    }

    /**
     * Checks that a column that fails to decode with an {@link Error}, such as a class of another mod that is gone,
     * fails the read, records the row, and that no new data replaces it.
     *
     * @throws SQLException if a stub fails
     */
    @Test
    void anErrorInADecoderIsNotAnEmptyResult() throws SQLException {
        var uuid = UUID.randomUUID();
        var row = StubDatabase.row(uuid, "[]");
        when(row.getString("broken")).thenReturn("\"stored\"");
        var storage = new StubDatabase(row);
        var config = StorageTestConfigs.register(DatabaseFixtures.BrokenRecord.class, "records", storage);

        var read = storage.readFromUUID(config, uuid);

        assertThat(read).failsWithin(60, TimeUnit.SECONDS).withThrowableThat().havingCause().isInstanceOf(ReadFailureException.class);
        assertThat(config.readFailures()).containsOnlyKeys(storage.table() + "/" + uuid);
        var created = new DatabaseFixtures.BrokenRecord();
        created.setUUID(uuid);
        assertThat(await(storage.writeSpecific(config, created))).isFalse();
    }

    /**
     * Checks that a delete of a row that failed to read ends its failure, so that new data for the UUID saves.
     *
     * @throws SQLException if a stub fails
     */
    @Test
    void aDeletedRowIsNoLongerAFailure() throws SQLException {
        var uuid = UUID.randomUUID();
        var storage = new StubDatabase(StubDatabase.row(uuid, "[broken"));
        var config = StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage);
        assertThat(storage.readFromUUID(config, uuid)).failsWithin(60, TimeUnit.SECONDS);

        await(storage.deleteFromUUID(config, uuid));

        assertThat(config.readFailures()).isEmpty();
        var created = new DatabaseFixtures.Record("steve");
        created.setUUID(uuid);
        assertThat(await(storage.writeSpecific(config, created))).isTrue();
    }

    /**
     * Checks that a full read whose query fails is recorded, so that the load of the mod counts as failed.
     */
    @Test
    void aFailedFullReadIsRecorded() {
        var storage = new StubDatabase(null);
        var config = StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage);

        assertThat(await(config.read())).isFalse();

        assertThat(config.readFailures()).containsOnlyKeys(storage.table());
    }

    /**
     * Checks that a row that is still refused stays in the recorded failures: after a full read that fails, and after a
     * full read that finds the row while other data is in memory.
     *
     * @throws SQLException if a stub fails
     */
    @Test
    void aRefusedRowStaysRecorded() throws SQLException {
        var uuid = UUID.randomUUID();
        var storage = new StubDatabase(StubDatabase.row(uuid, "[broken"));
        var config = StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage);
        var row = storage.table() + "/" + uuid;
        assertThat(storage.readFromUUID(config, uuid)).failsWithin(60, TimeUnit.SECONDS);

        storage.rows = null;
        assertThat(await(config.read())).isFalse();
        assertThat(config.readFailures()).containsOnlyKeys(storage.table(), row);

        var replacement = new DatabaseFixtures.Record("steve");
        replacement.setUUID(uuid);
        config.put(replacement);
        storage.rows = StubDatabase.row(uuid, "[]");
        assertThat(await(storage.readAll(config, null, null))).isTrue();
        assertThat(storage.coversStoredData(uuid)).isTrue();
        assertThat(config.readFailures()).containsOnlyKeys(row);

        storage.rows = StubDatabase.row(uuid, "[]");
        assertThat(await(config.read())).isTrue();
        assertThat(config.readFailures()).isEmpty();
    }

    /**
     * Checks that a full read clears the memory while it holds the lock of the row states.
     *
     * @throws SQLException if a stub fails
     * @throws IllegalAccessException if the row states cannot be read
     */
    @Test
    void aFullReadClearsTheMemoryUnderTheLock() throws SQLException, IllegalAccessException {
        var storage = new StubDatabase(StubDatabase.row(UUID.randomUUID(), "[]"));
        var config = spy(StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage));
        var states = ReflectionUtils.field(Database.class, "rows").get(storage);
        var locked = new ArrayList<Boolean>();
        doAnswer(invocation -> {
            locked.add(Thread.holdsLock(states));
            return invocation.callRealMethod();
        }).when(config).clearAll();

        assertThat(await(storage.read(config, false))).isTrue();

        assertThat(locked).containsExactly(true);
    }

    /**
     * Checks that a row that an insert finds after a failed full read is refused, stays covered and is recorded.
     *
     * @throws SQLException if a stub fails
     */
    @Test
    void aRowThatAnInsertFindsIsRecorded() throws SQLException {
        var uuid = UUID.randomUUID();
        var storage = new StubDatabase(null);
        var config = StorageTestConfigs.register(DatabaseFixtures.Record.class, "records", storage);
        assertThat(await(config.read())).isFalse();
        storage.rows = StubDatabase.row(uuid, "[]");
        when(storage.statement.executeUpdate()).thenThrow(new SQLIntegrityConstraintViolationException("Duplicate entry", "23000", 1062));
        var created = new DatabaseFixtures.Record("steve");
        created.setUUID(uuid);

        assertThat(await(storage.writeSpecific(config, created))).isFalse();

        assertThat(storage.coversStoredData(uuid)).isTrue();
        assertThat(config.readFailures()).containsOnlyKeys(storage.table(), storage.table() + "/" + uuid);
    }

    /**
     * A database storage without a database: the schema and queries come from the data class, and each query gives
     * the stub rows. Without rows, each connection fails.
     */
    private static final class StubDatabase extends Database {

        private final PreparedStatement statement = mock(PreparedStatement.class);
        private @Nullable ResultSet rows;
        private String table = "";

        /**
         * Creates the storage.
         *
         * @param rows the rows of each query, or {@code null} to fail each connection
         */
        StubDatabase(@Nullable ResultSet rows) {
            super("jdbc:mysql://localhost:1/none", "stub", 1);
            this.rows = rows;
        }

        /**
         * Creates a result with one row of {@link DatabaseFixtures.Record}.
         *
         * @param uuid the UUID of the row
         * @param tags the raw JSON of the {@code tags} column
         * @return the result
         * @throws SQLException if a stub fails
         */
        static ResultSet row(UUID uuid, String tags) throws SQLException {
            var rows = mock(ResultSet.class);
            when(rows.next()).thenReturn(true, false);
            when(rows.getString(anyString())).thenReturn(null);
            when(rows.getString("uuid")).thenReturn(uuid.toString());
            when(rows.getString("name")).thenReturn("steve");
            when(rows.getString("tags")).thenReturn(tags);
            return rows;
        }

        /**
         * @return the table name of the schema, with the prefix that the settings give it
         */
        String table() {
            return this.table;
        }

        /**
         * Sets the schema and the queries without a connection.
         */
        @Override
        public <T extends Configuration> void init(Config<T> config, String modId, String key, String path, Gson gson, T configuration, ClassHolder<T> classes) {
            var schema = Schema.of(modId, path.toLowerCase(), classes.getConfigurationClass());
            this.table = schema.table();
            try {
                ReflectionUtils.field(Database.class, "schema").set(this, schema);
                ReflectionUtils.field(Database.class, "queries").set(this, Queries.of(modId, schema));
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        /**
         * @return a connection stub
         * @throws SQLException if the storage has no rows
         */
        @Override
        public Connection connection() throws SQLException {
            if (this.rows == null) {
                throw new SQLException("No database");
            }

            return mock(Connection.class);
        }

        /**
         * @return a statement whose query gives the stub rows
         * @throws SQLException if a stub fails
         */
        @Override
        public PreparedStatement prepareStatement(Connection connection, String sql, List<@Nullable String> values) throws SQLException {
            when(this.statement.executeQuery()).thenReturn(this.rows);
            return this.statement;
        }
    }
}

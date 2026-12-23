package de.waterdu.atlantis.file.storage;

import com.google.common.collect.Lists;
import com.google.common.collect.Sets;
import com.google.gson.Gson;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.ClassHolder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.DatabaseEncoders;
import de.waterdu.atlantis.file.DatabaseSerializable;
import de.waterdu.atlantis.file.FieldHolder;
import de.waterdu.atlantis.file.ReadFailureException;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.InvalidClassException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Stores data in a MySQL table, one row for each instance.
 * <p>
 * The details come from the {@link Config} instance where possible. If you pass properties instead, include at least
 * {@code serverName}, {@code port}, {@code databaseName}, {@code user} and {@code password}.
 */
public class Database implements Storage {

    private static final int DUPLICATE_KEY = 1062;
    private static final int DUPLICATE_INDEX = 1061;

    private final HikariConfig config;
    private final StorageTasks.Sequencer sequencer = new StorageTasks.Sequencer();
    private HikariDataSource hikari;
    private Schema schema;
    private @Nullable Queries queries;
    private volatile Set<String> nullableColumns = Set.of();
    private final RowStates rows = new RowStates();
    private final Set<CompletableFuture<?>> deletes = ConcurrentHashMap.newKeySet();
    private final FullReads fullReads = new FullReads(this.rows);

    /**
     * @param properties data source properties in the form {@code key=value}
     */
    public Database(
            String poolName,
            String ip,
            int port,
            String username,
            String password,
            int maxPoolSize,
            String... properties
    ) {
        this(poolName, ip, port, username, password, 5, maxPoolSize, 10000, 600000, 600000, properties);
    }

    /**
     * @param properties data source properties in the form {@code key=value}
     */
    public Database(
            String poolName,
            String ip,
            int port,
            String username,
            String password,
            int minIdle,
            int maxPoolSize,
            int connectionTimeout,
            int idleTimeout,
            int leakDetection,
            String... properties
    ) {
        this(
                Database.jdbcUrl(ip, port),
                poolName,
                minIdle,
                maxPoolSize,
                connectionTimeout,
                idleTimeout,
                leakDetection,
                TextUtils.join(properties,
                        "serverName=" + ip,
                        "port=" + port,
                        "user=" + username,
                        "password=" + password
                )
        );
    }

    /**
     * @param properties data source properties in the form {@code key=value}
     */
    public Database(String jdbc, String poolName, int maxPoolSize, String... properties) {
        this(jdbc, poolName, 5, maxPoolSize, 10000, 600000, 600000, properties);
    }

    /**
     * @param properties data source properties in the form {@code key=value}
     */
    public Database(
            String jdbc,
            String poolName,
            int minIdle,
            int maxPoolSize,
            int connectionTimeout,
            int idleTimeout,
            int leakDetection,
            String... properties
    ) {
        this.config = new HikariConfig();
        this.config.setMaximumPoolSize(Math.max(1, maxPoolSize));
        this.config.setMinimumIdle(minIdle);
        this.config.setPoolName(poolName);
        this.config.setJdbcUrl(jdbc);

        for (var property : Settings.get().getHikariProperties().entrySet()) {
            this.config.addDataSourceProperty(property.getKey(), property.getValue());
        }

        for (var property : properties) {
            var kv = property.split("=", 2);
            if (kv.length == 2) {
                this.config.addDataSourceProperty(kv[0], kv[1]);
            }
        }

        this.config.setConnectionTimeout(connectionTimeout);
        this.config.setIdleTimeout(idleTimeout);
        this.config.setLeakDetectionThreshold(leakDetection);
        this.config.setConnectionTestQuery("SELECT 1");
    }

    /**
     * Creates the JDBC URL of a MySQL server. The URL holds no credentials, because they are passed as data source
     * properties. An IPv6 address is put in brackets.
     *
     * @param host the host name or the IP address of the server
     * @param port the port of the server
     * @return the JDBC URL
     */
    static String jdbcUrl(String host, int port) {
        var address = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        return "jdbc:mysql://" + address + ":" + port + "/";
    }

    /**
     * Opens the connection pool, or shares the pool of another storage with the same connection settings. Then it
     * builds the {@link Schema} and the {@link Queries}, and creates the database and the table if they do not exist.
     * It can run again after {@link #destruct}.
     *
     * @param config the config that uses this storage
     * @param modId the ID of the mod that owns the config. The settings can map it to a different database name.
     * @param key the key of the config
     * @param path the table name, in lower case
     * @param gson the Gson instance of the config
     * @param configuration the default configuration instance
     * @param classes the classes of the config
     * @param <T> the configuration type
     * @throws InvalidClassException if the configuration is not {@link Data}
     * @throws SQLException if the test query fails, or if the database or the table cannot be created
     * @throws NoSuchFieldException if the configuration type has no {@code uuid} or {@code name} field
     */
    @Override
    public <T extends Configuration> void init(
            Config<T> config,
            String modId,
            String key,
            String path,
            Gson gson,
            T configuration,
            ClassHolder<T> classes
    ) throws InvalidClassException, SQLException, NoSuchFieldException {
        var clazz = classes.getConfigurationClass();

        var originalModId = modId;
        modId = Settings.get().getDatabaseName(modId);

        if (!(configuration instanceof Data)) {
            throw new InvalidClassException("Only data configuration types can be written to database");
        }

        if (Schema.findField(clazz, "uuid") == null) {
            throw new NoSuchFieldException("Database data requires a uuid field");
        }

        if (Schema.findField(clazz, "name") == null) {
            throw new NoSuchFieldException("Database data requires a name field");
        }

        this.config.addDataSourceProperty("databaseName", modId);

        if (this.hikari != null) {
            DatabasePools.release(this.hikari);
            this.hikari = null;
        }

        this.hikari = DatabasePools.acquire(this.config);

        try (var connection = this.connection()) {
            try (var stmt = this.createStatement(connection)) {
                stmt.execute(this.config.getConnectionTestQuery());
            }
        }

        this.schema = Schema.of(originalModId, path.toLowerCase(), clazz);
        this.queries = Queries.of(modId, this.schema);

        try (var connection = this.connection()) {
            try (var stmt = this.createStatement(connection)) {
                stmt.execute(this.queries.createDatabase);
            } catch (SQLException e) {
                AtlantisLogger.error("Failed to create the database of {}: {}", config.name(), e.getMessage());
                throw e;
            }

            try (var stmt = this.createStatement(connection)) {
                stmt.execute(this.queries.createTable);
            } catch (SQLException e) {
                AtlantisLogger.error("Failed to create the table of {}: {}", config.name(), e.getMessage());
                throw e;
            }

            this.reconcileTable(config, connection);
            this.requireUniqueUuid(config, connection);
        }
    }

    /**
     * Makes sure that the table has a unique index on the {@code uuid} column alone, so that two servers cannot add two
     * rows for one instance. If there is none, it adds one. A table that already has rows with the
     * same UUID cannot get the index, and the registration fails.
     *
     * @param config the config that uses this storage
     * @param connection the connection to use
     * @param <T> the configuration type
     * @throws SQLException if the index cannot be read or added, or the table has rows with the same UUID
     */
    private <T extends Configuration> void requireUniqueUuid(Config<T> config, Connection connection) throws SQLException {
        try (var stmt = this.prepareStatement(connection, Queries.SELECT_UNIQUE_UUID_INDEX, List.of(this.queries.database, this.queries.table))) {
            try (var rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }

        try (var stmt = this.createStatement(connection)) {
            try (var rs = stmt.executeQuery(this.queries.selectDuplicateUuid)) {
                if (rs.next()) {
                    throw new SQLException("The table of " + config.name() + " has no unique index on uuid, and it has more than one row with the UUID " + rs.getString(1) + ". Remove the extra rows, then start the server again.");
                }
            }
        }

        try (var stmt = this.createStatement(connection)) {
            stmt.execute(this.queries.addUniqueUuid(this.schema));
            AtlantisLogger.info("Added a unique index on uuid to the table of {}", config.name());
        } catch (SQLException e) {
            AtlantisLogger.error("Failed to add a unique index on uuid to the table of {}: {}", config.name(), e.getMessage());
            throw e;
        }
    }

    /**
     * Makes the table fit the data class, so that a class can change after its table exists:
     * <ul>
     *     <li>Adds a column for each field of the schema that the table does not have yet. The new columns can hold
     *     {@code NULL}, so that the rows that exist get a value. Such a value reads as the default value of the field
     *     (see {@link #decodeRow}).</li>
     *     <li>Fills a new column whose field has {@code notNull = false} with the default value of the field in the rows
     *     that exist, because {@code NULL} is a value of such a field. The comment {@link Queries#FILL_COMMENT} marks
     *     the column until this is done, so a start that was interrupted does it again. A column with a unique key
     *     stays {@code NULL}.</li>
     *     <li>Lets a column hold {@code NULL} when its field has {@code notNull = false} now.</li>
     *     <li>Keeps a column that no field uses, but lets it hold {@code NULL} if it has no default, so that inserts
     *     without it work.</li>
     *     <li>Adds a plain index on the name of player data, with {@link #addNameIndex}.</li>
     *     <li>Drops a unique index on one column whose field no longer has {@code uniqueKey}, or which no field uses.
     *     The index on {@code uuid}, the primary key and indexes on more than one column stay.</li>
     * </ul>
     * Each change is logged. A change that fails is logged, and the other changes still run.
     *
     * @param config the config that uses this storage
     * @param connection the connection to use
     * @param <T> the configuration type
     * @throws SQLException if the columns cannot be read or added
     */
    private <T extends Configuration> void reconcileTable(Config<T> config, Connection connection) throws SQLException {
        var columns = new ArrayList<Column>();
        var toFill = new HashMap<String, String>();
        try (var stmt = this.prepareStatement(connection, Queries.SELECT_COLUMN_DETAILS, List.of(this.queries.database, this.queries.table))) {
            try (var rs = stmt.executeQuery()) {
                while (rs.next()) {
                    columns.add(new Column(rs.getString(1).toLowerCase(), "YES".equalsIgnoreCase(rs.getString(2)), rs.getString(3), "PRI".equalsIgnoreCase(rs.getString(4)), rs.getBoolean(5)));
                    if (Queries.FILL_COMMENT.equals(rs.getString(6))) {
                        toFill.put(rs.getString(1).toLowerCase(), rs.getString(3));
                    }
                }
            }
        }

        var uniqueIndexes = new LinkedHashMap<String, List<String>>();
        try (var stmt = this.prepareStatement(connection, Queries.SELECT_UNIQUE_INDEXES, List.of(this.queries.database, this.queries.table))) {
            try (var rs = stmt.executeQuery()) {
                while (rs.next()) {
                    uniqueIndexes.computeIfAbsent(rs.getString(1), name -> new ArrayList<>()).add(rs.getString(2).toLowerCase());
                }
            }
        }

        var relaxed = new HashSet<String>();
        for (var column : Queries.columnsToRelax(this.schema, columns)) {
            try (var stmt = this.createStatement(connection)) {
                stmt.execute(this.queries.relaxColumn(column));
                relaxed.add(column.name());
                AtlantisLogger.info("Column {} of the table of {} can now hold NULL", column.name(), config.name());
            } catch (SQLException e) {
                AtlantisLogger.error("Failed to let column {} of the table of {} hold NULL: {}", column.name(), config.name(), e.getMessage());
            }
        }

        if (config.isPlayerData()) {
            this.addNameIndex(config, connection, columns);
        }

        for (var index : Queries.uniqueIndexesToDrop(this.schema, uniqueIndexes)) {
            try (var stmt = this.createStatement(connection)) {
                stmt.execute(this.queries.dropIndex(index));
                AtlantisLogger.info("Dropped the unique index {} from the table of {}, because the data class no longer declares it", index, config.name());
            } catch (SQLException e) {
                AtlantisLogger.error("Failed to drop the unique index {} from the table of {}: {}", index, config.name(), e.getMessage());
                if (config.isPlayerData() && uniqueIndexes.get(index).contains("name")) {
                    AtlantisLogger.error(
                            "Until this index is gone, a player who takes the old name of another player cannot save {}. Give the database user the ALTER right and start the server again, or run: {}",
                            config.name(), this.queries.dropIndex(index)
                    );
                }
            }
        }

        var existing = new HashSet<String>();
        var nullable = new HashSet<String>(relaxed);
        for (var column : columns) {
            existing.add(column.name());
            if (column.nullable()) {
                nullable.add(column.name());
            }
        }

        for (var element : this.schema.elements) {
            if (!existing.contains(element.name)) {
                nullable.add(element.name);
            }
        }

        this.nullableColumns = Set.copyOf(nullable);

        for (var element : this.schema.elements) {
            if (!existing.contains(element.name)) {
                try (var stmt = this.createStatement(connection)) {
                    stmt.execute(this.queries.addColumn(element));
                    if (Queries.needsFill(element)) {
                        toFill.put(element.name, element.type);
                    }

                    AtlantisLogger.info("Added column {} to the table of {}", element.name, config.name());
                } catch (SQLException e) {
                    AtlantisLogger.error("Failed to add column {} to the table of {}: {}", element.name, config.name(), e.getMessage());
                    throw e;
                }
            }

            if (toFill.containsKey(element.name)) {
                this.fillColumn(config, connection, element, toFill.get(element.name));
            }
        }
    }

    /**
     * Adds a plain index on the name of player data, which the lookup by name uses. The name is not unique, because a
     * player can take the old name of another player. A name with a type that cannot have such an index is left as it is.
     * A failure is logged, and the lookup works without the index.
     *
     * @param config the config that uses this storage
     * @param connection the connection to use
     * @param columns the columns that the table had before this start
     * @param <T> the configuration type
     * @throws SQLException if the indexes cannot be read
     */
    private <T extends Configuration> void addNameIndex(Config<T> config, Connection connection, List<Column> columns) throws SQLException {
        var name = this.schema.element("name");
        if (name == null || name.primaryKey) {
            return;
        }

        var type = columns.stream().filter(column -> column.name().equals("name")).map(Column::type).findFirst().orElse(name.type);
        if (!Queries.canHaveIndex(type)) {
            AtlantisLogger.debug("The name column of the table of {} has the type {} and cannot have an index, so a lookup by name reads the whole table. Use a VARCHAR type to change this", config.name(), type);
            return;
        }

        try (var stmt = this.prepareStatement(connection, Queries.SELECT_PLAIN_NAME_INDEX, List.of(this.queries.database, this.queries.table))) {
            try (var rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }

        try (var stmt = this.createStatement(connection)) {
            stmt.execute(this.queries.addNameIndex);
            AtlantisLogger.info("Added an index on name to the table of {}", config.name());
        } catch (SQLException e) {
            if (e.getErrorCode() != DUPLICATE_INDEX) {
                AtlantisLogger.warn("Failed to add an index on name to the table of {}, so a lookup by name reads the whole table: {}", config.name(), e.getMessage());
            }
        }
    }

    /**
     * Sets a new column to the default value of its field in the rows that hold {@code NULL}, then removes the mark of
     * the column. The value also becomes the default of the column, so that a row that an older version of the class
     * inserts without the column gets it. A database that does not support such a default, such as MySQL before 8.0.13,
     * keeps the column without one.
     *
     * @param config the config that uses this storage
     * @param connection the connection to use
     * @param element the column
     * @param type the type that the column has in the table, which stays
     * @param <T> the configuration type
     * @throws SQLException if the column cannot be changed. The registration fails then, so that no write stores a
     *     {@code NULL} that a later fill would replace.
     */
    private <T extends Configuration> void fillColumn(Config<T> config, Connection connection, Schema.Element element, String type) throws SQLException {
        try {
            var value = Queries.encode(element, config, config.get());
            if (value != null) {
                try (var stmt = this.prepareStatement(connection, this.queries.fillColumn(element), List.of(value))) {
                    stmt.executeUpdate();
                }

                try (var stmt = this.createStatement(connection)) {
                    stmt.execute(this.queries.finishColumn(element, type, value));
                    return;
                } catch (SQLException e) {
                    AtlantisLogger.debug("The database keeps column {} of the table of {} without a default value: {}", element.name, config.name(), e.getMessage());
                }
            }

            try (var stmt = this.createStatement(connection)) {
                stmt.execute(this.queries.relaxColumn(new Column(element.name, true, type, false, false)));
            }
        } catch (SQLException e) {
            AtlantisLogger.error("Failed to fill column {} of the table of {} with its default value: {}", element.name, config.name(), e.getMessage());
            throw e;
        }
    }

    /**
     * Releases the connection pool. The pool closes when no other storage with the same connection settings uses
     * it.
     *
     * @param config the config that uses this storage
     * @param <T> the configuration type
     */
    @Override
    public <T extends Configuration> void destruct(Config<T> config) {
        if (this.hikari != null) {
            DatabasePools.release(this.hikari);
            this.hikari = null;
        }
    }

    /**
     * Writes every data instance in memory with {@link #writeSpecific}.
     *
     * @param config the config to write
     * @param <T> the configuration type
     * @return a future of {@code true} after every write is successful, or of {@code false} if a write failed, the
     *     server is not alive or the config is not data
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> write(Config<T> config) {
        var result = new CompletableFuture<Boolean>();
        if (!this.isServerAlive()) {
            result.complete(false);
            return result;
        }

        if (config.container().isData()) {
            var writes = new ArrayList<CompletableFuture<Boolean>>();
            for (var out : config.uuidDataMap().values()) {
                if (out != null) {
                    writes.add(this.writeSpecific(config, out));
                }
            }

            CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new))
                    .whenComplete((done, err) -> result.complete(writes.stream().allMatch(write -> Boolean.TRUE.equals(write.getNow(false)))));
        } else {
            result.complete(false);
        }

        return result;
    }

    /**
     * Updates the row with the UUID of the data instance, or inserts a row if there is none. It never changes the row of
     * another UUID: if another row already has the value of a unique column, the write fails. The values are created on
     * the calling thread, and the queries run on {@link Atlantis#THREAD_POOL}. Writes and deletes of the same row run
     * one at a time, and a write of an older snapshot than the last write or delete of the row is skipped.
     * <p>
     * A row that failed to decode is not written until it reads again. If this server did not read the row, or if the query
     * of the last read of it failed, the write only inserts a new row, because the instance can be new data that code made
     * in place of the stored data. If there is a row, the write fails, and the log names the data once. Delete the row
     * first to replace it. See {@link RowStates}.
     *
     * @param config the config of the data
     * @param data the data instance to write
     * @param <T> the configuration type
     * @return a future of {@code true} if the row was written or the write was skipped as old
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
        var result = new CompletableFuture<Boolean>();
        if (!this.isServerAlive()) {
            result.complete(false);
            return result;
        }

        var uuid = data.uuid();
        this.rows.beginChange(uuid);
        this.startWrite(config, data, result);
        return result.whenComplete((written, err) -> this.rows.endChange(uuid));
    }

    /**
     * Takes the snapshot of a write and starts it, unless the row is broken.
     *
     * @param config the config of the data
     * @param data the data instance
     * @param result completes with the result of the write
     * @param <T> the configuration type
     */
    private <T extends Configuration> void startWrite(Config<T> config, T data, CompletableFuture<Boolean> result) {
        if (this.rows.of(data.uuid()) == RowStates.State.BROKEN) {
            AtlantisLogger.warn("Did not save {} to row {}, because the row failed to read. Fix the row and read it again, or delete it", config.name(), data.uuid());
            result.complete(false);
            return;
        }

        var insertOnly = !this.rows.canWrite(data.uuid(), data);
        var ticket = StorageTasks.Sequencer.ticket();
        var values = StorageTasks.snapshot(() -> this.queries.values(config, data, this.schema, this.nullableColumns), "an instance of " + config.name());
        if (values == null) {
            result.complete(false);
            return;
        }

        this.submitWrite(config, data, values, ticket, result, insertOnly, true);
    }

    /**
     * Writes the row on {@link Atlantis#THREAD_POOL} and completes the future with the result.
     *
     * @param config the config of the data
     * @param data the data instance
     * @param values the values of {@link Queries#insertElement}
     * @param ticket the ticket of the snapshot
     * @param result completes with the result of the write
     * @param insertOnly refuses to change a row that exists, because the data is not known to continue it, unless
     *     {@link RowStates#canReplace} allows it
     * @param retry writes once more if another row has the value of a unique column while deletes run, because the row
     *     can be one that a delete is about to remove
     * @param <T> the configuration type
     */
    private <T extends Configuration> void submitWrite(Config<T> config, T data, List<@Nullable String> values, long ticket, CompletableFuture<Boolean> result, boolean insertOnly, boolean retry) {
        var uuid = data.uuid();
        var key = Database.rowKey(config, uuid);
        Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, false, "save an instance of " + config.name(), () -> {
            var lock = this.sequencer.lockOf(key);
            lock.lock();
            try (var connection = this.connection()) {
                if (this.sequencer.isStale(key, ticket)) {
                    AtlantisLogger.debug("Skipped an old snapshot of {} for row {}, a newer one or a delete came first", config.name(), uuid);
                    result.complete(true);
                    return;
                }

                if (!insertOnly || this.rows.canReplace(uuid, data, () -> config.uuidDataMap().get(uuid) == data)) {
                    this.writeRow(connection, uuid, values);
                } else if (!this.insertRow(connection, uuid, values)) {
                    var first = this.rows.refuse(uuid, data);
                    if (this.coversStoredData(uuid)) {
                        this.recordCovered(config, uuid);
                    }

                    StorageTasks.logRefused(config, uuid, "row " + this.schema.table() + "/" + uuid, first);
                    result.complete(false);
                    return;
                }

                this.rows.stored(uuid, data, () -> config.uuidDataMap().get(uuid) == data);
                config.clearReadFailure(this.schema.table() + "/" + uuid);
                this.sequencer.record(key, ticket);
                result.complete(true);
            } catch (SQLException | IllegalArgumentException e) {
                var running = List.copyOf(this.deletes);
                if (retry && Database.isDuplicateKey(e) && !running.isEmpty()) {
                    CompletableFuture.allOf(running.toArray(CompletableFuture[]::new))
                            .whenComplete((done, err) -> this.submitWrite(config, data, values, ticket, result, insertOnly, false));
                    return;
                }

                AtlantisLogger.error("Did not save {} to row {}: {}", config.name(), uuid, e.getMessage());
                result.complete(false);
            } finally {
                lock.unlock();
            }
        }));
    }

    /**
     * Updates the row with the UUID, or inserts it if there is none. The insert can fail because the row exists after
     * all: another server added it, or the connection counts only changed rows ({@code useAffectedRows}). Then it
     * updates the row again.
     *
     * @param connection the connection to use
     * @param uuid the UUID of the row
     * @param values the values of {@link Queries#insertElement}
     * @throws SQLException if a query fails, or if another row has the value of a unique column
     */
    private void writeRow(Connection connection, UUID uuid, List<@Nullable String> values) throws SQLException {
        var update = Queries.updateValues(this.schema, values, uuid);
        if (this.executeUpdate(connection, this.queries.updateElement, update) > 0) {
            return;
        }

        if (!this.insertRow(connection, uuid, values)) {
            this.executeUpdate(connection, this.queries.updateElement, update);
        }
    }

    /**
     * Inserts the row.
     *
     * @param connection the connection to use
     * @param uuid the UUID of the row
     * @param values the values of {@link Queries#insertElement}
     * @return {@code false} if the table has a row with the UUID already, which stays as it is
     * @throws SQLException if a query fails, or if another row has the value of a unique column
     */
    private boolean insertRow(Connection connection, UUID uuid, List<@Nullable String> values) throws SQLException {
        try {
            this.executeUpdate(connection, this.queries.insertElement, values);
            return true;
        } catch (SQLException e) {
            if (Database.isDuplicateKey(e) && this.hasRow(connection, uuid)) {
                return false;
            }

            throw e;
        }
    }

    /**
     * Runs a statement that changes rows.
     *
     * @param connection the connection to use
     * @param sql the statement
     * @param values the values of the parameters
     * @return the number of rows
     * @throws SQLException if the statement fails
     */
    private int executeUpdate(Connection connection, String sql, List<@Nullable String> values) throws SQLException {
        try (var stmt = this.prepareStatement(connection, sql, values)) {
            return stmt.executeUpdate();
        }
    }

    /**
     * Checks if the table has a row with the UUID.
     *
     * @param connection the connection to use
     * @param uuid the UUID
     * @return {@code true} if there is a row
     * @throws SQLException if the query fails
     */
    private boolean hasRow(Connection connection, UUID uuid) throws SQLException {
        try (var stmt = this.prepareStatement(connection, this.queries.selectElementUUID, List.of(uuid.toString()))) {
            try (var rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * Checks if a statement failed because another row has the value of a unique column.
     *
     * @param error the error of the statement
     * @return {@code true} for the MySQL error 1062
     */
    private static boolean isDuplicateKey(Exception error) {
        return error instanceof SQLException sql && sql.getErrorCode() == DUPLICATE_KEY;
    }

    /**
     * Gets the key of a row for the write order.
     *
     * @param config the config of the data
     * @param uuid the UUID of the row
     * @return the key
     */
    private static String rowKey(Config<?> config, UUID uuid) {
        return config.name() + "/" + uuid;
    }

    /**
     * Reads all rows again and replaces the instances in memory, after the query was successful. If the query fails, the
     * memory and the {@link RowStates} stay as they are, so everything saves as before.
     * <p>
     * An instance stays in memory if its player is online, if a save of it waits or runs, if code put it during the read,
     * or if this server wrote its row during the read. Its next save writes the row. New data that hides a stored row does
     * not stay (see {@link RowStates#outcome}). Player data that left the memory during the read, for example at a logout,
     * is not loaded; the next read of the player gives it. Reads of one table run one after the other.
     *
     * @param config the config to read
     * @param skipNulls ignored
     * @param <T> the configuration type
     * @return a future of {@code true} if the read was successful, or of {@code false} if the config is not data
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> read(Config<T> config, boolean skipNulls) {
        if (!config.container().isData()) {
            return CompletableFuture.completedFuture(false);
        }
        return this.readAll(config, true);
    }

    /**
     * Reads every row of the table and puts the instances of the rows that have none in memory. The query runs on
     * {@link Atlantis#THREAD_POOL}. A row with a column that fails to decode stays out of memory, is recorded in
     * {@link Config#readFailures()}, and is not written until it reads again, unless an instance that continues its data
     * is in memory. A query that fails is recorded with the name of the table.
     *
     * @param config the config to read
     * @param dir ignored
     * @param names ignored
     * @param <T> the configuration type
     * @return a future of {@code true} if the query was successful and every row decoded
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> readAll(Config<T> config, File dir, Set<String> names) {
        return this.readAll(config, false);
    }

    /**
     * Starts a read of every row, after the full reads that already wait or run.
     *
     * @param config the config to read
     * @param replaces replaces the instances in memory
     * @param <T> the configuration type
     * @return a future of {@code true} if the query was successful and every row decoded
     */
    private <T extends Configuration> CompletableFuture<Boolean> readAll(Config<T> config, boolean replaces) {
        if (!this.isServerAlive()) {
            return CompletableFuture.completedFuture(false);
        }
        return this.fullReads.start(config, replaces, this.mergeTimeout(), new TableSource<>(config));
    }

    /**
     * @return how long a merge waits for the server thread, in milliseconds
     */
    long mergeTimeout() {
        return StorageTasks.MERGE_TIMEOUT_MILLIS;
    }

    /**
     * Returns {@code false}, because other servers can share the table, and a write after a read would put this
     * server's copy over rows that did not change. The table gets new columns when it opens, and each row gets the
     * values of new fields at its next save.
     *
     * @return {@code false}
     */
    @Override
    public boolean writeAfterRead() {
        return false;
    }

    /**
     * Reads the row with the given UUID and puts the decoded instance in memory. This runs on
     * {@link Atlantis#THREAD_POOL}. A row that fails to decode stays as it is, is recorded in
     * {@link Config#readFailures()}, and is not written until it reads again or a person deletes it. A query that fails
     * is recorded too, so that no write replaces the row that it did not read (see {@link #writeSpecific}). The query waits
     * for a write of the row that runs, so that it never takes a row that this server just inserted for the row of another
     * server.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a future of the instance, or of {@code null} if there is none. It completes with a
     *     {@link ReadFailureException} if the row fails to decode, and with the {@link SQLException} if the query
     *     fails.
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> readFromUUID(Config<T> config, UUID uuid) {
        var result = new CompletableFuture<T>();
        if (!this.isServerAlive()) {
            result.complete(null);
            return result;
        }

        Atlantis.THREAD_POOL.submit(StorageTasks.guardedRead(result, "read an instance of " + config.name(), () -> {
            try {
                var data = this.readRow(config, uuid);
                this.completeRead(config, data, "UUID " + uuid, result);
            } catch (ReadFailureException e) {
                this.markUnread(config, uuid, e);
                result.completeExceptionally(e);
            } catch (SQLException | RuntimeException e) {
                AtlantisLogger.error("SQL error in readFromUUID on {}: {}", config.name(), e.getMessage());
                this.markUnread(config, uuid, e);
                result.completeExceptionally(e);
            }
        }));

        return result;
    }

    /**
     * Reads the row with the UUID, under the lock of the row, and records if there is none.
     *
     * @param config the config of the data
     * @param uuid the UUID of the row
     * @param <T> the configuration type
     * @return the instance, or {@code null} if there is no row
     * @throws SQLException if the query fails
     * @throws ReadFailureException if the row fails to decode
     */
    private <T extends Configuration> @Nullable T readRow(Config<T> config, UUID uuid) throws SQLException {
        var lock = this.sequencer.lockOf(Database.rowKey(config, uuid));
        lock.lock();
        try (var connection = this.connection();
             var stmt = this.prepareStatement(connection, this.queries.selectElementUUID, List.of(uuid.toString()))
        ) {
            var data = this.readOne(config, stmt);
            if (data == null) {
                this.markKnown(config, uuid);
            }

            return data;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Records that the query of a read of a row failed, unless an instance is in memory.
     *
     * @param config the config of the data
     * @param uuid the UUID of the row
     * @param error the error of the query
     * @param <T> the configuration type
     */
    private <T extends Configuration> void markUnread(Config<T> config, UUID uuid, Throwable error) {
        if (this.rows.unread(uuid, () -> config.uuidDataMap().containsKey(uuid))) {
            config.recordReadFailure(this.schema.table() + "/" + uuid, StorageTasks.messageOf(error));
        }
    }

    /**
     * Records that the content of a row is known, and removes its recorded failure.
     *
     * @param config the config of the data
     * @param uuid the UUID of the row
     * @param <T> the configuration type
     */
    private <T extends Configuration> void markKnown(Config<T> config, UUID uuid) {
        this.rows.known(uuid);
        config.clearReadFailure(this.schema.table() + "/" + uuid);
    }

    /**
     * Puts the instance of a row in memory with {@link StorageTasks#putRead}, and records if other data hides the row.
     *
     * @param config the config of the data
     * @param data the instance of the row
     * @param <T> the configuration type
     * @return the instance in memory
     */
    private <T extends Configuration> T putRow(Config<T> config, T data) {
        var uuid = data.uuid();
        var loaded = StorageTasks.putRead(config, this.rows, data, () -> config.clearReadFailure(this.schema.table() + "/" + uuid));
        if (this.coversStoredData(uuid)) {
            this.recordCovered(config, uuid);
        }

        return loaded;
    }

    /**
     * Records that a stored row is refused because code made other data in its place, so that
     * {@link Config#readFailures()} names it.
     *
     * @param config the config of the data
     * @param uuid the UUID of the row
     * @param <T> the configuration type
     */
    private <T extends Configuration> void recordCovered(Config<T> config, UUID uuid) {
        config.recordReadFailure(this.schema.table() + "/" + uuid, "new data was made without a read of the row, and the row is kept");
    }

    /**
     * Checks if code made the data in memory in place of a stored row that was not read. The data cannot be saved, so
     * a login drops it and reads the row.
     *
     * @param uuid the UUID of the instance
     * @return {@code true} if there is such a row
     */
    @Override
    public boolean coversStoredData(UUID uuid) {
        return this.rows.of(uuid) == RowStates.State.COVERED;
    }

    /**
     * @param uuid the UUID of the instance
     * @return {@code true} if nothing read the row of the instance, or if the read failed
     */
    @Override
    public boolean isUnread(UUID uuid) {
        return this.rows.of(uuid) == RowStates.State.UNREAD;
    }

    /**
     * Refuses new data in the place of data that was read.
     *
     * @param uuid the UUID of the instance
     * @param data the data that code puts
     * @return {@code false} if the instance in memory must stay
     */
    @Override
    public boolean admits(UUID uuid, Configuration data) {
        return this.rows.admits(uuid, data);
    }

    /**
     * Records the instance with {@link RowStates#enter}.
     *
     * @param uuid the UUID of the instance
     * @param data the instance
     */
    @Override
    public void onEnterMemory(UUID uuid, Configuration data) {
        this.rows.enter(uuid, data);
    }

    /**
     * Records the instance with {@link RowStates#leave}.
     *
     * @param uuid the UUID of the instance
     * @param data the instance
     */
    @Override
    public void onLeaveMemory(UUID uuid, Configuration data) {
        this.rows.leave(uuid, data);
    }

    /**
     * Forgets that the row is known, with {@link RowStates#forget}.
     *
     * @param uuid the UUID of the player
     */
    @Override
    public void forget(UUID uuid) {
        this.rows.forget(uuid);
    }

    /**
     * Reads the row with the given name and puts the decoded instance in memory. This runs on
     * {@link Atlantis#THREAD_POOL}. A row that fails to decode is kept and recorded, as {@link #readFromUUID} does.
     * <p>
     * Two rows of player data can have one name, because a player can take the old name of another player. Thus a player
     * name is looked up in {@link UUIDNameCache} first, and the row of that player is read. If the cache does not know the
     * name, the row with the lowest UUID is read. With several servers on one database, the cache of a server that the new
     * owner of a name never joined still names the old owner.
     *
     * @param config the config of the data
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a future of the instance, or of {@code null} if there is none. It completes with a
     *     {@link ReadFailureException} if the row fails to decode, and with the {@link SQLException} if the query
     *     fails.
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> readFromName(Config<T> config, String name) {
        var result = new CompletableFuture<T>();
        if (!this.isServerAlive()) {
            result.complete(null);
            return result;
        }

        var player = config.isPlayerData() ? UUIDNameCache.find(name) : null;
        if (player != null) {
            return this.readFromUUID(config, player);
        }

        var select = config.isPlayerData() ? this.queries.selectPlayerName : this.queries.selectElementName;
        Atlantis.THREAD_POOL.submit(StorageTasks.guardedRead(result, "read an instance of " + config.name(), () -> {
            try (var connection = this.connection()) {
                try (var stmt = this.prepareStatement(connection, select, List.of(name))) {
                    this.completeRead(config, this.readOne(config, stmt), "name " + name, result);
                }
            } catch (ReadFailureException e) {
                result.completeExceptionally(e);
            } catch (SQLException e) {
                AtlantisLogger.error("SQL error in readFromName on {}: {}", config.name(), e.getMessage());
                result.completeExceptionally(e);
            }
        }));

        return result;
    }

    /**
     * Runs the query of one row and decodes the row. A row that fails to decode is recorded.
     *
     * @param config the config of the data
     * @param stmt the query of the row
     * @param <T> the configuration type
     * @return the instance, or {@code null} if there is no row
     * @throws SQLException if the query fails
     * @throws ReadFailureException if the row fails to decode
     */
    private <T extends Configuration> @Nullable T readOne(Config<T> config, PreparedStatement stmt) throws SQLException {
        try (var rs = stmt.executeQuery()) {
            return rs.next() ? this.decodeRow(config, rs, row -> this.recordBroken(config, row)) : null;
        }
    }

    /**
     * Puts the instance of a row in memory and completes the read with the instance in memory. If the data in memory is new
     * data that code made without a read, the row replaces it.
     *
     * @param config the config of the data
     * @param data the instance of the row, or {@code null} if there is no row
     * @param key what identifies the row, for the log
     * @param result completes with the instance, or with {@code null} if there is no row
     * @param <T> the configuration type
     */
    private <T extends Configuration> void completeRead(Config<T> config, @Nullable T data, String key, CompletableFuture<T> result) {
        if (data == null) {
            AtlantisLogger.debug("Found no specific {} for {}", config.name(), key);
            result.complete(null);
            return;
        }

        result.complete(this.putRow(config, data));
        AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Successfully read specific {} for {}", config.name(), key);
    }

    /**
     * Creates an instance from the current row. SQL {@code NULL} sets {@code null} in a field with
     * {@code notNull = false}. In any other field, and in a primitive field, it keeps the default value: the row is older
     * than the column, because {@link Queries#values} never stores {@code NULL} for such a JSON field.
     * <p>
     * A column that fails to decode, also with an {@link Error}, or a constructor that fails, fails the whole row.
     *
     * @param config the config of the data
     * @param rs the result set, at the row to decode
     * @param onFailure receives the row if it fails, also before an error that the virtual machine cannot go on after
     * @param <T> the configuration type
     * @return the instance
     * @throws ReadFailureException if a column fails to decode, or the instance cannot be created
     */
    private <T extends Configuration> T decodeRow(Config<T> config, ResultSet rs, Consumer<FullRead.BrokenRow> onFailure) {
        T data;
        try {
            data = config.classes().getConfigurationClass().getConstructor().newInstance();
        } catch (Throwable e) {
            var cause = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            var failure = this.failRead(rs, "the zero-argument constructor", cause, onFailure);
            StorageTasks.rethrowFatal(cause);
            throw failure;
        }

        for (var element : this.schema.elements) {
            try {
                var raw = element.decoder.extract(rs, element.name);
                var field = element.field.field();
                if (rs.wasNull()) {
                    if (!element.notNull && !field.getType().isPrimitive()) {
                        field.set(data, null);
                    }
                } else {
                    field.set(data, element.decoder.decode(config, element.field, raw));
                }
            } catch (Throwable e) {
                var failure = this.failRead(rs, "column " + element.name, e, onFailure);
                StorageTasks.rethrowFatal(e);
                throw failure;
            }
        }

        return data;
    }

    /**
     * Describes a row that failed to decode.
     *
     * @param rs the result set, at the row
     * @param part what failed, such as a column
     * @param error the error of the decode
     * @param onFailure receives the row
     * @return the failure
     */
    private ReadFailureException failRead(ResultSet rs, String part, Throwable error, Consumer<FullRead.BrokenRow> onFailure) {
        String uuid;
        try {
            uuid = rs.getString("uuid");
        } catch (SQLException e) {
            uuid = null;
        }

        var row = new FullRead.BrokenRow(this.schema.table() + "/" + uuid, Database.parseUuid(uuid), part + ": " + StorageTasks.messageOf(error));
        onFailure.accept(row);
        return new ReadFailureException(row.path(), row.message());
    }

    /**
     * Logs and records a row that failed to decode, so that no write replaces it. If the instance in memory continues the
     * row, its next save replaces the row.
     *
     * @param config the config of the data
     * @param row the row
     */
    private void recordBroken(Config<?> config, FullRead.BrokenRow row) {
        var inUse = row.uuid() != null && !this.rows.broken(row.uuid(), () -> config.uuidDataMap().containsKey(row.uuid()));
        config.recordReadFailure(row.path(), row.message());
        Database.logBroken(config, row, inUse);
    }

    /**
     * Logs a row that failed to decode.
     *
     * @param config the config of the data
     * @param row the row
     * @param inUse {@code true} if the instance in memory continues the row, so that its next save replaces the row
     */
    private static void logBroken(Config<?> config, FullRead.BrokenRow row, boolean inUse) {
        if (inUse) {
            AtlantisLogger.error("Failed to read {} from row {}. Its data is in use, so the next save of it replaces the row. The error: {}", config.name(), row.path(), row.message());
            return;
        }

        AtlantisLogger.error("Failed to read {} from row {}. The row stays as it is, and is not saved over until it reads. The error: {}", config.name(), row.path(), row.message());
    }

    /**
     * Parses the UUID of a row.
     *
     * @param uuid the value of the {@code uuid} column
     * @return the UUID, or {@code null} if the value is not a UUID
     */
    private static @Nullable UUID parseUuid(@Nullable String uuid) {
        if (uuid == null) {
            return null;
        }

        try {
            return UUID.fromString(uuid);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Deletes the data instance with {@link #deleteFromUUID}.
     *
     * @param config the config of the data
     * @param data the data instance to delete, or {@code null}
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> delete(Config<T> config, T data) {
        if (data == null) {
            return CompletableFuture.completedFuture(null);
        }
        return this.deleteFromUUID(config, data.uuid());
    }

    /**
     * Deletes the row with the given UUID and removes the instance from memory. This runs on
     * {@link Atlantis#THREAD_POOL}.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a future of the instance removed from memory, or of {@code null} if there was none
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> deleteFromUUID(Config<T> config, UUID uuid) {
        var result = new CompletableFuture<T>();
        if (!this.isServerAlive()) {
            result.complete(null);
            return result;
        }

        this.deletes.add(result);
        this.rows.beginChange(uuid);
        var ended = result.whenComplete((removed, err) -> {
            this.deletes.remove(result);
            this.rows.endChange(uuid);
        });

        var key = Database.rowKey(config, uuid);
        Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, null, "delete an instance of " + config.name(), () -> {
            var lock = this.sequencer.lockOf(key);
            lock.lock();
            try (var connection = this.connection()) {
                try (var stmt = this.prepareStatement(connection, this.queries.deleteElementUUID, List.of(uuid.toString()))) {
                    stmt.execute();
                    this.sequencer.record(key, StorageTasks.Sequencer.ticket());
                    this.markKnown(config, uuid);
                    T removed = config.evict(uuid);
                    result.complete(removed);
                }
            } catch (SQLException e) {
                AtlantisLogger.error("SQL error in deleteFromUUID on {}: {}", config.name(), e.getMessage());
                result.complete(null);
            } finally {
                lock.unlock();
            }
        }));

        return ended;
    }

    /**
     * Deletes the named data instance with the given name with {@link #delete}. The instance must be in memory.
     *
     * @param config the config of the data
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> deleteFromName(Config<T> config, String name) {
        var data = config.get(name);
        if (data == null) {
            return CompletableFuture.completedFuture(null);
        }
        return this.delete(config, data);
    }

    /**
     * @return the connection pool, or {@code null} before {@link #init} and after {@link #destruct}
     */
    @Nullable HikariDataSource dataSource() {
        return this.hikari;
    }

    /**
     * Borrows a connection from the pool. Close it after use. Use it only after the storage initializes.
     */
    public Connection connection() throws SQLException {
        return this.hikari.getConnection();
    }

    /**
     * Creates a forward-only, read-only statement on the connection.
     *
     * @param connection the connection to use
     * @return the statement
     * @throws SQLException if the connection cannot create the statement
     */
    public Statement createStatement(Connection connection) throws SQLException {
        return connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
    }

    /**
     * Creates a forward-only, read-only prepared statement on the connection, and sets its parameters.
     *
     * @param connection the connection to use
     * @param sql the query, with a {@code ?} for each parameter
     * @param values the values of the parameters, in order
     * @return the statement
     * @throws SQLException if the connection cannot create the statement or a parameter cannot be set
     */
    public PreparedStatement prepareStatement(Connection connection, String sql, List<@Nullable String> values) throws SQLException {
        var statement = connection.prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
        try {
            Queries.bind(statement, values);
        } catch (SQLException e) {
            statement.close();
            throw e;
        }
        return statement;
    }

    /**
     * @return the queries of this storage, completed for its database and table, or {@code null} before
     *     {@link #init}
     */
    public @Nullable Queries queries() {
        return this.queries;
    }

    /**
     * Reads all rows of the table for a full read.
     *
     * @param <T> the configuration type
     */
    private final class TableSource<T extends Configuration> implements FullReads.Source<T> {

        private final Config<T> config;

        /**
         * Creates the source.
         *
         * @param config the config of the table
         */
        TableSource(Config<T> config) {
            this.config = config;
        }

        /**
         * Decodes each row.
         *
         * @param read receives the rows
         * @throws SQLException if the query fails
         */
        @Override
        public void collect(FullRead<T> read) throws SQLException {
            try (var connection = Database.this.connection();
                 var stmt = Database.this.prepareStatement(connection, Database.this.queries.selectAll, List.of());
                 var rs = stmt.executeQuery()
            ) {
                while (rs.next()) {
                    try {
                        read.add(Database.this.decodeRow(this.config, rs, read::add));
                    } catch (ReadFailureException e) {
                        AtlantisLogger.debug("Go on without the row {}", e.path());
                    }
                }
            }
        }

        /**
         * Records the failure with the name of the table.
         *
         * @param message the error
         */
        @Override
        public void fail(String message) {
            if (Database.this.schema != null) {
                this.config.recordReadFailure(Database.this.schema.table(), message);
            }
        }

        /**
         * Removes the recorded failures that ended, and records and logs the rows that are refused.
         *
         * @param merged what the read did
         * @return the number of rows that did not decode
         */
        @Override
        public int finish(FullRead.Result<T> merged) {
            for (var path : this.config.readFailures().keySet()) {
                var uuid = Database.parseUuid(path.substring(path.lastIndexOf('/') + 1));
                if (uuid == null || !Database.this.rows.isFailed(uuid)) {
                    this.config.clearReadFailure(path);
                }
            }

            for (var row : merged.broken()) {
                this.config.recordReadFailure(row.path(), row.message());
                Database.logBroken(this.config, row, row.uuid() != null && Database.this.rows.of(row.uuid()) == RowStates.State.KNOWN);
            }

            merged.covered().forEach(uuid -> Database.this.recordCovered(this.config, uuid));
            return merged.broken().size();
        }

        /**
         * Reads the row again with {@link Database#readFromUUID}.
         *
         * @param uuid the UUID of the row
         * @return a future of the instance, or of {@code null} if there is no row
         */
        @Override
        public CompletableFuture<T> readAgain(UUID uuid) {
            return Database.this.readFromUUID(this.config, uuid);
        }
    }

    /**
     * Describes a column that a table has, as {@code INFORMATION_SCHEMA.COLUMNS} tells it.
     *
     * @param name the column name, in lower case
     * @param nullable {@code true} if the column can hold {@code NULL}
     * @param type the full column type, such as {@code varchar(16)}
     * @param primaryKey {@code true} if the column is part of the primary key
     * @param hasDefault {@code true} if the column has a default or is auto-increment
     */
    public record Column(String name, boolean nullable, String type, boolean primaryKey, boolean hasDefault) {}

    /**
     * Describes the table of a data type: the table name and one {@link Element} per
     * {@link DatabaseSerializable} field.
     *
     * @param table the table name
     * @param type the data type
     * @param elements the columns of the table
     * @param autoIncrementElements the number of auto-increment columns
     */
    public record Schema(
            String table, 
            Class<?> type, 
            List<Element> elements, 
            int autoIncrementElements
    ) {

        /**
         * Creates the schema from the fields of the type and of its superclasses that have
         * {@link DatabaseSerializable}. The fields of a superclass come first. The table name gets the mod ID as a
         * prefix if the settings enable it. A {@code uniqueKey} on the name of {@link PlayerData} is ignored and
         * logged: a name can move to another player while the row of its old owner still holds it, and that player
         * could then not save.
         *
         * @param originalModId the ID of the mod that owns the config
         * @param table the table name without the prefix
         * @param type the data type
         * @return the schema
         */
        public static Schema of(String originalModId, String table, Class<?> type) {
            var autoIncrementElements = 0;
            var elements = Lists.<Element>newArrayList();
            var names = Sets.<String>newHashSet();

            for (var field : Schema.allFields(type)) {
                var annotation = field.getAnnotation(DatabaseSerializable.class);
                if (annotation != null && names.add(field.getName().toLowerCase())) {
                    field.setAccessible(true);
                    var element = Element.of(field, annotation);
                    if (PlayerData.class.isAssignableFrom(type) && element.name.equals("name") && element.uniqueKey && !element.primaryKey) {
                        AtlantisLogger.warn("Ignored uniqueKey on the name of the player data {}, because a player name can move to another player", type.getName());
                        element = element.withoutUniqueKey();
                    }

                    elements.add(element);

                    if (element.autoIncrement) {
                        autoIncrementElements++;
                    }
                }
            }

            return new Schema((Settings.get().isModIdPrefixOnTableNames() ? originalModId + "_" : "") + table, type, elements, autoIncrementElements);
        }

        /**
         * Gets the declared fields of the type and of its superclasses. The fields of a superclass come first.
         *
         * @param type the type
         * @return the fields
         */
        static List<Field> allFields(Class<?> type) {
            var hierarchy = new ArrayList<Class<?>>();
            for (var current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                hierarchy.add(0, current);
            }

            var fields = new ArrayList<Field>();
            for (var clazz : hierarchy) {
                fields.addAll(List.of(clazz.getDeclaredFields()));
            }

            return fields;
        }

        /**
         * Finds the column of the schema with the name.
         *
         * @param name the column name, in lower case
         * @return the column, or {@code null} if the schema has none with the name
         */
        public @Nullable Element element(String name) {
            for (var element : this.elements) {
                if (element.name.equals(name)) {
                    return element;
                }
            }
            return null;
        }

        /**
         * Finds a field of the type or of its superclasses by name.
         *
         * @param type the type
         * @param name the field name
         * @return the field, or {@code null} if there is none
         */
        static @Nullable Field findField(Class<?> type, String name) {
            for (var current = type; current != null; current = current.getSuperclass()) {
                try {
                    return current.getDeclaredField(name);
                } catch (NoSuchFieldException ignored) {
                }
            }
            return null;
        }

        /**
         * Describes one column of a {@link Schema}.
         *
         * @param field the field of the data type
         * @param name the column name, in lower case
         * @param type the SQL type, in upper case
         * @param encoder converts the field value to its SQL value
         * @param decoder converts the SQL value to the field value
         * @param primaryKey {@code true} if the column is the primary key
         * @param autoIncrement {@code true} if the database sets the value
         * @param uniqueKey {@code true} if the column is unique or the primary key
         * @param notNull {@code true} if the column cannot be {@code NULL}
         */
        public record Element(
                FieldHolder field,
                String name,
                String type,
                DatabaseEncoders.Encoder<?> encoder,
                DatabaseEncoders.Decoder<?> decoder,
                boolean primaryKey,
                boolean autoIncrement,
                boolean uniqueKey,
                boolean notNull
        ) {

            /**
             * Creates the column from the field and its annotation.
             *
             * @param field the field of the data type
             * @param annotation the annotation of the field
             * @return the column
             * @throws NullPointerException if the annotation names an encoder that does not exist
             */
            public static Element of(Field field, DatabaseSerializable annotation) {
                return new Element(
                        FieldHolder.of(field),
                        field.getName().toLowerCase(),
                        annotation.type().toUpperCase(),
                        Objects.requireNonNull(DatabaseEncoders.getEncoder(annotation.encoder()), "Invalid encoder " + annotation.encoder()),
                        Objects.requireNonNull(DatabaseEncoders.getDecoder(annotation.encoder()), "Invalid decoder " + annotation.encoder()),
                        annotation.primaryKey(),
                        annotation.autoIncrement(),
                        annotation.primaryKey() || annotation.uniqueKey(),
                        annotation.notNull()
                );
            }

            /**
             * @return a copy of this column that is not unique
             */
            Element withoutUniqueKey() {
                return new Element(this.field, this.name, this.type, this.encoder, this.decoder, this.primaryKey, this.autoIncrement, false, this.notNull);
            }
        }
    }

    /**
     * Holds the SQL queries of a {@link Database}, completed for one database and table. The database, table and
     * column names are quoted with backticks. Values are not part of the queries: each {@code ?} is a parameter that
     * {@link #bind} sets.
     */
    public static final class Queries {

        /**
         * The comment of a new column whose existing rows do not have the default value of the field yet.
         */
        static final String FILL_COMMENT = "atlantis:fill";

        static final String SELECT_PLAIN_NAME_INDEX = "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND NON_UNIQUE = 1 AND SEQ_IN_INDEX = 1 AND LOWER(COLUMN_NAME) = 'name'";

        static final String SELECT_COLUMN_DETAILS = "SELECT COLUMN_NAME, IS_NULLABLE, COLUMN_TYPE, COLUMN_KEY, (COLUMN_DEFAULT IS NOT NULL OR EXTRA LIKE '%auto_increment%'), COLUMN_COMMENT FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?";
        static final String SELECT_UNIQUE_INDEXES = "SELECT INDEX_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND NON_UNIQUE = 0 AND INDEX_NAME <> 'PRIMARY' ORDER BY INDEX_NAME, SEQ_IN_INDEX";
        static final String SELECT_UNIQUE_UUID_INDEX = "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND NON_UNIQUE = 0 GROUP BY INDEX_NAME HAVING COUNT(*) = 1 AND LOWER(MAX(COLUMN_NAME)) = 'uuid'";

        public final String database;
        public final String table;
        public final String createDatabase;
        public final String createTable;
        public final String insertElement;
        public final String updateElement;
        public final String selectElementUUID;
        public final String deleteElementUUID;
        public final String selectElementName;
        public final String selectAll;
        public final String selectDuplicateUuid;
        final String addNameIndex;
        final String selectPlayerName;

        /**
         * Completes every query for the database and the schema.
         *
         * @param database the database name
         * @param schema the schema of the table
         */
        private Queries(String database, Schema schema) {
            this.database = database;
            this.table = schema.table;
            var table = this.qualifiedTable();
            var create = new ArrayList<String>();
            var names = new ArrayList<String>();
            var parameters = new ArrayList<String>();
            var updates = new ArrayList<String>();

            for (var element : schema.elements) {
                var column = new StringBuilder(Queries.quote(element.name)).append(" ").append(element.type);
                if (element.notNull) {
                    column.append(" ").append(Keywords.NOT_NULL);
                }

                if (element.autoIncrement) {
                    column.append(" ").append(Keywords.AUTO_INCREMENT);
                }

                if (element.primaryKey) {
                    column.append(" ").append(Keywords.PRIMARY_KEY);
                } else if (element.uniqueKey) {
                    column.append(" ").append(Keywords.UNIQUE_KEY);
                }

                create.add(column.toString());

                if (!element.autoIncrement) {
                    var name = Queries.quote(element.name);
                    names.add(name);
                    parameters.add("?");

                    if (!element.name.equals("uuid")) {
                        updates.add(name + " = ?");
                    }
                }
            }

            if (updates.isEmpty()) {
                updates.add(Queries.quote("uuid") + " = " + Queries.quote("uuid"));
            }

            this.createDatabase = "CREATE DATABASE IF NOT EXISTS " + Queries.quote(database);
            this.createTable = "CREATE TABLE IF NOT EXISTS " + table + " (" + String.join(", ", create) + ")";
            this.insertElement = "INSERT INTO " + table + " (" + String.join(", ", names) + ") VALUES (" + String.join(", ", parameters) + ")";
            this.updateElement = "UPDATE " + table + " SET " + String.join(", ", updates) + " WHERE " + Queries.quote("uuid") + " = ?";
            this.selectElementUUID = "SELECT * FROM " + table + " WHERE " + Queries.quote("uuid") + " = ?";
            this.deleteElementUUID = "DELETE FROM " + table + " WHERE " + Queries.quote("uuid") + " = ?";
            this.selectElementName = "SELECT * FROM " + table + " WHERE " + Queries.quote("name") + " = ?";
            this.selectAll = "SELECT * FROM " + table;
            this.selectDuplicateUuid = "SELECT " + Queries.quote("uuid") + " FROM " + table + " GROUP BY " + Queries.quote("uuid") + " HAVING COUNT(*) > 1 LIMIT 1";
            this.addNameIndex = "ALTER TABLE " + table + " ADD INDEX " + Queries.quote("atlantis_name") + " (" + Queries.quote("name") + ")";
            this.selectPlayerName = this.selectElementName + " ORDER BY " + Queries.quote("uuid") + " LIMIT 1";
        }

        /**
         * Checks if a column can have a plain index on its whole value.
         *
         * @param type the SQL type
         * @return {@code false} for JSON, text and binary types without a fixed maximum length
         */
        static boolean canHaveIndex(String type) {
            var upper = type.toUpperCase(Locale.ROOT);
            return !upper.contains("JSON") && !upper.contains("TEXT") && !upper.contains("BLOB");
        }

        /**
         * Creates the statement that adds a unique index on the {@code uuid} column. Text and blob columns get an index
         * on their first 36 characters, which hold the whole UUID.
         *
         * @param schema the schema of the table
         * @return the statement
         */
        public String addUniqueUuid(Schema schema) {
            var column = Queries.quote("uuid");
            for (var element : schema.elements) {
                if (element.name.equals("uuid") && (element.type.contains("TEXT") || element.type.contains("BLOB"))) {
                    column = column + "(36)";
                }
            }
            return "ALTER TABLE " + this.qualifiedTable() + " ADD UNIQUE (" + column + ")";
        }

        /**
         * Finds the columns that must be able to hold {@code NULL}: columns whose field has {@code notNull = false},
         * and columns that no field uses and that have no default. Columns that already hold {@code NULL} and columns
         * of the primary key are left out.
         *
         * @param schema the schema of the data class
         * @param columns the columns that the table has
         * @return the columns to change
         */
        public static List<Column> columnsToRelax(Schema schema, List<Column> columns) {
            var relax = new ArrayList<Column>();
            for (var column : columns) {
                if (column.nullable() || column.primaryKey()) {
                    continue;
                }

                var element = schema.element(column.name());
                if (element != null ? !element.notNull && !element.primaryKey : !column.hasDefault()) {
                    relax.add(column);
                }
            }
            return relax;
        }

        /**
         * Creates the statement that lets the column hold {@code NULL}. The column keeps its type.
         *
         * @param column the column
         * @return the statement
         */
        public String relaxColumn(Column column) {
            return "ALTER TABLE " + this.qualifiedTable() + " MODIFY COLUMN " + Queries.quote(column.name()) + " " + column.type() + " NULL";
        }

        /**
         * Finds the unique indexes that the data class no longer declares: indexes on one column whose field has no
         * {@code uniqueKey}, or which no field uses. The index on {@code uuid} stays, because each instance has one row.
         * Indexes on more than one column stay, because Atlantis does not make them.
         *
         * @param schema the schema of the data class
         * @param indexes the columns of each unique index of the table, except the primary key, in lower case
         * @return the names of the indexes to drop
         */
        public static List<String> uniqueIndexesToDrop(Schema schema, Map<String, List<String>> indexes) {
            var drop = new ArrayList<String>();
            indexes.forEach((index, columns) -> {
                if (columns.size() != 1 || columns.getFirst().equals("uuid")) {
                    return;
                }

                var element = schema.element(columns.getFirst());
                if (element == null || !element.uniqueKey) {
                    drop.add(index);
                }
            });
            return drop;
        }

        /**
         * Creates the statement that drops the index.
         *
         * @param index the name of the index
         * @return the statement
         */
        public String dropIndex(String index) {
            return "ALTER TABLE " + this.qualifiedTable() + " DROP INDEX " + Queries.quote(index);
        }

        /**
         * Creates the queries for a table.
         *
         * @param database the database name
         * @param schema the schema of the table
         * @return the completed queries
         */
        public static Queries of(String database, Schema schema) {
            return new Queries(database, schema);
        }

        /**
         * @return the database and the table name, each quoted with backticks
         */
        private String qualifiedTable() {
            return Queries.quote(this.database) + "." + Queries.quote(this.table);
        }

        /**
         * Creates the statement that adds the column to the table. The column can hold {@code NULL}, so that the rows
         * that exist get a value, and it is not a primary key. A column that {@link #needsFill} gets the comment
         * {@link #FILL_COMMENT}.
         *
         * @param element the column to add
         * @return the statement
         */
        public String addColumn(Schema.Element element) {
            var column = new StringBuilder("ALTER TABLE ").append(this.qualifiedTable()).append(" ADD COLUMN ")
                    .append(Queries.quote(element.name)).append(" ").append(element.type);
            if (element.uniqueKey && !element.primaryKey) {
                column.append(" ").append(Keywords.UNIQUE_KEY);
            }

            if (Queries.needsFill(element)) {
                column.append(" COMMENT '").append(FILL_COMMENT).append("'");
            }

            return column.toString();
        }

        /**
         * Checks if the rows that exist need the default value of the field when the column is added. A field with
         * {@code notNull = false} reads {@code NULL} as {@code null}, so the default must be stored. Rows cannot share
         * a default value in a column with a unique key.
         *
         * @param element the new column
         * @return {@code true} if the column must be filled
         */
        static boolean needsFill(Schema.Element element) {
            return !element.notNull && !element.uniqueKey && !element.autoIncrement && !element.field.field().getType().isPrimitive();
        }

        /**
         * Creates the statement that sets the column in each row that holds {@code NULL}. Its parameter is the value.
         *
         * @param element the column
         * @return the statement
         */
        String fillColumn(Schema.Element element) {
            var name = Queries.quote(element.name);
            return "UPDATE " + this.qualifiedTable() + " SET " + name + " = ? WHERE " + name + " IS NULL";
        }

        /**
         * Creates the statement that removes the comment {@link #FILL_COMMENT} of the column and gives the column a
         * default value. A definition cannot have parameters, so the value is written as hexadecimal digits.
         *
         * @param element the column
         * @param type the type that the column has in the table
         * @param value the encoded default value of the field
         * @return the statement
         */
        String finishColumn(Schema.Element element, String type, String value) {
            var digits = HexFormat.of().formatHex(value.getBytes(StandardCharsets.UTF_8));
            return "ALTER TABLE " + this.qualifiedTable() + " MODIFY COLUMN " + Queries.quote(element.name) + " " + type + " NULL DEFAULT (_utf8mb4 X'" + digits + "')";
        }

        /**
         * Gets the values for the parameters of {@link #updateElement} from the values of {@link #insertElement}.
         *
         * @param schema the schema of the table
         * @param values the values of the insert, in column order
         * @param uuid the UUID of the row
         * @return the values of every column except the UUID, then the UUID
         */
        static List<@Nullable String> updateValues(Schema schema, List<@Nullable String> values, UUID uuid) {
            var update = new ArrayList<@Nullable String>();
            var index = 0;
            for (var element : schema.elements) {
                if (element.autoIncrement) {
                    continue;
                }

                if (!element.name.equals("uuid")) {
                    update.add(values.get(index));
                }

                index++;
            }

            update.add(uuid.toString());
            return update;
        }

        /**
         * Checks if a column can hold the text {@code null}.
         *
         * @param type the SQL type, in upper case
         * @return {@code true} for JSON, text and binary types
         */
        private static boolean holdsText(String type) {
            return type.contains("JSON") || type.contains("TEXT") || type.contains("CHAR") || type.contains("BLOB");
        }

        /**
         * Quotes a database, table or column name with backticks, so that names with special characters or names
         * that are keywords are valid.
         *
         * @param identifier the name to quote
         * @return the quoted name
         */
        public static String quote(String identifier) {
            return "`" + identifier.replace("`", "``") + "`";
        }

        /**
         * Encodes the field values of the data for the parameters of {@link #insertElement}, in order, with the
         * nullability that the schema declares. See {@link #values(Config, Object, Schema, Set)}.
         *
         * @param config the config of the data
         * @param data the data instance
         * @param schema the schema of the table
         * @param <T> the configuration type
         * @return the encoded values
         * @throws IllegalStateException if a field cannot be read
         * @throws IllegalArgumentException if a field is {@code null}, its column cannot hold {@code NULL} and its
         *     encoder is not the JSON encoder
         */
        public <T extends Configuration> List<@Nullable String> values(Config<T> config, Object data, Schema schema) {
            return this.values(config, data, schema, null);
        }

        /**
         * Encodes the field values of the data for the parameters of {@link #insertElement}, in order.
         * Auto-increment columns are skipped. A {@code null} field with the JSON encoder gives the text {@code null},
         * which reads back as {@code null}, unless the field has {@code notNull = false}: in a column that was added
         * later, SQL {@code NULL} means that the row is older than the column. Any other {@code null} field gives a
         * {@code null} value, which is stored as SQL {@code NULL}, if its column can hold {@code NULL}, and fails the
         * write if it cannot.
         *
         * @param config the config of the data
         * @param data the data instance
         * @param schema the schema of the table
         * @param nullableColumns the columns of the table that can hold {@code NULL}, or {@code null} to use the
         *     nullability that the schema declares
         * @param <T> the configuration type
         * @return the encoded values
         * @throws IllegalStateException if a field cannot be read
         * @throws IllegalArgumentException if a field is {@code null}, its column cannot hold {@code NULL} and its
         *     encoder is not the JSON encoder
         */
        public <T extends Configuration> List<@Nullable String> values(Config<T> config, Object data, Schema schema, @Nullable Set<String> nullableColumns) {
            var values = new ArrayList<@Nullable String>();
            for (var element : schema.elements) {
                if (!element.autoIncrement) {
                    var value = Queries.encode(element, config, data);
                    var nullable = nullableColumns != null ? nullableColumns.contains(element.name) : !element.notNull;
                    var json = element.encoder == DatabaseEncoders.getEncoder(DatabaseEncoders.Defaults.JSON);
                    if (value == null && (!nullable || json && element.notNull && Queries.holdsText(element.type))) {
                        if (!json) {
                            throw new IllegalArgumentException("Field " + element.name + " of " + config.name() + " is null, but its column cannot hold NULL");
                        }

                        value = "null";
                    }

                    values.add(value);
                }
            }
            return values;
        }

        /**
         * Sets the parameters of the statement to the values, in order. A {@code null} value sets SQL {@code NULL}.
         *
         * @param statement the statement to fill in
         * @param values the values of the parameters
         * @throws SQLException if a parameter cannot be set
         */
        public static void bind(PreparedStatement statement, List<@Nullable String> values) throws SQLException {
            for (var i = 0; i < values.size(); i++) {
                var value = values.get(i);
                if (value == null) {
                    statement.setNull(i + 1, Types.NULL);
                } else {
                    statement.setString(i + 1, value);
                }
            }
        }

        /**
         * Encodes the field value of the data for the column.
         *
         * @param element the column
         * @param config the config of the data
         * @param data the data instance
         * @return the encoded value, or {@code null} if the field is {@code null}
         * @throws IllegalStateException if the field cannot be read
         */
        private static @Nullable String encode(Schema.Element element, Config<?> config, Object data) {
            try {
                var value = element.field.field().get(data);
                return value == null ? null : element.encoder.encode(config, element.field, value);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to get field " + element.name + " of " + config.name(), e);
            }
        }
    }

    /**
     * Holds the SQL keywords for column definitions.
     */
    public static final class Keywords {

        public static final String PRIMARY_KEY = "PRIMARY KEY";
        public static final String UNIQUE_KEY = "UNIQUE";
        public static final String NOT_NULL = "NOT NULL";
        public static final String AUTO_INCREMENT = "AUTO_INCREMENT";

        private Keywords() {
            ExceptionUtils.throwCannotInstantiateClassException();
        }
    }
}

package de.waterdu.atlantis.file.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Shares one connection pool between the {@link Database} storages that have the same connection settings. Each
 * storage acquires the pool when it initializes and releases it when it is destructed. The last release closes the
 * pool.
 */
final class DatabasePools {

    private static final Map<String, Entry> POOLS = new HashMap<>();

    private DatabasePools() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the open pool for the settings, or creates a new one from a copy of the settings. The settings do not
     * change, so that they can create a pool again later.
     *
     * @param settings the connection settings
     * @return the pool
     */
    static synchronized HikariDataSource acquire(HikariConfig settings) {
        var key = DatabasePools.key(settings);
        var entry = POOLS.get(key);
        if (entry == null || entry.pool.isClosed()) {
            var copy = new HikariConfig();
            settings.copyStateTo(copy);
            entry = new Entry(new HikariDataSource(copy));
            POOLS.put(key, entry);
        }

        entry.references++;
        return entry.pool;
    }

    /**
     * Releases the pool. The pool closes when no storage uses it.
     *
     * @param pool the pool to release
     */
    static synchronized void release(HikariDataSource pool) {
        var iterator = POOLS.values().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.pool == pool) {
                entry.references--;

                if (entry.references <= 0) {
                    iterator.remove();
                    pool.close();
                }

                return;
            }
        }

        if (!pool.isClosed()) {
            pool.close();
        }
    }

    /**
     * Creates the key of the settings from every setting that changes the connections of a pool.
     *
     * @param settings the connection settings
     * @return the key
     */
    static String key(HikariConfig settings) {
        return String.join("\n",
                String.valueOf(settings.getJdbcUrl()),
                String.valueOf(settings.getUsername()),
                String.valueOf(settings.getPassword()),
                new TreeMap<>(settings.getDataSourceProperties()).toString(),
                String.valueOf(settings.getMaximumPoolSize()),
                String.valueOf(settings.getMinimumIdle()),
                String.valueOf(settings.getConnectionTimeout()),
                String.valueOf(settings.getIdleTimeout()),
                String.valueOf(settings.getLeakDetectionThreshold())
        );
    }

    /**
     * Holds a pool and the number of storages that use it.
     */
    private static final class Entry {

        private final HikariDataSource pool;
        private int references;

        /**
         * Creates an entry with no references.
         *
         * @param pool the pool
         */
        private Entry(HikariDataSource pool) {
            this.pool = pool;
        }
    }
}

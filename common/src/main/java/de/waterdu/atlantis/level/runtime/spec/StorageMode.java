package de.waterdu.atlantis.level.runtime.spec;

/**
 * Tells where a runtime level keeps its chunks, entities and data.
 */
public enum StorageMode {

    /**
     * Writes to the normal dimension folder of the world. The level and its files stay after a restart.
     */
    PERSISTENT,
    /**
     * Writes to a temporary folder that is deleted when the level is removed, when the server stops and when the
     * server starts again.
     */
    TRANSIENT,
    /**
     * Writes no chunk, entity, POI or saved data files. Every chunk that loads stays in memory until the level is
     * removed, so the level needs a world border, and it is removed when the server stops. A temporary folder still
     * holds the lock of the level, and a copied level reads its copy from there.
     */
    MEMORY;

    /**
     * Checks if the level of this mode is removed when the server stops.
     *
     * @return {@code true} for {@link #TRANSIENT} and {@link #MEMORY}
     */
    public boolean isTemporary() {
        return this != PERSISTENT;
    }
}

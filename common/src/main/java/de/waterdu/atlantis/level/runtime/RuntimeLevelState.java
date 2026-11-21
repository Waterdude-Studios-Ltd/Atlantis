package de.waterdu.atlantis.level.runtime;

/**
 * The steps of the life of a runtime level.
 */
public enum RuntimeLevelState {

    /**
     * The files of the level are prepared off the server thread.
     */
    PREPARING,
    /**
     * The level is built and added to the server on the server thread.
     */
    LOADING,
    /**
     * The level is part of the server and players can enter it.
     */
    LIVE,
    /**
     * The level is removed. Players are moved out and cannot enter it.
     */
    REMOVING,
    /**
     * The chunks and entities of the level unload over several ticks before the level closes.
     */
    DRAINING,
    /**
     * The level is closed and no longer part of the server.
     */
    REMOVED,
    /**
     * The level could not be created. Nothing of it stays on the server.
     */
    FAILED;

    /**
     * Checks if players can enter a level in this state.
     *
     * @return {@code true} only for {@link #LIVE}
     */
    public boolean acceptsPlayers() {
        return this == LIVE;
    }

    /**
     * Checks if the level is in the server's level map in this state.
     *
     * @return {@code true} for {@link #LIVE}, {@link #REMOVING} and {@link #DRAINING}
     */
    public boolean isLoaded() {
        return this == LIVE || this == REMOVING || this == DRAINING;
    }
}

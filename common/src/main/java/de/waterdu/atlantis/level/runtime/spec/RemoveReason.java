package de.waterdu.atlantis.level.runtime.spec;

/**
 * Tells why a runtime level is removed.
 */
public enum RemoveReason {

    /**
     * A mod, an addon or an admin asked to remove the level.
     */
    REQUESTED,
    /**
     * The time of the level ran out.
     */
    EXPIRED,
    /**
     * The addon that created the level was torn down.
     */
    OWNER_TEARDOWN,
    /**
     * The server stops.
     */
    SHUTDOWN
}

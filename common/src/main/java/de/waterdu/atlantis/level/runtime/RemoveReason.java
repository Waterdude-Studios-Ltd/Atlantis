package de.waterdu.atlantis.level.runtime;

/**
 * Tells why a runtime level is removed.
 */
public enum RemoveReason {

    /**
     * A mod, a Tine or an admin asked to remove the level.
     */
    REQUESTED,
    /**
     * The time of the level ran out.
     */
    EXPIRED,
    /**
     * The Tine that created the level was torn down.
     */
    OWNER_TEARDOWN,
    /**
     * The server stops.
     */
    SHUTDOWN
}

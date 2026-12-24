package de.waterdu.atlantis.mod.impl.common.event.level;

import de.waterdu.atlantis.level.runtime.RuntimeLevel;
import de.waterdu.atlantis.level.runtime.spec.RemoveReason;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;

/**
 * Holds the data of the events of runtime levels.
 */
public abstract class RuntimeLevelEventPayload implements EventPayload {

    private final RuntimeLevel level;

    /**
     * Creates the payload for a runtime level.
     *
     * @param level the runtime level
     */
    protected RuntimeLevelEventPayload(RuntimeLevel level) {
        this.level = level;
    }

    /**
     * Gets the runtime level.
     *
     * @return the runtime level
     */
    public RuntimeLevel level() {
        return this.level;
    }

    /**
     * Fires after a runtime level was added to the server. Players can enter it.
     */
    public static class Created extends RuntimeLevelEventPayload {

        /**
         * Creates the payload.
         *
         * @param level the runtime level that was created
         */
        public Created(RuntimeLevel level) {
            super(level);
        }

        /**
         * Gets the key of the event.
         *
         * @return {@link UEvent#RUNTIME_LEVEL_CREATED}
         */
        @Override
        public Key<?> type() {
            return UEvent.RUNTIME_LEVEL_CREATED;
        }
    }

    /**
     * Fires when the removal of a runtime level starts, before the players are moved out. The removal cannot be
     * cancelled, because removals at shutdown and at expiry must not be blocked.
     */
    public static class Removing extends RuntimeLevelEventPayload {

        private final RemoveReason reason;

        /**
         * Creates the payload.
         *
         * @param level the runtime level that is removed
         * @param reason the reason of the removal
         */
        public Removing(RuntimeLevel level, RemoveReason reason) {
            super(level);
            this.reason = reason;
        }

        /**
         * Gets the reason of the removal.
         *
         * @return the reason
         */
        public RemoveReason reason() {
            return this.reason;
        }

        /**
         * Gets the key of the event.
         *
         * @return {@link UEvent#RUNTIME_LEVEL_REMOVING}
         */
        @Override
        public Key<?> type() {
            return UEvent.RUNTIME_LEVEL_REMOVING;
        }
    }

    /**
     * Fires once when an in-memory level has more chunks in memory than its cap. Atlantis keeps the chunks, because
     * dropping one would lose its entities. The owner decides what to do, for example remove the level.
     */
    public static class CapReached extends RuntimeLevelEventPayload {

        private final int chunks;
        private final int cap;

        /**
         * Creates the payload.
         *
         * @param level the in-memory level
         * @param chunks the number of chunks in memory
         * @param cap the cap of the level
         */
        public CapReached(RuntimeLevel level, int chunks, int cap) {
            super(level);
            this.chunks = chunks;
            this.cap = cap;
        }

        /**
         * Gets the number of chunks in memory.
         *
         * @return the number of chunks
         */
        public int chunks() {
            return this.chunks;
        }

        /**
         * Gets the cap of the level.
         *
         * @return the cap
         */
        public int cap() {
            return this.cap;
        }

        /**
         * Gets the key of the event.
         *
         * @return {@link UEvent#RUNTIME_LEVEL_CAP_REACHED}
         */
        @Override
        public Key<?> type() {
            return UEvent.RUNTIME_LEVEL_CAP_REACHED;
        }
    }

    /**
     * Fires after a runtime level was closed and removed from the server.
     */
    public static class Removed extends RuntimeLevelEventPayload {

        private final RemoveReason reason;

        /**
         * Creates the payload.
         *
         * @param level the runtime level that was removed
         * @param reason the reason of the removal
         */
        public Removed(RuntimeLevel level, RemoveReason reason) {
            super(level);
            this.reason = reason;
        }

        /**
         * Gets the reason of the removal.
         *
         * @return the reason
         */
        public RemoveReason reason() {
            return this.reason;
        }

        /**
         * Gets the key of the event.
         *
         * @return {@link UEvent#RUNTIME_LEVEL_REMOVED}
         */
        @Override
        public Key<?> type() {
            return UEvent.RUNTIME_LEVEL_REMOVED;
        }
    }
}

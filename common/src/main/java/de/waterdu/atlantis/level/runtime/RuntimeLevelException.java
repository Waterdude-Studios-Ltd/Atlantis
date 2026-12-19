package de.waterdu.atlantis.level.runtime;

import org.jspecify.annotations.Nullable;

/**
 * Signals that a runtime level could not be created or removed. The reason tells what went wrong, so that callers and
 * commands can show a precise message.
 */
public class RuntimeLevelException extends Exception {

    private final Reason reason;

    /**
     * Creates the exception.
     *
     * @param reason the reason of the failure
     * @param message the message that describes the failure
     */
    public RuntimeLevelException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    /**
     * Creates the exception with a cause.
     *
     * @param reason the reason of the failure
     * @param message the message that describes the failure
     * @param cause the exception that caused the failure
     */
    public RuntimeLevelException(Reason reason, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    /**
     * Gets the reason of the failure.
     *
     * @return the reason
     */
    public Reason reason() {
        return this.reason;
    }

    /**
     * The reasons why a runtime level operation can fail.
     */
    public enum Reason {

        /**
         * No server runs.
         */
        SERVER_NOT_RUNNING,
        /**
         * The server stops.
         */
        SERVER_STOPPING,
        /**
         * Runtime levels are turned off in the settings.
         */
        DISABLED,
        /**
         * The server is a hybrid server other than Arclight, or the operation is not supported on hybrid servers.
         */
        HYBRID,
        /**
         * The level key is used by a loaded level, a startup level or another runtime level.
         */
        KEY_IN_USE,
        /**
         * Another operation for the same level key is in progress.
         */
        BUSY,
        /**
         * The dimension type is not in the dimension type registry.
         */
        UNKNOWN_DIMENSION_TYPE,
        /**
         * The chunk generator key is not registered.
         */
        UNKNOWN_GENERATOR,
        /**
         * The chunk generator function failed or gave no generator.
         */
        GENERATOR_FAILED,
        /**
         * A persistent level uses a source that cannot be stored.
         */
        NOT_SERIALIZABLE,
        /**
         * The requested feature is not supported yet.
         */
        NOT_SUPPORTED,
        /**
         * The maximum number of runtime levels is reached.
         */
        LIMIT_REACHED,
        /**
         * The level is not a runtime level.
         */
        NOT_RUNTIME,
        /**
         * The folder of a persistent level already contains data that no runtime level owns.
         */
        FOLDER_IN_USE,
        /**
         * A persistent level with this key is stored with a different spec.
         */
        SPEC_MISMATCH,
        /**
         * The spec is not valid, for example an in-memory level without a world border.
         */
        INVALID_SPEC,
        /**
         * The level to copy is a runtime level that is being created or removed, or it was loaded while a copy of its
         * folder was prepared.
         */
        SOURCE_LOADED,
        /**
         * The level or archive to copy does not exist or cannot be used.
         */
        SOURCE_INVALID,
        /**
         * The archive has an unsafe entry, no usable layout, or goes over a limit.
         */
        ARCHIVE_INVALID,
        /**
         * The copied chunks have blocks outside the height of the dimension type of the level.
         */
        HEIGHT_MISMATCH,
        /**
         * The copied chunks were saved by a newer game.
         */
        DATA_VERSION_NEWER,
        /**
         * Building or adding the level failed.
         */
        LOAD_FAILED,
        /**
         * The addon that creates the level was torn down before the level was added.
         */
        OWNER_TORN_DOWN,
        /**
         * Reading or writing files failed.
         */
        IO_FAILED
    }
}

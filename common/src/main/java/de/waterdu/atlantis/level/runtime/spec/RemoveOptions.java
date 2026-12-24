package de.waterdu.atlantis.level.runtime.spec;

/**
 * Options for the removal of a runtime level.
 *
 * @param deleteFiles {@code true} to move the files of a persistent level to the trash. The files of a transient level
 *     are always deleted.
 */
public record RemoveOptions(boolean deleteFiles) {

    private static final RemoveOptions DEFAULTS = new RemoveOptions(false);
    private static final RemoveOptions DELETE_FILES = new RemoveOptions(true);

    /**
     * Gets the default options, which keep the files of a persistent level.
     *
     * @return the default options
     */
    public static RemoveOptions defaults() {
        return DEFAULTS;
    }

    /**
     * Gets the options that move the files of a persistent level to the trash.
     *
     * @return the options that delete files
     */
    public static RemoveOptions deletingFiles() {
        return DELETE_FILES;
    }
}

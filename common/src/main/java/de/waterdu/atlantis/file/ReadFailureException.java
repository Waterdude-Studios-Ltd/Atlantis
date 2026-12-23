package de.waterdu.atlantis.file;

/**
 * Tells that a stored instance exists but cannot be read, for example a file with a syntax error or a database row
 * with a column that does not decode. A read of one instance, such as {@link Config#get(java.util.UUID)}, completes
 * with this exception in place of {@code null}, so that the caller does not make new data that replaces the stored
 * instance. The storage keeps the stored instance as it is, records it in {@link Config#readFailures()} and refuses
 * every save of it until it reads again or a person removes it. Only data in memory that continues the stored instance
 * still saves, and its next save replaces the stored instance.
 */
public final class ReadFailureException extends RuntimeException {

    private final String path;

    /**
     * Creates the exception.
     *
     * @param path where the instance is stored: a file path relative to the config directory of the owner, or
     *     {@code <table>/<uuid>} for a database row
     * @param message the error of the read
     */
    public ReadFailureException(String path, String message) {
        super(path + ": " + message);
        this.path = path;
    }

    /**
     * @return where the instance is stored, as {@link Config#readFailures()} names it
     */
    public String path() {
        return this.path;
    }
}

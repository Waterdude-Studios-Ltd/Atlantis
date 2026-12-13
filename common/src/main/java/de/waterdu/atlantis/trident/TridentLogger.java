package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link AtlantisLogger} that puts {@value #PREFIX} before every message. This makes the output from Trident and Tines
 * easy to see in the log. Tines should use this logger.
 * <p>
 * A message from a Tine also names the Tine, in square brackets after the sign: {@code ♆ [AquaGyms] message}. The
 * name is the {@code name} of the {@code tine.json}, or the ID if the Tine has no name. The Tine is the owner of the
 * class of the first stack frame outside this logger, so a helper of the Tine that calls this logger and a lambda of
 * the Tine that runs on a thread of Atlantis also name the Tine. A message from Atlantis, or from a class that no Tine
 * or more than one Tine owns, has no brackets.
 */
public final class TridentLogger {

    public static final String PREFIX = "♆ ";

    private static final StackWalker WALKER = StackWalker.getInstance();
    private static final String NAME = TridentLogger.class.getName();
    private static final String NESTED = NAME + "$";
    private static final int CACHE_LIMIT = 1024;
    private static final Map<String, CachedPrefix> PREFIXES = new ConcurrentHashMap<>();

    private TridentLogger() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Logs at the given severity with the prefix. {@link Severity#NONE} logs nothing.
     *
     * @param severity the level to log at
     * @param message the message, with {@code {}} placeholders for args
     * @param args values for the placeholders. A trailing {@link Throwable} is logged with its stack trace.
     */
    public static void log(Severity severity, String message, Object... args) {
        TridentLogger.emit(severity, message, args);
    }

    /**
     * Logs at the given severity with the prefix and a stack trace. {@link Severity#NONE} logs nothing.
     *
     * @param severity the level to log at
     * @param message the message. This method does not replace placeholders.
     * @param err the error whose stack trace to log
     */
    public static void log(Severity severity, String message, Throwable err) {
        TridentLogger.emit(severity, message, err);
    }

    /**
     * Logs at the info level with the prefix.
     *
     * @param message the message, with {@code {}} placeholders for args
     * @param args values for the placeholders. A trailing {@link Throwable} is logged with its stack trace.
     */
    public static void info(String message, Object... args) {
        TridentLogger.emit(Severity.INFO, message, args);
    }

    /**
     * Logs at the info level with the prefix and a stack trace.
     *
     * @param message the message. This method does not replace placeholders.
     * @param err the error whose stack trace to log
     */
    public static void info(String message, Throwable err) {
        TridentLogger.emit(Severity.INFO, message, err);
    }

    /**
     * Logs at the warn level with the prefix.
     *
     * @param message the message, with {@code {}} placeholders for args
     * @param args values for the placeholders. A trailing {@link Throwable} is logged with its stack trace.
     */
    public static void warn(String message, Object... args) {
        TridentLogger.emit(Severity.WARN, message, args);
    }

    /**
     * Logs at the warn level with the prefix and a stack trace.
     *
     * @param message the message. This method does not replace placeholders.
     * @param err the error whose stack trace to log
     */
    public static void warn(String message, Throwable err) {
        TridentLogger.emit(Severity.WARN, message, err);
    }

    /**
     * Logs at the error level with the prefix.
     *
     * @param message the message, with {@code {}} placeholders for args
     * @param args values for the placeholders. A trailing {@link Throwable} is logged with its stack trace.
     */
    public static void error(String message, Object... args) {
        TridentLogger.emit(Severity.ERROR, message, args);
    }

    /**
     * Logs at the error level with the prefix and a stack trace.
     *
     * @param message the message. This method does not replace placeholders.
     * @param err the error whose stack trace to log
     */
    public static void error(String message, Throwable err) {
        TridentLogger.emit(Severity.ERROR, message, err);
    }

    /**
     * Logs at the debug level with the prefix.
     *
     * @param message the message, with {@code {}} placeholders for args
     * @param args values for the placeholders. A trailing {@link Throwable} is logged with its stack trace.
     */
    public static void debug(String message, Object... args) {
        TridentLogger.emit(Severity.DEBUG, message, args);
    }

    /**
     * Logs at the debug level with the prefix and a stack trace.
     *
     * @param message the message. This method does not replace placeholders.
     * @param err the error whose stack trace to log
     */
    public static void debug(String message, Throwable err) {
        TridentLogger.emit(Severity.DEBUG, message, err);
    }

    /**
     * Logs a message about the code of a Tine that Atlantis runs, for example a listener that threw, with the prefix of
     * that Tine. Use it where the first stack frame outside this logger is a class of Atlantis.
     *
     * @param tineId the ID of the Tine
     * @param severity the level to log at
     * @param message the message. This method does not replace placeholders.
     * @param err the error whose stack trace to log
     */
    @ApiStatus.Internal
    public static void logFor(String tineId, Severity severity, String message, Throwable err) {
        if (!AtlantisLogger.isEnabled(severity)) {
            return;
        }

        AtlantisLogger.log(severity, TridentLogger.prefixOfTine(tineId) + message, err);
    }

    /**
     * Logs with the prefix of the caller if the level is enabled.
     *
     * @param severity the level to log at
     * @param message the message, with {@code {}} placeholders for args
     * @param args values for the placeholders
     */
    private static void emit(Severity severity, String message, Object[] args) {
        if (!AtlantisLogger.isEnabled(severity)) {
            return;
        }

        AtlantisLogger.log(severity, TridentLogger.prefix() + message, args);
    }

    /**
     * Logs with the prefix of the caller and a stack trace if the level is enabled.
     *
     * @param severity the level to log at
     * @param message the message
     * @param err the error whose stack trace to log
     */
    private static void emit(Severity severity, String message, Throwable err) {
        if (!AtlantisLogger.isEnabled(severity)) {
            return;
        }

        AtlantisLogger.log(severity, TridentLogger.prefix() + message, err);
    }

    /**
     * Finds the prefix for the class of the first stack frame outside this logger. It does not walk the stack while no
     * Tine owns a class.
     *
     * @return {@code ♆ [Name] } for a class of a Tine, otherwise {@value #PREFIX}
     */
    @VisibleForTesting
    static String prefix() {
        try {
            if (!TineOwnership.hasOwners()) {
                return PREFIX;
            }

            var caller = WALKER.walk(frames -> frames
                    .map(StackWalker.StackFrame::getClassName)
                    .filter(name -> !name.equals(NAME) && !name.startsWith(NESTED))
                    .findFirst()
                    .orElse(null)
            );
            return caller == null ? PREFIX : TridentLogger.prefixOfClass(caller);
        } catch (RuntimeException | LinkageError e) {
            return PREFIX;
        }
    }

    /**
     * Finds the prefix for a class, from the cache if the owners of classes did not change since it was cached. The
     * cache holds class names and text only, so it keeps no class or class loader of a Tine alive.
     *
     * @param className the binary name of the class
     * @return {@code ♆ [Name] } if a Tine owns the class, otherwise {@value #PREFIX}
     */
    @VisibleForTesting
    static String prefixOfClass(String className) {
        var generation = TineOwnership.generation();
        var cached = PREFIXES.get(className);
        if (cached != null && cached.generation() == generation) {
            return cached.text();
        }

        var tineId = TineOwnership.ownerOf(className).orElse(null);
        var text = tineId == null ? PREFIX : TridentLogger.prefixOfTine(tineId);
        if (PREFIXES.size() >= CACHE_LIMIT) {
            PREFIXES.clear();
        }

        PREFIXES.put(className, new CachedPrefix(text, generation));
        return text;
    }

    /**
     * Makes the prefix that names a Tine.
     *
     * @param tineId the ID of the Tine
     * @return {@code ♆ [Name] }, with the name of the loaded Tine, or with the ID if the Tine has no name or is not
     *     loaded
     */
    @VisibleForTesting
    static String prefixOfTine(String tineId) {
        var name = Trident.container(tineId)
                .map(container -> container.metadata().name())
                .filter(value -> !value.isBlank())
                .orElse(tineId);
        return PREFIX + "[" + name + "] ";
    }

    /**
     * A prefix and the {@link TineOwnership#generation()} that it is valid for.
     *
     * @param text the prefix
     * @param generation the generation of the owners when the prefix was made
     */
    private record CachedPrefix(String text, long generation) {
    }
}

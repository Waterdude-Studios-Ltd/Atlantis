package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link AtlantisLogger} that puts {@value #PREFIX} before every message. This makes the output from Trident and addons
 * easy to see in the log. Addons should use this logger.
 * <p>
 * A message from an addon also names the addon, in square brackets after the sign: {@code ♆ [AquaGyms] message}. The
 * name is the {@code name} of the {@code addon.json}, or the ID if the addon has no name. The addon is the owner of the
 * class of the first stack frame outside this logger, so a helper of the addon that calls this logger and a lambda of
 * the addon that runs on a thread of Atlantis also name the addon. A message from Atlantis, or from a class that no
 * addon or more than one addon owns, has no brackets.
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
     * Logs a message about the code of an addon that Atlantis runs, for example a listener that threw, with the prefix
     * of that addon. Use it where the first stack frame outside this logger is a class of Atlantis.
     *
     * @param addonId the ID of the addon
     * @param severity the level to log at
     * @param message the message. This method does not replace placeholders.
     * @param err the error whose stack trace to log
     */
    @ApiStatus.Internal
    public static void logFor(String addonId, Severity severity, String message, Throwable err) {
        if (!AtlantisLogger.isEnabled(severity)) {
            return;
        }

        AtlantisLogger.log(severity, TridentLogger.prefixOfAddon(addonId) + message, err);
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
     * addon owns a class.
     *
     * @return {@code ♆ [Name] } for a class of an addon, otherwise {@value #PREFIX}
     */
    @VisibleForTesting
    static String prefix() {
        try {
            if (!AddonOwnership.hasOwners()) {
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
     * cache holds class names and text only, so it keeps no class or class loader of an addon alive.
     *
     * @param className the binary name of the class
     * @return {@code ♆ [Name] } if an addon owns the class, otherwise {@value #PREFIX}
     */
    @VisibleForTesting
    static String prefixOfClass(String className) {
        var generation = AddonOwnership.generation();
        var cached = PREFIXES.get(className);
        if (cached != null && cached.generation() == generation) {
            return cached.text();
        }

        var addonId = AddonOwnership.ownerOf(className);
        var text = addonId == null ? PREFIX : TridentLogger.prefixOfAddon(addonId);
        if (PREFIXES.size() >= CACHE_LIMIT) {
            PREFIXES.clear();
        }

        PREFIXES.put(className, new CachedPrefix(text, generation));
        return text;
    }

    /**
     * Makes the prefix that names an addon.
     *
     * @param addonId the ID of the addon
     * @return {@code ♆ [Name] }, with the name of the loaded addon, or with the ID if the addon has no name or is not
     *     loaded
     */
    @VisibleForTesting
    static String prefixOfAddon(String addonId) {
        var container = Trident.container(addonId);
        var name = container == null ? null : container.metadata().name();
        return PREFIX + "[" + (name == null || name.isBlank() ? addonId : name) + "] ";
    }

    /**
     * A prefix and the {@link AddonOwnership#generation()} that it is valid for.
     *
     * @param text the prefix
     * @param generation the generation of the owners when the prefix was made
     */
    private record CachedPrefix(String text, long generation) {
    }
}

package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.test.LogCapture;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.config.Configurator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Tests that {@link TridentLogger} names the Tine whose class logs, and only that Tine.
 */
class TridentLoggerTest {

    private static final String CODE = TineCode.class.getName();

    private Level level = Level.INFO;

    /**
     * Turns on every level of the Atlantis logger.
     */
    @BeforeEach
    void enableAllLevels() {
        this.level = LogManager.getLogger("Atlantis").getLevel();
        Configurator.setLevel("Atlantis", Level.DEBUG);
    }

    /**
     * Removes the Tines and owners that a test made, and restores the level of the Atlantis logger.
     */
    @AfterEach
    void clearTines() {
        Trident.resetForTesting();
        TineOwnership.clearForTesting();
        Configurator.setLevel("Atlantis", this.level);
    }

    /**
     * Checks that every method of the logger puts the name of the Tine in brackets after the sign when a class of the
     * Tine calls it.
     */
    @Test
    void aCallFromATineNamesTheTine() {
        Trident.add(container("aquagyms", "\"AquaGyms\"", 1));

        try (var log = LogCapture.atlantis()) {
            TineCode.logEveryMethod();

            assertThat(messages(log.events(Level.INFO))).containsExactly("♆ [AquaGyms] Log message here", "♆ [AquaGyms] info throwable", "♆ [AquaGyms] log severity");
            assertThat(messages(log.events(Level.WARN))).containsExactly("♆ [AquaGyms] warn 2", "♆ [AquaGyms] warn throwable", "♆ [AquaGyms] log throwable");
            assertThat(messages(log.events(Level.ERROR))).containsExactly("♆ [AquaGyms] error 3", "♆ [AquaGyms] error throwable");
            assertThat(messages(log.events(Level.DEBUG))).containsExactly("♆ [AquaGyms] debug 4", "♆ [AquaGyms] debug throwable");
            assertThat(log.events(Level.ERROR).get(1).getThrown()).hasMessage("boom");
        }
    }

    /**
     * Checks that a call from a class of Atlantis keeps the sign alone, also while Tines are loaded.
     */
    @Test
    void aCallFromAtlantisHasNoBrackets() {
        try (var log = LogCapture.atlantis()) {
            TridentLogger.info("Loaded {} Tine(s)", 0);
            Trident.add(container("aquagyms", "\"AquaGyms\"", 1));
            TridentLogger.info("Loaded {} Tine(s)", 1);

            assertThat(messages(log.events(Level.INFO))).containsExactly("♆ Loaded 0 Tine(s)", "♆ Loaded 1 Tine(s)");
        }
    }

    /**
     * Checks that a helper of the Tine that wraps the logger, and a lambda of the Tine that runs on another thread,
     * still name the Tine, because the class of the frame counts and not the thread.
     */
    @Test
    void helpersAndLambdasOfTheTineNameTheTine() {
        Trident.add(container("aquagyms", "\"AquaGyms\"", 1));

        try (var log = LogCapture.atlantis()) {
            TineCode.helper("through a helper");
            CompletableFuture.runAsync(TineCode.task("on another thread")).join();
            CompletableFuture.runAsync(() -> TridentLogger.info("from a lambda of Atlantis")).join();

            assertThat(messages(log.events(Level.INFO))).containsExactly("♆ [AquaGyms] through a helper", "♆ [AquaGyms] on another thread", "♆ from a lambda of Atlantis");
        }
    }

    /**
     * Checks that a Tine without a name, or with a blank name, is named by its ID.
     */
    @Test
    void aTineWithoutANameUsesItsId() {
        Trident.add(container("unnamed", null, 1));

        assertThat(TridentLogger.prefixOfClass(CODE)).isEqualTo("♆ [unnamed] ");

        Trident.replace(container("unnamed", "\" \"", 2));

        assertThat(TridentLogger.prefixOfClass(CODE)).isEqualTo("♆ [unnamed] ");
    }

    /**
     * Checks that a reload with a new name changes the prefix, and that an unload removes it.
     */
    @Test
    void aReloadOrUnloadChangesTheCachedPrefix() {
        Trident.add(container("aquagyms", "\"AquaGyms\"", 1));
        assertThat(TridentLogger.prefixOfClass(CODE)).isEqualTo("♆ [AquaGyms] ");

        Trident.replace(container("aquagyms", "\"Aqua Gyms\"", 2));
        assertThat(TridentLogger.prefixOfClass(CODE)).isEqualTo("♆ [Aqua Gyms] ");

        Trident.remove("aquagyms");
        assertThat(TridentLogger.prefixOfClass(CODE)).isEqualTo(TridentLogger.PREFIX);
    }

    /**
     * Checks that a caller that cannot be resolved logs with the sign alone and does not throw.
     */
    @Test
    void anUnknownCallerDoesNotThrow() {
        Trident.add(container("aquagyms", "\"AquaGyms\"", 1));

        assertThat(TridentLogger.prefixOfClass("")).isEqualTo(TridentLogger.PREFIX);
        assertThat(TridentLogger.prefixOfClass("com.example.Unknown$$Lambda/0x01")).isEqualTo(TridentLogger.PREFIX);
        assertThat(TridentLogger.prefixOfTine("missing")).isEqualTo("♆ [missing] ");
        assertThatCode(() -> TridentLogger.log(Severity.NONE, "nothing")).doesNotThrowAnyException();
    }

    /**
     * Checks that {@link TridentLogger#logFor} names the given Tine, whatever class calls it.
     */
    @Test
    void logForNamesTheGivenTine() {
        Trident.add(container("aquagyms", "\"AquaGyms\"", 1));

        try (var log = LogCapture.atlantis()) {
            TridentLogger.logFor("aquagyms", Severity.ERROR, "A listener failed", new IllegalStateException("boom"));

            assertThat(messages(log.events(Level.ERROR))).containsExactly("♆ [AquaGyms] A listener failed");
        }
    }

    /**
     * Makes a container of a Tine that owns {@link TineCode}.
     *
     * @param id the ID of the Tine
     * @param name the JSON value of the name, or {@code null} to leave it out
     * @param generation the generation of the container
     * @return the container
     */
    private static TineContainer container(String id, @Nullable String name, int generation) {
        var json = "{\"id\": \"" + id + "\", \"version\": \"1.0.0\"" + (name == null ? "" : ", \"name\": " + name) + "}";
        return new TineContainer(TineMetadata.parse(json), List.of(), null, TineSource.empty(generation), Set.of(CODE), Map.of());
    }

    /**
     * Gets the formatted messages of the events.
     *
     * @param events the events
     * @return the messages, in order
     */
    private static List<String> messages(List<LogEvent> events) {
        return events.stream().map(event -> event.getMessage().getFormattedMessage()).toList();
    }

    /**
     * Stands for a class of a Tine.
     */
    static final class TineCode {

        /**
         * Calls every method of the logger once.
         */
        static void logEveryMethod() {
            var error = new IllegalStateException("boom");
            TridentLogger.info("Log message {}", "here");
            TridentLogger.info("info throwable", error);
            TridentLogger.warn("warn {}", 2);
            TridentLogger.warn("warn throwable", error);
            TridentLogger.error("error {}", 3);
            TridentLogger.error("error throwable", error);
            TridentLogger.debug("debug {}", 4);
            TridentLogger.debug("debug throwable", error);
            TridentLogger.log(Severity.INFO, "log {}", "severity");
            TridentLogger.log(Severity.WARN, "log throwable", error);
            TridentLogger.log(Severity.NONE, "never");
        }

        /**
         * Logs through a helper of the Tine.
         *
         * @param message the message
         */
        static void helper(String message) {
            TridentLogger.info(message);
        }

        /**
         * Makes a task of the Tine that logs.
         *
         * @param message the message
         * @return the task
         */
        static Runnable task(String message) {
            return () -> TridentLogger.info(message);
        }
    }
}

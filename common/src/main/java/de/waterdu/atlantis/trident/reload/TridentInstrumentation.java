package de.waterdu.atlantis.trident.reload;

import com.sun.management.HotSpotDiagnosticMXBean;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Gives Trident the {@link Instrumentation} of the Atlantis agent, and tells what the JVM allows it to change. The
 * agent class {@code de.waterdu.atlantis.agent.AtlantisAgent} is loaded by the system class loader, so this class
 * reads its instrumentation reflectively from the copy in the system class loader.
 */
public final class TridentInstrumentation {

    /**
     * The binary name of the agent class.
     */
    public static final String AGENT_CLASS = "de.waterdu.atlantis.agent.AtlantisAgent";

    /**
     * The binary name of the class that loads the agent into a JVM through a dynamic attach.
     */
    public static final String ATTACHER_CLASS = "de.waterdu.atlantis.agent.Attacher";

    private static final String ENHANCED_REDEFINITION_OPTION = "AllowEnhancedClassRedefinition";
    private static final ThreadLocal<Boolean> REDEFINING = ThreadLocal.withInitial(() -> false);

    private static volatile @Nullable Instrumentation cached;

    private TridentInstrumentation() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the instrumentation of the agent. The agent can be loaded later through {@link #attach(Duration)}, so an
     * empty result is not kept.
     *
     * @return the instrumentation of the Atlantis agent, or {@code null} if the agent is not loaded
     */
    public static @Nullable Instrumentation get() {
        var instrumentation = cached;
        if (instrumentation != null) {
            return instrumentation;
        }

        try {
            var agent = ClassLoader.getSystemClassLoader().loadClass(AGENT_CLASS);
            if (agent.getField("instrumentation").get(null) instanceof Instrumentation found) {
                cached = found;
                return found;
            }
        } catch (ReflectiveOperationException | LinkageError | SecurityException ignored) {
            return null;
        }

        return null;
    }

    /**
     * @return what the JVM and the agent allow Trident to change
     */
    public static Capabilities capabilities() {
        var instrumentation = TridentInstrumentation.get();
        return new Capabilities(
                instrumentation != null,
                instrumentation != null && instrumentation.isRedefineClassesSupported(),
                instrumentation != null && instrumentation.isRetransformClassesSupported(),
                TridentInstrumentation.isEnhancedRedefinitionEnabled()
        );
    }

    /**
     * Checks the VM option {@code AllowEnhancedClassRedefinition}, which only the JetBrains Runtime has.
     *
     * @return {@code true} if the JVM has the option and it is on
     */
    public static boolean isEnhancedRedefinitionEnabled() {
        try {
            var bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            return bean != null && Boolean.parseBoolean(bean.getVMOption(ENHANCED_REDEFINITION_OPTION).getValue());
        } catch (IllegalArgumentException | UnsupportedOperationException | SecurityException | LinkageError e) {
            return false;
        }
    }

    /**
     * Tells if the current thread is in {@link #redefine(Map)}, so that listeners can tell Trident's own
     * redefinitions from external ones.
     *
     * @return {@code true} if the current thread redefines classes through Trident
     */
    public static boolean isRedefining() {
        return REDEFINING.get();
    }

    /**
     * Redefines all classes in one call, which HotSpot applies atomically. Everything that the JVM throws for a refused
     * redefinition gives a failed result, also the {@link InternalError} that it throws for a JVMTI error without an
     * exception of its own.
     *
     * @param definitions the new bytes of each class
     * @return the result of the redefinition
     */
    public static Result redefine(Map<Class<?>, byte[]> definitions) {
        if (definitions.isEmpty()) {
            return Result.success("Nothing to redefine");
        }

        var instrumentation = TridentInstrumentation.get();
        if (instrumentation == null) {
            return Result.failure("The Atlantis agent is not loaded", null);
        }

        if (!instrumentation.isRedefineClassesSupported()) {
            return Result.failure("The JVM cannot redefine classes", null);
        }

        var array = definitions.entrySet().stream()
                .map(entry -> new ClassDefinition(entry.getKey(), entry.getValue()))
                .toArray(ClassDefinition[]::new);
        REDEFINING.set(true);
        try {
            instrumentation.redefineClasses(array);
            return Result.success("Redefined " + array.length + " class(es)");
        } catch (Exception | LinkageError | InternalError e) {
            return Result.failure("Could not redefine " + array.length + " class(es): " + e, e);
        } finally {
            REDEFINING.remove();
        }
    }

    /**
     * Finds the jar that holds Atlantis' classes, which is also the agent jar.
     *
     * @return the path of Atlantis' jar, or {@code null} if Atlantis does not run from a plain jar file, such as in a
     *     development environment
     */
    public static @Nullable Path ownJar() {
        try {
            var source = TridentInstrumentation.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return null;
            }
            return TridentInstrumentation.jarOf(source.getLocation());
        } catch (SecurityException e) {
            return null;
        }
    }

    /**
     * Gets the path of a jar file from a code source location. It knows {@code file:}, {@code jar:file:} and
     * NeoForge's {@code union:} locations.
     *
     * @param location the code source location
     * @return the path of the jar file, or {@code null} if the location is not a jar file
     */
    static @Nullable Path jarOf(URL location) {
        var text = location.toString();
        if (text.startsWith("jar:")) {
            text = text.substring(4);
        }

        if (text.startsWith("union:")) {
            text = "file:" + text.substring(6);
        }

        for (var separator : new String[] {"!/", "%23", "#"}) {
            var index = text.indexOf(separator);
            if (index >= 0) {
                text = text.substring(0, index);
            }
        }

        if (!text.startsWith("file:")) {
            return null;
        }

        try {
            var path = Path.of(new URI(text));
            return Files.isRegularFile(path) && path.toString().endsWith(".jar") ? path : null;
        } catch (URISyntaxException | IllegalArgumentException | SecurityException e) {
            return null;
        }
    }

    /**
     * Loads the agent from Atlantis' own jar through a dynamic attach, if it is not loaded yet.
     *
     * @param timeout how long to wait for the attach process
     * @return the result of the attach
     * @see #attach(Path, Duration)
     */
    public static Result attach(Duration timeout) {
        if (TridentInstrumentation.get() != null) {
            return Result.success("The Atlantis agent is already loaded");
        }

        var jar = TridentInstrumentation.ownJar();
        if (jar == null) {
            return Result.failure("Could not find Atlantis' jar file. Launch with -javaagent instead", null);
        }

        return TridentInstrumentation.attach(jar, timeout);
    }

    /**
     * Loads the agent from the jar through a dynamic attach, if it is not loaded yet. An external Java process does
     * the attach, so {@code -Djdk.attach.allowAttachSelf=true} is not necessary. The JVM prints a warning for
     * dynamically loaded agents (JEP 451), and later JDKs refuse them without {@code -XX:+EnableDynamicAgentLoading}.
     *
     * @param agentJar the jar that holds the agent classes and the agent manifest entries
     * @param timeout how long to wait for the attach process
     * @return the result of the attach
     */
    public static Result attach(Path agentJar, Duration timeout) {
        if (TridentInstrumentation.get() != null) {
            return Result.success("The Atlantis agent is already loaded");
        }

        TridentLogger.warn("Loading the Atlantis agent through a dynamic attach. The JVM warns about this (JEP 451). "
                + "Add -javaagent:{} to the JVM arguments to load the agent at launch instead", agentJar);
        var windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        var java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        var jar = agentJar.toAbsolutePath().toString();
        var pid = String.valueOf(ProcessHandle.current().pid());
        try {
            var process = new ProcessBuilder(java.toString(), "-cp", jar, ATTACHER_CLASS, pid, jar)
                    .redirectErrorStream(true)
                    .start();
            var output = new ByteArrayOutputStream();
            var reader = Thread.ofVirtual().start(() -> TridentInstrumentation.copy(process.getInputStream(), output));
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return Result.failure("The attach process did not finish in " + timeout.toSeconds() + "s", null);
            }

            reader.join(1000L);
            var message = output.toString(StandardCharsets.UTF_8).strip();
            if (process.exitValue() != 0) {
                return Result.failure("The attach process failed with exit code " + process.exitValue()
                        + (message.isEmpty() ? "" : ": " + message), null);
            }
        } catch (IOException e) {
            return Result.failure("Could not start the attach process: " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failure("Interrupted while waiting for the attach process", e);
        }

        return TridentInstrumentation.get() != null
                ? Result.success("Loaded the Atlantis agent through a dynamic attach")
                : Result.failure("The attach process finished, but the agent is not visible from the system class loader", null);
    }

    /**
     * Copies the stream into the output until it ends.
     *
     * @param input the stream to read
     * @param output the output to write to
     */
    private static void copy(InputStream input, ByteArrayOutputStream output) {
        try (input) {
            input.transferTo(output);
        } catch (IOException ignored) {
        }
    }

    /**
     * Holds what the JVM and the agent allow Trident to change.
     *
     * @param agent {@code true} if the agent is loaded
     * @param redefine {@code true} if the agent can redefine classes
     * @param retransform {@code true} if the agent can retransform classes
     * @param enhancedRedefinition {@code true} if the JVM allows schema changes on redefinition (JBR with
     *     {@code -XX:+AllowEnhancedClassRedefinition})
     */
    public record Capabilities(boolean agent, boolean redefine, boolean retransform, boolean enhancedRedefinition) {

        /**
         * @return {@code true} if the agent is loaded and can redefine classes
         */
        public boolean canRedefine() {
            return this.agent && this.redefine;
        }

        /**
         * @return {@code true} if the agent can redefine classes and the JVM allows schema changes
         */
        public boolean canChangeSchema() {
            return this.canRedefine() && this.enhancedRedefinition;
        }
    }

    /**
     * Holds the result of an attach or a redefinition.
     *
     * @param success {@code true} if the operation succeeded
     * @param message a message that describes the result
     * @param error the error that caused the failure, or {@code null}
     */
    public record Result(boolean success, String message, @Nullable Throwable error) {

        /**
         * Makes a successful result.
         *
         * @param message a message that describes the result
         * @return the result
         */
        public static Result success(String message) {
            return new Result(true, message, null);
        }

        /**
         * Makes a failed result.
         *
         * @param message a message that describes the failure
         * @param error the error that caused the failure, or {@code null}
         * @return the result
         */
        public static Result failure(String message, @Nullable Throwable error) {
            return new Result(false, message, error);
        }
    }
}

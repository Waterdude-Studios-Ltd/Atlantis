package de.waterdu.atlantis.agent;

import java.lang.instrument.Instrumentation;

/**
 * Receives the {@link Instrumentation} of the JVM when Atlantis' jar is loaded as a Java agent, either with
 * {@code -javaagent} or through a dynamic attach. The system class loader loads this class, not the mod loader, so it
 * must not touch Minecraft or Atlantis classes. Mod code reads {@link #instrumentation} reflectively from the copy in
 * the system class loader.
 */
public final class AtlantisAgent {

    /**
     * The instrumentation that the JVM gave to the agent, or {@code null} if the agent is not loaded.
     */
    public static volatile Instrumentation instrumentation;

    /**
     * Prevents instances. This class must not use Atlantis' {@code ExceptionUtils}.
     */
    private AtlantisAgent() {
        throw new UnsupportedOperationException("Cannot instantiate this class");
    }

    /**
     * Stores the instrumentation when the agent is loaded with {@code -javaagent} at launch.
     *
     * @param args the agent arguments, which are not used
     * @param inst the instrumentation of the JVM
     */
    public static void premain(String args, Instrumentation inst) {
        instrumentation = inst;
    }

    /**
     * Stores the instrumentation when the agent is loaded through a dynamic attach.
     *
     * @param args the agent arguments, which are not used
     * @param inst the instrumentation of the JVM
     */
    public static void agentmain(String args, Instrumentation inst) {
        instrumentation = inst;
    }
}

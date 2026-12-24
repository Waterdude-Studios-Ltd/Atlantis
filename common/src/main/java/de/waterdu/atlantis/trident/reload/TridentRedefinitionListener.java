package de.waterdu.atlantis.trident.reload;

import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.TridentLogger;
import org.jspecify.annotations.Nullable;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.function.Consumer;

/**
 * Notices redefinitions of addon classes, such as the HotSwap of an IDE debugger over JDWP or Trident's own
 * redefinitions, and gives them to a callback. It never changes the bytes of a class.
 */
public final class TridentRedefinitionListener implements ClassFileTransformer {

    private static final TridentRedefinitionListener INSTANCE = new TridentRedefinitionListener();

    private static volatile @Nullable Consumer<Redefinition> callback;
    private static volatile @Nullable Instrumentation installed;

    /**
     * Makes the listener. Use {@link #install()} to register the one instance.
     */
    private TridentRedefinitionListener() {}

    /**
     * Registers the listener with the instrumentation of the Atlantis agent. It does nothing if the agent is not
     * loaded or the listener is already registered.
     *
     * @return {@code true} if the listener is registered after this call
     */
    public static synchronized boolean install() {
        if (installed != null) {
            return true;
        }

        var instrumentation = TridentInstrumentation.get();
        if (instrumentation == null) {
            return false;
        }

        instrumentation.addTransformer(INSTANCE, false);
        installed = instrumentation;

        return true;
    }

    /**
     * Removes the listener from the instrumentation of the Atlantis agent, if it is registered.
     */
    public static synchronized void uninstall() {
        var instrumentation = installed;
        if (instrumentation != null) {
            instrumentation.removeTransformer(INSTANCE);
            installed = null;
        }
    }

    /**
     * @return {@code true} if the listener is registered
     */
    public static boolean isInstalled() {
        return installed != null;
    }

    /**
     * Sets the callback that receives each redefinition of an addon class. It replaces the callback that was set
     * before.
     *
     * @param consumer the callback, or {@code null} to remove it
     */
    public static void setCallback(@Nullable Consumer<Redefinition> consumer) {
        callback = consumer;
    }

    /**
     * Gives a redefinition of an addon class to the callback. It never throws and never changes the bytes.
     *
     * @param loader the class loader of the class
     * @param className the internal name of the class, with {@code /} as separator
     * @param classBeingRedefined the class that is redefined or retransformed, or {@code null} if the class loads
     * @param protectionDomain the protection domain of the class
     * @param classfileBuffer the new bytes of the class
     * @return {@code null}, so that the bytes stay the same
     */
    @Override
    public byte @Nullable [] transform(@Nullable ClassLoader loader, @Nullable String className,
                                       @Nullable Class<?> classBeingRedefined,
                                       @Nullable ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        try {
            var consumer = callback;
            if (consumer == null || classBeingRedefined == null || className == null) {
                return null;
            }

            var name = className.replace('/', '.');
            var owner = AddonOwnership.ownerOf(name);
            if (owner != null) {
                consumer.accept(new Redefinition(name, owner, classfileBuffer.clone(),
                        !TridentInstrumentation.isRedefining()));
            }
        } catch (Throwable t) {
            try {
                TridentLogger.error("Could not handle the redefinition of " + className, t);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * Holds a redefinition of an addon class.
     *
     * @param className the binary name of the class
     * @param owner the ID of the addon that owns the class
     * @param newBytes a copy of the new bytes of the class
     * @param external {@code true} if the redefinition does not come from
     *     {@link TridentInstrumentation#redefine(java.util.Map)}, for example from an IDE debugger
     */
    public record Redefinition(String className, String owner, byte[] newBytes, boolean external) {}
}

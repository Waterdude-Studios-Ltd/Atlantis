package de.waterdu.atlantis.mod.impl.neoforge;

import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.modlauncher.TransformingClassLoader;
import cpw.mods.modlauncher.api.ITransformerActivity;
import de.waterdu.atlantis.trident.TineMixinReloader;
import de.waterdu.atlantis.trident.TridentInstrumentation;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassWriter;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.MixinService;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Builds the bytes of a loaded mixin target again with the pipeline of ModLauncher, without defining the class.
 * <p>
 * If the Atlantis agent is loaded, it opens {@code cpw.mods.cl} to Atlantis and calls the protected
 * {@code ModuleClassLoader.getMaybeTransformedClassBytes(name, "classloading")} of the
 * {@link TransformingClassLoader}. That runs the same transformers and launch plugins (access transformers, the enum
 * extender, the dist cleaner, coremods and Mixin) in the same order as a normal class load. Otherwise, it reads the
 * class through the bytecode provider of Mixin, which runs the pipeline with the reason {@code mixin} (every
 * transformer except Mixin), and then applies the current mixins with the active Mixin transformer. In this fallback,
 * launch plugins of the {@code AFTER} phase (the dist cleaner) can run before Mixin instead of after it.
 * <p>
 * Tested with FML 4.0.45, ModLauncher 11.0.5, SecureJarHandler 3.0.8 and {@code sponge-mixin} 0.16.4 (Mixin 0.8.7).
 */
public final class NeoForgeMixinTargets {

    private static final String TESTED = "ModLauncher 11.0.5 and SecureJarHandler 3.0.8 with Mixin 0.8.7";
    private static final String CLASS_LOADER_PACKAGE = "cpw.mods.cl";
    private static final String TRANSFORM_METHOD = "getMaybeTransformedClassBytes";

    private static volatile @Nullable Optional<MethodHandle> transformedBytes;

    private NeoForgeMixinTargets() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Builds the bytes of a loaded target from its original bytes, through the transformers of ModLauncher and the
     * current mixins. It defines no class.
     *
     * @param className the binary name of the target
     * @return the new bytes of the target
     * @throws IllegalStateException if the target is not loaded by the transforming class loader, or ModLauncher or
     *     Mixin cannot build its bytes
     */
    public static byte[] retransform(String className) {
        var name = className.replace('/', '.');
        try {
            if (!(NeoForgeMixinTargets.class.getClassLoader() instanceof TransformingClassLoader loader)) {
                throw new IllegalStateException("Atlantis is not loaded by ModLauncher's TransformingClassLoader");
            }

            if (loader.getLoadedClass(name) == null) {
                throw new IllegalStateException(name + " is not loaded by ModLauncher's TransformingClassLoader");
            }

            var handle = NeoForgeMixinTargets.transformedBytes();
            if (handle.isPresent()) {
                return (byte[]) handle.get().invoke(loader, name, ITransformerActivity.CLASSLOADING_REASON);
            }

            return NeoForgeMixinTargets.retransformWithMixin(loader, name);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Failed to transform " + name + " again on " + NeoForgeMixinTargets.versions() + " (tested with " + TESTED + "), " + TineMixinReloader.RESTART_REQUIRED + ": " + e, e);
        }
    }

    /**
     * Builds the bytes of a target with the bytecode provider of Mixin and the active Mixin transformer.
     *
     * @param loader the transforming class loader
     * @param name the binary name of the target
     * @return the new bytes of the target
     * @throws Exception if the bytes cannot be read or transformed
     */
    private static byte[] retransformWithMixin(TransformingClassLoader loader, String name) throws Exception {
        if (!(MixinEnvironment.getCurrentEnvironment().getActiveTransformer() instanceof IMixinTransformer transformer)) {
            throw new IllegalStateException("there is no active Mixin transformer");
        }

        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            var node = MixinService.getService().getBytecodeProvider().getClassNode(name, true);
            var writer = new ClassWriter(0);
            node.accept(writer);
            return transformer.transformClassBytes(name, name, writer.toByteArray());
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /**
     * Finds the protected {@code getMaybeTransformedClassBytes} method of {@link ModuleClassLoader} on the first call.
     * It needs the Atlantis agent, to open {@code cpw.mods.cl} to the module of Atlantis.
     *
     * @return the handle of the method, or an empty optional if the agent is not loaded or the method cannot be
     *     accessed
     */
    private static Optional<MethodHandle> transformedBytes() {
        var current = transformedBytes;
        if (current == null) {
            synchronized (NeoForgeMixinTargets.class) {
                current = transformedBytes;
                if (current == null) {
                    current = NeoForgeMixinTargets.findTransformedBytes();
                    transformedBytes = current;
                }
            }
        }

        return current;
    }

    /**
     * Opens {@code cpw.mods.cl} to the module of Atlantis with the agent, and finds the protected
     * {@code getMaybeTransformedClassBytes} method of {@link ModuleClassLoader}.
     *
     * @return the handle of the method, or an empty optional if the agent is not loaded or the method cannot be
     *     accessed
     */
    private static Optional<MethodHandle> findTransformedBytes() {
        var instrumentation = TridentInstrumentation.get();
        if (instrumentation.isEmpty()) {
            return Optional.empty();
        }

        try {
            var module = ModuleClassLoader.class.getModule();
            var atlantis = NeoForgeMixinTargets.class.getModule();
            if (module.isNamed() && !module.isOpen(CLASS_LOADER_PACKAGE, atlantis)) {
                instrumentation.get().redefineModule(module, Set.of(), Map.of(), Map.of(CLASS_LOADER_PACKAGE, Set.of(atlantis)), Set.of(), Map.of());
            }

            var lookup = MethodHandles.privateLookupIn(ModuleClassLoader.class, MethodHandles.lookup());
            return Optional.of(lookup.findVirtual(ModuleClassLoader.class, TRANSFORM_METHOD, MethodType.methodType(byte[].class, String.class, String.class)));
        } catch (ReflectiveOperationException | RuntimeException e) {
            TridentLogger.warn("Failed to access ModuleClassLoader.{}, mixin targets are built through Mixin's bytecode provider instead: {}", TRANSFORM_METHOD, e.toString());
            return Optional.empty();
        }
    }

    /**
     * @return the versions of ModLauncher, SecureJarHandler and Mixin at runtime
     */
    private static String versions() {
        return "ModLauncher " + NeoForgeMixinTargets.version(TransformingClassLoader.class) + " and SecureJarHandler " + NeoForgeMixinTargets.version(ModuleClassLoader.class) + " with Mixin " + MixinEnvironment.getCurrentEnvironment().getVersion();
    }

    /**
     * Reads the version of the module or jar of a class.
     *
     * @param type the class
     * @return the version, or {@code ?} if it is unknown
     */
    private static String version(Class<?> type) {
        var descriptor = type.getModule().getDescriptor();
        if (descriptor != null && descriptor.rawVersion().isPresent()) {
            return descriptor.rawVersion().get();
        }

        var version = type.getPackage().getImplementationVersion();
        return version != null ? version : "?";
    }
}

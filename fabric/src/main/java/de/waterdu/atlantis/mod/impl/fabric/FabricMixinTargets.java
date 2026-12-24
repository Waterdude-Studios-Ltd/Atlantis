package de.waterdu.atlantis.mod.impl.fabric;

import de.waterdu.atlantis.trident.mixin.AddonMixinReloader;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

/**
 * Builds the bytes of a loaded mixin target again with the pipeline of Knot, in the same way as
 * {@code KnotClassDelegate.getPostMixinClassByteArray}: the bytes before Mixin (raw bytes, the entrypoint patches and
 * the access wideners) from {@code FabricLauncher.getClassByteArray(name, true)}, then the active Mixin transformer
 * with the current mixins.
 * <p>
 * Tested with Fabric Loader 0.17.2 and {@code sponge-mixin} 0.16.3 (Mixin 0.8.7).
 */
public final class FabricMixinTargets {

    private static final String TESTED = "Fabric Loader 0.17.2 with Mixin 0.8.7";

    private FabricMixinTargets() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Builds the bytes of a loaded target from its bytes before Mixin, with the current mixins. It defines no class.
     *
     * @param className the binary name of the target
     * @return the new bytes of the target
     * @throws IllegalStateException if the target is not loaded by Knot, or Knot or Mixin cannot build its bytes
     */
    public static byte[] retransform(String className) {
        var name = className.replace('/', '.');
        try {
            var launcher = FabricLauncherBase.getLauncher();
            if (launcher == null) {
                throw new IllegalStateException("there is no Fabric launcher");
            }

            if (!launcher.isClassLoaded(name)) {
                throw new IllegalStateException(name + " is not loaded by Knot");
            }

            var bytes = launcher.getClassByteArray(name, true);
            if (bytes == null) {
                throw new IllegalStateException("Knot has no bytes for " + name);
            }

            if (!(MixinEnvironment.getCurrentEnvironment().getActiveTransformer() instanceof IMixinTransformer transformer)) {
                throw new IllegalStateException("there is no active Mixin transformer");
            }

            return transformer.transformClassBytes(name, name, bytes);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Failed to transform " + name + " again on " + FabricMixinTargets.versions() + " (tested with " + TESTED + "), " + AddonMixinReloader.RESTART_REQUIRED + ": " + e, e);
        }
    }

    /**
     * @return the versions of Fabric Loader and Mixin at runtime
     */
    private static String versions() {
        var loader = FabricLoader.getInstance().getModContainer("fabricloader").map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("?");
        return "Fabric Loader " + loader + " with Mixin " + MixinEnvironment.getCurrentEnvironment().getVersion();
    }
}

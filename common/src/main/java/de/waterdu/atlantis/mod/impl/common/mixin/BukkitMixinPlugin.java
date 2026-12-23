package de.waterdu.atlantis.mod.impl.common.mixin;

import de.waterdu.atlantis.AtlantisLogger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * Leaves out the mixins of {@code atlantis.bukkit.mixins.json} on a server without CraftBukkit, where Mixin would log a
 * warning for each target that does not exist. It asks the bytecode provider of Mixin, which also gives Mixin the target,
 * so a mixin that Mixin can apply is never left out. It works on both loaders and loads no class of the game.
 */
public final class BukkitMixinPlugin implements IMixinConfigPlugin {

    private static final String BUKKIT = "org.bukkit.Bukkit";

    /**
     * Creates the plugin. Mixin does this when it reads the config.
     */
    public BukkitMixinPlugin() {}

    /**
     * Does nothing.
     *
     * @param mixinPackage the mixin package of the config
     */
    @Override
    public void onLoad(String mixinPackage) {}

    /**
     * @return {@code null}, because the config has no reference map
     */
    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    /**
     * Checks that the target exists, with {@link #accept}.
     *
     * @param targetClassName the name of the target class
     * @param mixinClassName the name of the mixin class
     * @return {@code true} to apply the mixin
     */
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return BukkitMixinPlugin.accept(targetClassName, name -> MixinService.getService().getBytecodeProvider().getClassNode(name, true));
    }

    /**
     * Decides if a mixin applies. If the target does not exist on a server with Bukkit, it logs an error, because plugins
     * can then unload runtime levels.
     *
     * @param target the name of the target class, with dots
     * @param classes reads the classes
     * @return {@code true} to apply the mixin
     */
    static boolean accept(String target, ClassSource classes) {
        if (BukkitMixinPlugin.exists(target, classes)) {
            return true;
        }

        if (BukkitMixinPlugin.exists(BUKKIT, classes)) {
            AtlantisLogger.error("The guard for runtime levels is off, because this server has Bukkit but not {}. A plugin that unloads a runtime level with Bukkit.unloadWorld can break it!", target);
        }

        return false;
    }

    /**
     * Checks if a class exists. A class that cannot be read counts as one that exists, so that Mixin reports the problem.
     *
     * @param name the name of the class, with dots
     * @param classes reads the classes
     * @return {@code false} if the class does not exist
     */
    static boolean exists(String name, ClassSource classes) {
        try {
            classes.read(name);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        } catch (IOException | RuntimeException e) {
            return true;
        }
    }

    /**
     * Does nothing.
     *
     * @param myTargets the targets of this config
     * @param otherTargets the targets of other configs
     */
    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    /**
     * @return {@code null}, because the config lists all mixins
     */
    @Override
    public @Nullable List<String> getMixins() {
        return null;
    }

    /**
     * Does nothing.
     *
     * @param targetClassName the name of the target class
     * @param targetClass the target class
     * @param mixinClassName the name of the mixin class
     * @param mixinInfo the mixin
     */
    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    /**
     * Does nothing.
     *
     * @param targetClassName the name of the target class
     * @param targetClass the target class
     * @param mixinClassName the name of the mixin class
     * @param mixinInfo the mixin
     */
    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    /**
     * Reads the bytecode of classes without loading them.
     */
    @FunctionalInterface
    interface ClassSource {

        /**
         * Reads a class.
         *
         * @param name the name of the class, with dots
         * @return the class
         * @throws ClassNotFoundException if the class does not exist
         * @throws IOException if the class cannot be read
         */
        ClassNode read(String name) throws ClassNotFoundException, IOException;
    }
}

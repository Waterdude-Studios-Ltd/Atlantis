package de.waterdu.tridentearly;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * The mixin config plugin of the early fixture addon. It marks that Mixin, or the gate of Atlantis on NeoForge, gave it
 * the calls of its config.
 */
public final class EarlyFixturePlugin implements IMixinConfigPlugin {

    /**
     * Sets the system property {@code atlantis.test.early_plugin} to {@code true}.
     *
     * @param mixinPackage the mixin package of the config
     */
    @Override
    public void onLoad(String mixinPackage) {
        System.setProperty("atlantis.test.early_plugin", "true");
    }

    /**
     * @return {@code null}, so the config uses no reference map
     */
    @Override
    public String getRefMapperConfig() {
        return null;
    }

    /**
     * Applies every mixin but {@code DeclinedMixin}.
     *
     * @param targetClassName the name of the target class
     * @param mixinClassName the name of the mixin class
     * @return {@code false} for {@code DeclinedMixin}
     */
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return !mixinClassName.endsWith(".DeclinedMixin");
    }

    /**
     * Does nothing.
     *
     * @param myTargets the targets of the config
     * @param otherTargets the targets of the other configs
     */
    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    /**
     * @return {@code null}, so the config has no more mixins
     */
    @Override
    public List<String> getMixins() {
        return null;
    }

    /**
     * Does nothing.
     *
     * @param targetClassName the name of the target class
     * @param targetClass the target class
     * @param mixinClassName the name of the mixin class
     * @param mixinInfo the info of the mixin
     */
    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    /**
     * Does nothing.
     *
     * @param targetClassName the name of the target class
     * @param targetClass the target class
     * @param mixinClassName the name of the mixin class
     * @param mixinInfo the info of the mixin
     */
    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}

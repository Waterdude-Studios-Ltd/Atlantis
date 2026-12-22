package de.waterdu.tridentmixins;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * The mixin config plugin of the mixin fixture addon. It declines the mixin {@code DeclinedMixin}, as a plugin does for
 * a mod that is not installed, and adds the mixin {@code PluginMixin}, which the config does not list.
 */
public final class MixinFixturePlugin implements IMixinConfigPlugin {

    /**
     * Does nothing.
     *
     * @param mixinPackage the mixin package of the config
     */
    @Override
    public void onLoad(String mixinPackage) {
    }

    /**
     * @return {@code null}, so the config uses no reference map
     */
    @Override
    public String getRefMapperConfig() {
        return null;
    }

    /**
     * Declines one mixin.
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
     * @return the mixin that the config does not list
     */
    @Override
    public List<String> getMixins() {
        return List.of("PluginMixin");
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

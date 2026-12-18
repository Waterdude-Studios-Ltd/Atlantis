package de.waterdu.atlantis.locator;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.MixinEnvironment.CompatibilityLevel;
import org.spongepowered.asm.mixin.MixinEnvironment.Feature;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The parts of the running Mixin that tell if Mixin can create a copied config without an error.
 *
 * @param version the version of the running Mixin, such as {@code 0.8.7}, or {@code null} if it is not known
 * @param features the names of the features of Mixin that are active
 * @param compatibility the compatibility level of Mixin
 */
record RunningMixin(@Nullable String version, Set<String> features, CompatibilityLevel compatibility) {

    /**
     * Reads the running Mixin. FML starts Mixin before it runs the locators, so the values are those that Mixin uses
     * when FML registers the copies.
     * <p>
     * Checked against sponge-mixin 0.16.4 (Mixin 0.8.7): {@code MixinConfig.checkVersion} compares {@code minVersion}
     * with {@link MixinEnvironment#getVersion()}, {@code MixinConfig.checkFeatures} asks
     * {@link Feature#isActive(String)}, and {@code MixinConfig.initCompatibilityLevel} starts from
     * {@link MixinEnvironment#getCompatibilityLevel()}. The packages of these classes are exported, and the service
     * layer of FML can see Mixin.
     *
     * @return the running Mixin
     */
    static RunningMixin current() {
        var features = new LinkedHashSet<String>();
        for (var feature : Feature.values()) {
            if (feature.isEnabled()) {
                features.add(feature.name());
            }
        }
        return new RunningMixin(MixinEnvironment.getCurrentEnvironment().getVersion(), Set.copyOf(features), MixinEnvironment.getCompatibilityLevel());
    }
}

package de.waterdu.atlantis.locator;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.MixinEnvironment.CompatibilityLevel;
import org.spongepowered.asm.mixin.MixinEnvironment.Feature;
import org.spongepowered.asm.util.JavaVersion;
import org.spongepowered.asm.util.asm.ASM;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * The parts of the running Mixin that tell if Mixin can create a copied config without an error.
 *
 * @param version the version of the running Mixin, such as {@code 0.8.7}, or {@code null} if it is not known
 * @param features the names of the features of Mixin that are active
 * @param compatibility the compatibility level of Mixin
 * @param supported the compatibility levels that Mixin can change to in this process
 */
record RunningMixin(@Nullable String version, Set<String> features, CompatibilityLevel compatibility, Set<CompatibilityLevel> supported) {

    private static final Map<String, Requirement> REQUIREMENTS = Map.ofEntries(
            Map.entry("JAVA_6", new Requirement(0, 0, 0, 0)),
            Map.entry("JAVA_7", new Requirement(1.7, 0, 0, 0)),
            Map.entry("JAVA_8", new Requirement(1.8, 0, 0, 0)),
            Map.entry("JAVA_9", new Requirement(9, 6, 0, 0)),
            Map.entry("JAVA_10", new Requirement(10, 6, 1, 0)),
            Map.entry("JAVA_11", new Requirement(11, 7, 0, 0)),
            Map.entry("JAVA_12", new Requirement(12, 7, 0, 0)),
            Map.entry("JAVA_13", new Requirement(13, 7, 0, 0)),
            Map.entry("JAVA_14", new Requirement(14, 8, 0, 0)),
            Map.entry("JAVA_15", new Requirement(15, 9, 0, 0)),
            Map.entry("JAVA_16", new Requirement(16, 9, 0, 0)),
            Map.entry("JAVA_17", new Requirement(17, 9, 1, 0)),
            Map.entry("JAVA_18", new Requirement(18, 9, 2, 0)),
            Map.entry("JAVA_19", new Requirement(19, 9, 3, 0)),
            Map.entry("JAVA_20", new Requirement(20, 9, 4, 0)),
            Map.entry("JAVA_21", new Requirement(21, 9, 5, 0)),
            Map.entry("JAVA_22", new Requirement(22, 9, 6, 0)),
            Map.entry("JAVA_23", new Requirement(23, 9, 7, 0)),
            Map.entry("JAVA_24", new Requirement(24, 9, 7, 1)),
            Map.entry("JAVA_25", new Requirement(25, 9, 8, 0))
    );

    /**
     * Reads the running Mixin. FML starts Mixin before it runs the locators, so the values are those that Mixin uses
     * when FML registers the copies.
     * <p>
     * Checked against sponge-mixin 0.16.4 (Mixin 0.8.7): {@code MixinConfig.checkVersion} compares {@code minVersion}
     * with {@link MixinEnvironment#getVersion()}, {@code MixinConfig.checkFeatures} asks
     * {@link Feature#isActive(String)}, and {@code MixinConfig.initCompatibilityLevel} starts from
     * {@link MixinEnvironment#getCompatibilityLevel()}. The supported levels come from {@link JavaVersion#current()}
     * and {@link ASM#isAtLeastVersion(int, int, int)}, as in {@code CompatibilityLevel.isSupported}. The packages of
     * these classes are exported, and the service layer of FML can see Mixin.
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

        var supported = EnumSet.noneOf(CompatibilityLevel.class);
        for (var level : CompatibilityLevel.values()) {
            if (RunningMixin.isSupported(level.name(), JavaVersion.current(), ASM::isAtLeastVersion)) {
                supported.add(level);
            }
        }
        return new RunningMixin(MixinEnvironment.getCurrentEnvironment().getVersion(), Set.copyOf(features), MixinEnvironment.getCompatibilityLevel(), Set.copyOf(supported));
    }

    /**
     * Checks if Mixin can change to a compatibility level in a process. A level that is not known here is not
     * supported.
     * <p>
     * Pinned to sponge-mixin 0.16.4 (Mixin 0.8.7): {@code CompatibilityLevel.isSupported} is private to Mixin, so this
     * repeats it. Each level {@code JAVA_n} needs Java {@code n} or later, and from {@code JAVA_9} an ASM version.
     * {@code MixinEnvironment.setCompatibilityLevel}, which {@code MixinConfig.initCompatibilityLevel} calls, throws
     * an {@code IllegalArgumentException} for a level above the current level that is not supported.
     *
     * @param level the name of the level, such as {@code JAVA_21}
     * @param java the Java version as Mixin reads it, such as {@code 21.0} or {@code 1.8}
     * @param asm checks the version of ASM
     * @return {@code true} if Mixin can change to the level
     */
    static boolean isSupported(String level, double java, AsmCheck asm) {
        var requirement = REQUIREMENTS.get(level);
        return requirement != null && java >= requirement.java() && asm.isAtLeast(requirement.asmMajor(), requirement.asmMinor(), requirement.asmPatch());
    }

    /**
     * Checks the version of ASM that Mixin uses.
     */
    @FunctionalInterface
    interface AsmCheck {

        /**
         * Checks if ASM has a version.
         *
         * @param major the major version
         * @param minor the minor version
         * @param patch the patch version
         * @return {@code true} if the version of ASM is the given version or later
         */
        boolean isAtLeast(int major, int minor, int patch);
    }

    /**
     * What a compatibility level needs from the process.
     *
     * @param java the lowest Java version
     * @param asmMajor the lowest major version of ASM
     * @param asmMinor the lowest minor version of ASM
     * @param asmPatch the lowest patch version of ASM
     */
    private record Requirement(double java, int asmMajor, int asmMinor, int asmPatch) {
    }
}

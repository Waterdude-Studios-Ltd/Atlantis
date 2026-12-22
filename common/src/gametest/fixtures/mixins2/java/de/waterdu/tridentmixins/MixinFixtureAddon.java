package de.waterdu.tridentmixins;

import de.waterdu.atlantis.trident.Addon;

/**
 * The mixin fixture addon of the Trident GameTests, version 2.
 */
@Addon
public final class MixinFixtureAddon {

    /**
     * Prevents instantiation.
     */
    private MixinFixtureAddon() {}

    /**
     * Does nothing.
     */
    @Addon.Setup
    static void setup() {
    }

    /**
     * @return the version of the code that runs
     */
    public static int version() {
        return AddedClass.version();
    }
}

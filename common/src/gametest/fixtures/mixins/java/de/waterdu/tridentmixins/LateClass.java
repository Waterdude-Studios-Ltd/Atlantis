package de.waterdu.tridentmixins;

/**
 * A class that nothing loads until a GameTest asks a mixin handler for it, also after the addon was unloaded.
 */
public final class LateClass {

    /**
     * Prevents instantiation.
     */
    private LateClass() {}

    /**
     * Sets the system property {@code atlantis.test.mixins.late} to {@code loaded}.
     */
    public static void mark() {
        System.setProperty("atlantis.test.mixins.late", "loaded");
    }
}

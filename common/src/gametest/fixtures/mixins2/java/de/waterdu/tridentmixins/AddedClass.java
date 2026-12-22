package de.waterdu.tridentmixins;

/**
 * A class that the first version of the addon does not have.
 */
final class AddedClass {

    /**
     * Prevents instantiation.
     */
    private AddedClass() {}

    /**
     * @return the version of the code that runs
     */
    static int version() {
        return 2;
    }
}

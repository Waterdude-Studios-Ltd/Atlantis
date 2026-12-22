package de.waterdu.tridentfailedmiddle;

import de.waterdu.atlantis.trident.Addon;
import de.waterdu.tridentfailedlibrary.FailedLibrary;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * The main class of a fixture addon between the library that fails and the addon with the level. It registers nothing.
 */
@Addon
public final class FailedMiddle {

    private static @Nullable String prefix;

    /**
     * Prevents instantiation.
     */
    private FailedMiddle() {}

    /**
     * Sets the prefix of the level.
     */
    @Addon.Setup
    static void setup() {
        prefix = "middle_";
    }

    /**
     * Clears the prefix of the level.
     */
    @Addon.Teardown
    static void teardown() {
        prefix = null;
    }

    /**
     * @return the prefix and the name of the level from the library
     */
    public static String levelName() {
        return Objects.requireNonNull(prefix, "the middle addon is torn down") + FailedLibrary.levelName();
    }
}

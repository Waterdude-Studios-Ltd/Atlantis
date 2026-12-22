package de.waterdu.tridentfailedlibrary;

import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.trident.Addon;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * The main class of a library fixture addon that registers nothing itself and whose setup fails when the game starts.
 * The content of an addon that depends on it through a third one needs its static state and its config.
 */
@Addon
public final class FailedLibrary {

    /**
     * The ID of the addon.
     */
    public static final String ID = "trident_failed_library";

    private static @Nullable String levelName;

    /**
     * Prevents instantiation.
     */
    private FailedLibrary() {}

    /**
     * Sets the name of the level, then throws.
     */
    @Addon.Setup
    static void setup() {
        levelName = "library_arena";
        throw new IllegalStateException("The setup of this library always fails, a GameTest checks the level of its dependent");
    }

    /**
     * Clears the name of the level.
     */
    @Addon.Teardown
    static void teardown() {
        levelName = null;
    }

    /**
     * @return the name of the level
     * @throws NullPointerException after the teardown
     */
    public static String levelName() {
        return Objects.requireNonNull(levelName, "the library is torn down");
    }

    /**
     * @return the number of block layers from the config
     */
    public static int layers() {
        return AtlantisConfigProxy.of(ID).get(LibrarySettings.class).layers();
    }
}

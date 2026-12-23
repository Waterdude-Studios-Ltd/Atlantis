package de.waterdu.atlantis.occasion.guide;

import de.waterdu.atlantis.util.level.LevelPosition;

/**
 * The arenas of {@link MyAddon}.
 */
final class Arenas {

    /**
     * Prevents instantiation.
     */
    private Arenas() {}

    /**
     * Reserves an arena.
     *
     * @param arena the name of the arena
     */
    static void reserve(String arena) {
        // noop
    }

    /**
     * Frees an arena.
     *
     * @param arena the name of the arena
     */
    static void release(String arena) {
        // noop
    }

    /**
     * Gets the start position of an arena.
     *
     * @param arena the name of the arena
     * @return the position
     */
    static LevelPosition position(String arena) {
        return LevelPosition.of("minecraft:overworld", 100, 70, 100);
    }

    /**
     * Opens the gates of an arena.
     *
     * @param arena the name of the arena
     */
    static void openGates(String arena) {
        // noop
    }
}

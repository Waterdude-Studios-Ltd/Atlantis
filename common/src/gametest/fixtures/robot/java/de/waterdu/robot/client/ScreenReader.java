package de.waterdu.robot.client;

import com.google.gson.JsonObject;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.Nullable;

/**
 * Reads the screens of a mod for the robot. The addon of the mod's reader adds it with {@link RobotEyes#add(ScreenReader)}.
 * Every method runs on the main thread.
 */
public interface ScreenReader {

    /**
     * Adds what the mod shows to the player.
     *
     * @param state the state of the client, in a world
     */
    void describe(JsonObject state);

    /**
     * Finds something on the open screen.
     *
     * @param screen the screen
     * @param thing the kind of the thing, such as {@code held item slot}
     * @param of the name that tells which one, such as {@code Pikachu}
     * @return its center, or {@code null} if this reader does not know the screen or the thing, or if it is not there
     *     or takes no click yet
     */
    @Nullable Spot find(Screen screen, String thing, String of);

    /**
     * A position on the screen.
     *
     * @param x the distance from the left, in GUI units
     * @param y the distance from the top, in GUI units
     */
    record Spot(double x, double y) {}
}

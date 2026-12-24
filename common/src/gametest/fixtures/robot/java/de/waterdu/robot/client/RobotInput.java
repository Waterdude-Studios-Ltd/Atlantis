package de.waterdu.robot.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Gives input to the game at the place where GLFW gives it: it calls the callbacks that the game set on its window. So a
 * click goes through {@code MouseHandler}, the hooks of the loader and every mod, as the click of a real mouse does. Only
 * the X server and GLFW itself are left out. Call it on the main thread.
 */
public final class RobotInput {

    private static final Set<Integer> HELD = new HashSet<>();

    private RobotInput() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Tells if the robot holds a key.
     *
     * @param key the GLFW key
     * @return {@code true} if it is down
     */
    public static boolean holds(int key) {
        return HELD.contains(key);
    }

    /**
     * Moves the pointer to a position of a screen.
     *
     * @param spot the position
     */
    static void moveTo(ScreenReader.Spot spot) {
        var window = RobotInput.window();
        RobotInput.move(spot.x() * window.getScreenWidth() / window.getGuiScaledWidth(), spot.y() * window.getScreenHeight() / window.getGuiScaledHeight());
    }

    /**
     * Moves the mouse by a distance, which turns the player when no screen is open.
     *
     * @param x the distance to the right, in pixels
     * @param y the distance down, in pixels
     */
    static void moveBy(double x, double y) {
        var mouse = Minecraft.getInstance().mouseHandler;
        RobotInput.move(mouse.xpos() + x, mouse.ypos() + y);
    }

    /**
     * Moves the pointer.
     *
     * @param x the position from the left, in pixels
     * @param y the position from the top, in pixels
     */
    private static void move(double x, double y) {
        var handle = RobotInput.window().getWindow();
        var callback = GLFW.glfwSetCursorPosCallback(handle, null);
        GLFW.glfwSetCursorPosCallback(handle, callback);
        if (callback != null) {
            callback.invoke(handle, x, y);
        }
    }

    /**
     * Presses or releases a mouse button.
     *
     * @param button the GLFW button
     * @param down {@code true} to press it
     */
    static void button(int button, boolean down) {
        var handle = RobotInput.window().getWindow();
        var callback = GLFW.glfwSetMouseButtonCallback(handle, null);
        GLFW.glfwSetMouseButtonCallback(handle, callback);
        if (callback != null) {
            callback.invoke(handle, button, down ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE, 0);
        }
    }

    /**
     * Presses or releases a key.
     *
     * @param key the GLFW key
     * @param down {@code true} to press it
     */
    static void key(int key, boolean down) {
        if (down) {
            HELD.add(key);
        } else {
            HELD.remove(key);
        }

        var handle = RobotInput.window().getWindow();
        var callback = GLFW.glfwSetKeyCallback(handle, null);
        GLFW.glfwSetKeyCallback(handle, callback);
        if (callback != null) {
            callback.invoke(handle, key, GLFW.glfwGetKeyScancode(key), down ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE, 0);
        }
    }

    /**
     * Releases every key that the robot holds.
     */
    static void releaseAll() {
        List.copyOf(HELD).forEach(key -> RobotInput.key(key, false));
    }

    /**
     * Types a text.
     *
     * @param text the text
     */
    static void type(String text) {
        var handle = RobotInput.window().getWindow();
        var callback = GLFW.glfwSetCharModsCallback(handle, null);
        GLFW.glfwSetCharModsCallback(handle, callback);
        if (callback != null) {
            text.codePoints().forEach(point -> callback.invoke(handle, point, 0));
        }
    }

    /**
     * Finds the key of a control, by the name that the controls screen shows.
     *
     * @param control the name, such as {@code Open/Close Inventory}
     * @return the GLFW key
     * @throws IllegalStateException if no control has the name, or if its key is not on the keyboard
     */
    static int keyOf(String control) {
        for (var mapping : Minecraft.getInstance().options.keyMappings) {
            if (Component.translatable(mapping.getName()).getString().equals(control)) {
                return RobotInput.key(mapping);
            }
        }
        throw new IllegalStateException("The controls screen has no '" + control + "'");
    }

    /**
     * Gets the key of a control.
     *
     * @param mapping the control
     * @return the GLFW key
     * @throws IllegalStateException if it is no key of the keyboard
     */
    static int key(KeyMapping mapping) {
        var key = InputConstants.getKey(mapping.saveString());
        if (key.getType() != InputConstants.Type.KEYSYM || key.getValue() < 0) {
            throw new IllegalStateException("'" + mapping.getName() + "' is on " + key.getName() + " and not on a key");
        }
        return key.getValue();
    }

    /**
     * @return the window of the game
     */
    private static Window window() {
        return Minecraft.getInstance().getWindow();
    }
}

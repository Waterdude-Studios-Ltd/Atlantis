package de.waterdu.robotpixelmon;

import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.util.java.ExceptionUtils;

/**
 * Lets the robot read the screens of Pixelmon. Everything is in the client part.
 */
@Addon
public final class RobotPixelmonAddon {

    private RobotPixelmonAddon() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }
}

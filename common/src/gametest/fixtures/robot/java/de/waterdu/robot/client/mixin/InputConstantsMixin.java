package de.waterdu.robot.client.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import de.waterdu.robot.client.RobotInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Tells the game that a key is down while the robot holds it. Screens ask GLFW directly for Shift and Control, and GLFW knows
 * only real keys.
 */
@Mixin(InputConstants.class)
public abstract class InputConstantsMixin {

    /**
     * Adds the keys that the robot holds.
     *
     * @param window the window
     * @param key the GLFW key
     * @param result takes {@code true} for a key that the robot holds
     */
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
    private static void robot$holdKeys(long window, int key, CallbackInfoReturnable<Boolean> result) {
        if (RobotInput.holds(key)) {
            result.setReturnValue(true);
        }
    }
}

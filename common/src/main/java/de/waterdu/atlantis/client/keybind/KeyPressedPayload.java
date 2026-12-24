package de.waterdu.atlantis.client.keybind;

import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.Minecraft;

/**
 * Holds the data of the press event of one key binding, {@link KeyBinding#event()}. It fires on the client main thread
 * at the end of the client tick, once for each click of the key since the last tick. A dedicated server never loads
 * this class.
 *
 * @param binding the key binding that the player pressed
 * @param minecraft the client
 */
public record KeyPressedPayload(KeyBinding binding, Minecraft minecraft) implements EventPayload {

    /**
     * @return the event of the key binding, {@link KeyBinding#event()}
     */
    @Override
    public Key<?> type() {
        return this.binding.event();
    }
}

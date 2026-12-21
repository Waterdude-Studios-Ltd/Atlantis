package de.waterdu.atlantis.client.event;

import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Holds the data of {@link UClientEvent#RENDER_HUD}, which fires each frame after the game draws its HUD, while a
 * level is loaded.
 *
 * @param graphics the graphics to draw with
 * @param deltaTracker the time since the last tick, for the partial tick
 * @param hidden {@code true} if the player hid the HUD, for example with F1. The event still fires; a listener that
 *     draws HUD elements should then draw nothing.
 */
public record RenderHudEventPayload(GuiGraphics graphics, DeltaTracker deltaTracker, boolean hidden) implements EventPayload {

    /**
     * @return {@link UClientEvent#RENDER_HUD}
     */
    @Override
    public Key<?> type() {
        return UClientEvent.RENDER_HUD;
    }
}

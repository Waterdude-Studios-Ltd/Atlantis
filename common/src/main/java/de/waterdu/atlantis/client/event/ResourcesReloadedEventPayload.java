package de.waterdu.atlantis.client.event;

import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Holds the data of {@link UClientEvent#RESOURCES_RELOADED}. It fires on the client main thread in the apply phase of
 * each reload of the client resources, after the reload listeners of the game, also at the first reload when the game
 * starts. Listeners that an addon adds in its {@code @Addon.Client} method get that first reload.
 *
 * @param resourceManager the resource manager with the new resources
 */
public record ResourcesReloadedEventPayload(ResourceManager resourceManager) implements EventPayload {

    /**
     * @return {@link UClientEvent#RESOURCES_RELOADED}
     */
    @Override
    public Key<?> type() {
        return UClientEvent.RESOURCES_RELOADED;
    }
}

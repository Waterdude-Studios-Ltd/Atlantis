package de.waterdu.atlantis.client.event;

import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.Minecraft;

/**
 * Holds the data of the client tick events, {@link UClientEvent#CLIENT_TICK_PRE} and
 * {@link UClientEvent#CLIENT_TICK_POST}.
 */
public sealed interface ClientTickEventPayload extends EventPayload permits ClientTickEventPayload.Pre, ClientTickEventPayload.Post {

    /**
     * @return the client that ticks
     */
    Minecraft minecraft();

    /**
     * Holds the data of {@link UClientEvent#CLIENT_TICK_PRE}, which fires at the start of each client tick.
     *
     * @param minecraft the client that ticks
     */
    record Pre(Minecraft minecraft) implements ClientTickEventPayload {

        /**
         * @return {@link UClientEvent#CLIENT_TICK_PRE}
         */
        @Override
        public Key<?> type() {
            return UClientEvent.CLIENT_TICK_PRE;
        }
    }

    /**
     * Holds the data of {@link UClientEvent#CLIENT_TICK_POST}, which fires at the end of each client tick.
     *
     * @param minecraft the client that ticks
     */
    record Post(Minecraft minecraft) implements ClientTickEventPayload {

        /**
         * @return {@link UClientEvent#CLIENT_TICK_POST}
         */
        @Override
        public Key<?> type() {
            return UClientEvent.CLIENT_TICK_POST;
        }
    }
}

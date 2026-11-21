package de.waterdu.atlantis.mod.impl.common.event.level;

import de.waterdu.atlantis.mod.impl.common.event.Cancellable;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/**
 * Holds the data of the events around the reconfiguration of a player, which sends a dimension type that was added
 * at runtime to the client of the player. A reconfiguration works like a relog.
 */
public abstract class DimensionTypeReconfigureEventPayload implements EventPayload {

    private final ServerPlayer player;
    private final ResourceKey<Level> target;

    /**
     * Creates the payload.
     *
     * @param player the player
     * @param target the key of the level that the player enters
     */
    protected DimensionTypeReconfigureEventPayload(ServerPlayer player, ResourceKey<Level> target) {
        this.player = player;
        this.target = target;
    }

    /**
     * Gets the player.
     *
     * @return the player. After the reconfiguration this is a new player entity.
     */
    public ServerPlayer player() {
        return this.player;
    }

    /**
     * Gets the level that the player enters.
     *
     * @return the key of the level
     */
    public ResourceKey<Level> target() {
        return this.target;
    }

    /**
     * Fires before a player is reconfigured. If a listener cancels it, the player does not enter the level.
     */
    public static class Pre extends DimensionTypeReconfigureEventPayload implements Cancellable {

        private boolean cancelled;

        /**
         * Creates the payload.
         *
         * @param player the player that is reconfigured
         * @param target the key of the level that the player enters
         */
        public Pre(ServerPlayer player, ResourceKey<Level> target) {
            super(player, target);
        }

        /**
         * Cancels the reconfiguration, so the player stays where it is.
         */
        @Override
        public void cancel() {
            this.cancelled = true;
        }

        /**
         * Checks if the reconfiguration is cancelled.
         *
         * @return {@code true} if it is cancelled
         */
        @Override
        public boolean cancelled() {
            return this.cancelled;
        }

        /**
         * Gets the key of the event.
         *
         * @return {@link UEvent#RUNTIME_LEVEL_RECONFIGURE_PRE}
         */
        @Override
        public Key<?> type() {
            return UEvent.RUNTIME_LEVEL_RECONFIGURE_PRE;
        }
    }

    /**
     * Fires after a reconfigured player is placed in the level.
     */
    public static class Post extends DimensionTypeReconfigureEventPayload {

        /**
         * Creates the payload.
         *
         * @param player the new player entity
         * @param target the key of the level that the player entered
         */
        public Post(ServerPlayer player, ResourceKey<Level> target) {
            super(player, target);
        }

        /**
         * Gets the key of the event.
         *
         * @return {@link UEvent#RUNTIME_LEVEL_RECONFIGURE_POST}
         */
        @Override
        public Key<?> type() {
            return UEvent.RUNTIME_LEVEL_RECONFIGURE_POST;
        }
    }
}

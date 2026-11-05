package de.waterdu.atlantis.mod.impl.common.event.level;

import de.waterdu.atlantis.mod.impl.common.event.Cancellable;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Holds the data of a block change that Atlantis makes for a player, for example through
 * {@link de.waterdu.atlantis.util.item.BlockUtils}. The events fire on both loaders, also where the loader has no
 * event of its own.
 */
public abstract class BlockEventPayload implements EventPayload {

    private final ServerPlayer player;
    private final BlockPos pos;
    private final BlockState state;

    /**
     * Creates the payload of a block change.
     *
     * @param player the player that changes the block
     * @param pos the position of the block
     * @param state the state of the block
     */
    protected BlockEventPayload(ServerPlayer player, BlockPos pos, BlockState state) {
        this.player = player;
        this.pos = pos;
        this.state = state;
    }

    /**
     * @return the player that changes the block
     */
    public ServerPlayer player() {
        return this.player;
    }

    /**
     * @return the position of the block
     */
    public BlockPos pos() {
        return this.pos;
    }

    /**
     * @return the state of the block. For a placement, this is the state at the position before the block is placed.
     */
    public BlockState state() {
        return this.state;
    }

    /**
     * Holds the data of {@link UEvent#BLOCK_PLACE}, which fires before a block is placed. If a listener cancels it,
     * the block is not placed.
     */
    public static class Place extends BlockEventPayload implements Cancellable {

        private boolean cancelled = false;

        /**
         * Creates the payload of a placement.
         *
         * @param player the player that places the block
         * @param pos the position of the block
         * @param state the state at the position before the placement
         */
        public Place(ServerPlayer player, BlockPos pos, BlockState state) {
            super(player, pos, state);
        }

        /**
         * @return {@link UEvent#BLOCK_PLACE}
         */
        @Override
        public Key<?> type() {
            return UEvent.BLOCK_PLACE;
        }

        /**
         * Cancels the placement.
         */
        @Override
        public void cancel() {
            this.cancelled = true;
        }

        /**
         * @return {@code true} if the placement is cancelled
         */
        @Override
        public boolean cancelled() {
            return this.cancelled;
        }
    }

    /**
     * Holds the data of {@link UEvent#ENTITY_DESTROY_BLOCK}, which fires before a player destroys a block. If a
     * listener cancels it, the block stays.
     */
    public static class EntityDestroy extends BlockEventPayload implements Cancellable {

        private boolean cancelled = false;

        /**
         * Creates the payload of a destruction.
         *
         * @param player the player that destroys the block
         * @param pos the position of the block
         * @param state the state of the block
         */
        public EntityDestroy(ServerPlayer player, BlockPos pos, BlockState state) {
            super(player, pos, state);
        }

        /**
         * @return {@link UEvent#ENTITY_DESTROY_BLOCK}
         */
        @Override
        public Key<?> type() {
            return UEvent.ENTITY_DESTROY_BLOCK;
        }

        /**
         * Cancels the destruction.
         */
        @Override
        public void cancel() {
            this.cancelled = true;
        }

        /**
         * @return {@code true} if the destruction is cancelled
         */
        @Override
        public boolean cancelled() {
            return this.cancelled;
        }
    }

    /**
     * Holds the data of {@link UEvent#AFTER_BLOCK_BREAK}, which fires after a player broke a block.
     */
    public static class AfterBreak extends BlockEventPayload {

        private final @Nullable BlockEntity blockEntity;

        /**
         * Creates the payload of a break.
         *
         * @param player the player that broke the block
         * @param pos the position of the block
         * @param state the state of the block before it was broken
         * @param blockEntity the block entity of the block before it was broken, or {@code null} if it had none
         */
        public AfterBreak(ServerPlayer player, BlockPos pos, BlockState state, @Nullable BlockEntity blockEntity) {
            super(player, pos, state);
            this.blockEntity = blockEntity;
        }

        /**
         * @return {@link UEvent#AFTER_BLOCK_BREAK}
         */
        @Override
        public Key<?> type() {
            return UEvent.AFTER_BLOCK_BREAK;
        }

        /**
         * @return the block entity of the block before it was broken, or {@code null} if it had none
         */
        public @Nullable BlockEntity blockEntity() {
            return this.blockEntity;
        }
    }
}

package de.waterdu.atlantis.level.schematic;

import com.google.common.collect.Sets;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

import java.util.Deque;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.BiConsumer;

/**
 * Stores the blocks that a schematic placement replaced, so that the placement can be undone.
 */
public class SchematicHistory {

    private final ServerLevel level;
    private final Deque<PreviousState> history = new ConcurrentLinkedDeque<>();
    private final Set<ChunkPos> chunks = Sets.newConcurrentHashSet();

    /**
     * Creates an empty history.
     *
     * @param level the level of the placement
     */
    protected SchematicHistory(ServerLevel level) {
        this.level = level;
    }

    /**
     * Gets the level of the placement.
     *
     * @return the level of the placement
     */
    public ServerLevel level() {
        return this.level;
    }

    /**
     * Adds a block as the newest entry and records the position of its chunk. The block entity is saved as NBT now, so
     * that later changes to it do not change the history.
     *
     * @param state the block state to restore
     * @param blockEntity the block entity to restore, or {@code null} for none
     * @param pos the position of the block
     */
    public void store(BlockState state, @Nullable BlockEntity blockEntity, BlockPos pos) {
        var tag = blockEntity == null ? null : blockEntity.saveWithFullMetadata(this.level.registryAccess());
        this.history.offerLast(new PreviousState(state, tag, pos));
        this.chunks.add(new ChunkPos(pos));
    }

    /**
     * Restores the stored blocks in reverse order and empties the history.
     */
    public void restore() {
        while (!this.history.isEmpty()) {
            this.history.pollLast().restore(this.level);
        }
    }

    /**
     * Runs the action for the position of every stored block, from oldest to newest.
     *
     * @param forEach the action, which gets the level and the position
     */
    public void forEachBlockPos(BiConsumer<ServerLevel, BlockPos> forEach) {
        for (var state : this.history) {
            forEach.accept(this.level, state.pos);
        }
    }

    /**
     * Runs the action for every chunk that has a stored block. The history keeps only the positions of the chunks, so
     * this loads each chunk.
     *
     * @param forEach the action, which gets the level and the chunk
     */
    public void forEachChunk(BiConsumer<ServerLevel, LevelChunk> forEach) {
        for (var chunk : this.chunks) {
            forEach.accept(this.level, this.level.getChunk(chunk.x, chunk.z));
        }
    }

    /**
     * Runs the action for the position of every chunk that has a stored block, without loading the chunks.
     *
     * @param forEach the action, which gets the level and the position of the chunk
     */
    public void forEachChunkPos(BiConsumer<ServerLevel, ChunkPos> forEach) {
        for (var chunk : this.chunks) {
            forEach.accept(this.level, chunk);
        }
    }

    /**
     * Holds a block that was replaced.
     *
     * @param state the block state before the placement
     * @param blockEntity the saved block entity before the placement, or {@code null} for none
     * @param pos the position of the block
     */
    protected record PreviousState(BlockState state, @Nullable CompoundTag blockEntity, BlockPos pos) {

        /**
         * Sets the block back, updated from its neighbors, and loads the saved block entity into it. The contents of
         * the current block are cleared first, so that they do not drop.
         *
         * @param level the level to restore the block in
         */
        public void restore(ServerLevel level) {
            var restoredState = Block.updateFromNeighbourShapes(this.state, level, this.pos);
            if (restoredState.isAir()) {
                restoredState = this.state;
            }

            Clearable.tryClear(level.getBlockEntity(this.pos));
            level.setBlock(this.pos, restoredState, 2);

            if (this.blockEntity == null) {
                if (!restoredState.hasBlockEntity()) {
                    level.removeBlockEntity(this.pos);
                }
                return;
            }

            var current = level.getBlockEntity(this.pos);
            if (current != null) {
                current.loadWithComponents(this.blockEntity, level.registryAccess());
                current.setChanged();
                return;
            }

            var restored = BlockEntity.loadStatic(this.pos, restoredState, this.blockEntity, level.registryAccess());
            if (restored != null) {
                level.setBlockEntity(restored);
            }
        }
    }
}

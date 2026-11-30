package de.waterdu.atlantis.level.schematic;

import de.waterdu.atlantis.AtlantisLogger;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.jspecify.annotations.Nullable;
import java.util.HashSet;

/**
 * Holds one block state from the palette of a {@link Schematic}.
 */
public class SchematicBlock {

    private static final HolderLookup<Block> LOOKUP = Registries.BLOCK.registryFromRegistryKey().asLookup();

    private final BlockInput input;

    /**
     * Parses the block state string. If it is not valid, logs a warning and uses air.
     *
     * @param schematic the id of the schematic, used in the warning
     * @param block the block state string from the palette
     */
    protected SchematicBlock(String schematic, String block) {
        BlockInput inputTemp;
        try {
            var result = BlockStateParser.parseForBlock(LOOKUP, block, true);
            if (result.blockState() == null) {
                throw new NullPointerException("Null BlockState in schematic: " + block);
            }
            inputTemp = new BlockInput(result.blockState(), result.properties().keySet(), result. nbt());
        } catch (Exception e) {
            AtlantisLogger.warn("Invalid block in schematic " + schematic + ": " + block);
            inputTemp = new BlockInput(Blocks.AIR.defaultBlockState(), new HashSet<>(), null);
        }
        this.input = inputTemp;
    }

    /**
     * Places this block, updated from its neighbors, after it stores the current block in the history. A skipped air
     * block is not stored, so an undo does not change its position. If the position
     * has this block afterward, also when it had it before, places the block entity. The contents of the current block are cleared before it is replaced, so
     * that they do not drop. The history keeps them.
     *
     * @param level the level to place the block in
     * @param pos the position of the block
     * @param blockEntity the block entity to place, or {@code null} for none
     * @param ignoreAir does not place the block if it is air, and does not store the current block
     * @param history the history that stores the replaced block
     */
    public void place(ServerLevel level, BlockPos pos, @Nullable SchematicBlockEntity blockEntity, boolean ignoreAir, SchematicHistory history) {
        BlockState state = Block.updateFromNeighbourShapes(this.input.getState(), level, pos);
        if (state.isAir()) {
            state = this.input.getState();
        }
        if (ignoreAir && state.isAir()) {
            return;
        }
        history.store(level.getBlockState(pos), level.getBlockEntity(pos), pos);
        Clearable.tryClear(level.getBlockEntity(pos));
        level.setBlock(pos, state, 2);
        if (blockEntity != null && level.getBlockState(pos) == state) {
            blockEntity.place(level, pos, state);
        }
    }
}

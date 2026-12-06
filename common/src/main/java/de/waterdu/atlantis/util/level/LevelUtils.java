package de.waterdu.atlantis.util.level;

import com.google.common.collect.Lists;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds levels and level keys on the running server, and safe positions in a level.
 */
public final class LevelUtils {

    private LevelUtils() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Throws an exception when no server runs.
     */
    public static @NonNull ServerLevel overworld() {
        var server = ServerUtils.server();
        if (server == null) {
            throw new NullPointerException("Server is null");
        }

        return server.overworld();
    }

    /**
     * @param dimension a level id. The namespace defaults to {@code minecraft}.
     * @return null when the id is empty
     */
    public static @Nullable ResourceKey<Level> dimension(String dimension) {
        if (dimension.isEmpty()) {
            return null;
        } else {
            return LevelUtils.dimension(ResourceLocation.parse(dimension));
        }
    }

    /**
     * Creates the dimension key for a level id.
     *
     * @param key the level id
     * @return the dimension key
     */
    public static @NonNull ResourceKey<Level> dimension(ResourceLocation key) {
        return ResourceKey.create(Registries.DIMENSION, key);
    }

    /**
     * Gets the level with the given key from the running server.
     *
     * @param key the dimension key
     * @return the level, or {@code null} when no server runs or the level does not exist
     */
    public static @Nullable ServerLevel level(ResourceKey<Level> key) {
        var server = ServerUtils.server();
        if (server == null) {
            return null;
        }

        return server.getLevel(key);
    }

    /**
     * Gets the level with the given id from the running server.
     *
     * @param key the level id. The namespace defaults to {@code minecraft}.
     * @return the level, or {@code null} when no server runs or the level does not exist
     */
    public static @Nullable ServerLevel level(String key) {
        return LevelUtils.level(LevelUtils.dimension(key));
    }

    /**
     * Gets all levels of the running server.
     *
     * @return a new mutable list of the levels, which is empty when no server runs
     */
    public static List<ServerLevel> levels() {
        var server = ServerUtils.server();
        if (server == null) {
            return Lists.newArrayList();
        }

        var levels = Lists.<ServerLevel>newArrayList();
        for (var level : server.getAllLevels()) {
            levels.add(level);
        }

        return levels;
    }

    /**
     * Gets the ids of all levels of the running server.
     *
     * @return a new mutable list of the level ids, which is empty when no server runs
     */
    public static List<String> levelIds() {
        var server = ServerUtils.server();
        if (server == null) {
            return Lists.newArrayList();
        }

        var levels = new ArrayList<String>();
        for (var level : server.getAllLevels()) {
            levels.add(level.dimension().location().toString());
        }

        return levels;
    }

    /**
     * Finds a position in the column of {@code near} where a player can stand: on a sturdy block, with two blocks
     * without collision or fluid above it. The column is first moved inside the world border, and the search starts
     * at the Y of {@code near}, clamped to the build height. It goes down first, then up. The chunk of the column is
     * loaded, and generated if necessary.
     *
     * @param level the level to search
     * @param near the position to start from
     * @return the position of the feet of the player, or {@code null} if the column has no safe position
     */
    public static @Nullable BlockPos safeStandingPosition(ServerLevel level, BlockPos near) {
        var column = level.getWorldBorder().clampToBounds(near.getX(), near.getY(), near.getZ());
        int min = level.getMinBuildHeight() + 1;
        int max = level.getMaxBuildHeight() - 2;
        if (min > max) {
            return null;
        }

        int start = Math.clamp(near.getY(), min, max);
        level.getChunk(column.getX() >> 4, column.getZ() >> 4);
        var pos = new BlockPos.MutableBlockPos(column.getX(), start, column.getZ());
        for (int y = start; y >= min; y--) {
            if (LevelUtils.canStandAt(level, pos.setY(y))) {
                return pos.immutable();
            }
        }

        for (int y = start + 1; y <= max; y++) {
            if (LevelUtils.canStandAt(level, pos.setY(y))) {
                return pos.immutable();
            }
        }

        return null;
    }

    /**
     * Moves the position inside the world border and the build height of the level, so that a player at the position
     * has room for their feet and head.
     *
     * @param level the level of the position
     * @param pos the position
     * @return the clamped position
     */
    public static BlockPos clampToLevel(ServerLevel level, BlockPos pos) {
        var column = level.getWorldBorder().clampToBounds(pos.getX(), pos.getY(), pos.getZ());
        int max = Math.max(level.getMinBuildHeight(), level.getMaxBuildHeight() - 2);
        return new BlockPos(column.getX(), Math.clamp(pos.getY(), level.getMinBuildHeight(), max), column.getZ());
    }

    /**
     * Checks if a player can stand with their feet at the position.
     *
     * @param level the level of the position
     * @param feet the position of the feet
     * @return {@code true} if the block below is sturdy on top, and the blocks of the feet and the head have no
     *     collision and no fluid
     */
    private static boolean canStandAt(ServerLevel level, BlockPos feet) {
        var below = feet.below();
        if (!level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) {
            return false;
        }
        return LevelUtils.isFree(level, feet) && LevelUtils.isFree(level, feet.above());
    }

    /**
     * Checks if a block has no collision and no fluid.
     *
     * @param level the level of the block
     * @param pos the position of the block
     * @return {@code true} if a player can be in the block
     */
    private static boolean isFree(ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        return state.getCollisionShape(level, pos).isEmpty() && state.getFluidState().isEmpty();
    }
}

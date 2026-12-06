package de.waterdu.atlantis.level.schematic;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.java.collection.Pair;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import org.joml.Vector3i;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

// Created with inspiration from WorldEdit's source code, which is licenced under GPLv3.
// The license text for WorldEdit can be found at https://github.com/EngineHub/WorldEdit/blob/version/7.3.x/LICENSE.txt
// WorldEdit's repository: https://github.com/EngineHub/WorldEdit/

/**
 * Holds a Sponge schematic of version 1, 2 or 3 that is read from NBT, and places its blocks in a level. Block states
 * and block entities of schematics from older game versions are updated with the DataFixer of Minecraft. The block
 * data is checked when the schematic is read, so a corrupt file fails to load instead of placing in part.
 */
public class Schematic {

    private static final String PALETTE_MAX_TAG = "PaletteMax";
    private static final String PALETTE_TAG = "Palette";
    private static final String VERSION_TAG = "Version";
    private static final String LENGTH_TAG = "Length";
    private static final String HEIGHT_TAG = "Height";
    private static final String WIDTH_TAG = "Width";
    private static final String METADATA_TAG = "Metadata";
    private static final String DATA_VERSION_TAG = "DataVersion";
    private static final String BLOCK_DATA_TAG = "BlockData";
    private static final String BLOCK_ENTITIES_TAG = "BlockEntities";
    private static final String OFFSETS_TAG = "Offset";
    private static final String SCHEMATIC_TAG = "Schematic";
    private static final String BLOCKS_TAG = "Blocks";
    private static final String DATA_TAG = "Data";
    private static final String TILE_ENTITIES_TAG = "TileEntities";
    private static final int V1_DATA_VERSION = 1631;

    private final String name;

    private final int paletteMax;
    private final Map<Integer, SchematicBlock> palette = new Int2ObjectOpenHashMap<>();

    private int[] indices;
    private final Map<BlockPos, SchematicBlockEntity> blockEntities = new Object2ObjectOpenHashMap<>();

    private final Vector3i dimensions;
    private final Vector3i offsets;

    private final int version;
    private final int dataVersion;
    private CompoundTag metadata;

    private final Map<BlockPos, Pair<SchematicBlock, SchematicBlockEntity>> preparedSchematic = new LinkedHashMap<>();

    /**
     * Reads a schematic of any supported version from the root tag of its file, and checks its block data.
     *
     * @param name the id of the schematic
     * @param schematicTag the root tag of the schematic file
     * @return the schematic
     * @throws IllegalArgumentException if the version is not supported or the block data is corrupt
     */
    public static Schematic read(String name, CompoundTag schematicTag) {
        return new Schematic(name, schematicTag);
    }

    /**
     * Reads the palette, block data, block entities, dimensions, offsets and metadata from the tag. Version 3 keeps
     * them in a {@code Schematic} compound, with the blocks in a {@code Blocks} compound. Version 1 has no data
     * version and is read as 1.13.2. The block data is decoded once to check it.
     *
     * @param name the id of the schematic
     * @param schematicTag the root tag of the schematic file
     * @throws IllegalArgumentException if the version is not supported or the block data is corrupt
     */
    protected Schematic(String name, CompoundTag schematicTag) {
        this.name = name;
        var tag = schematicTag.contains(SCHEMATIC_TAG, Tag.TAG_COMPOUND) ? schematicTag.getCompound(SCHEMATIC_TAG) : schematicTag;
        var declared = tag.getInt(VERSION_TAG);
        this.version = declared == 0 && tag.contains(PALETTE_TAG, Tag.TAG_COMPOUND) ? 2 : declared;
        this.dataVersion = tag.contains(DATA_VERSION_TAG) ? tag.getInt(DATA_VERSION_TAG) : V1_DATA_VERSION;

        CompoundTag paletteTag;
        byte[] blockData;
        ListTag entityTags;
        if (this.version == 3) {
            var blocks = tag.getCompound(BLOCKS_TAG);
            paletteTag = blocks.getCompound(PALETTE_TAG);
            blockData = blocks.getByteArray(DATA_TAG);
            entityTags = blocks.getList(BLOCK_ENTITIES_TAG, Tag.TAG_COMPOUND);
        } else if (this.version == 1 || this.version == 2) {
            paletteTag = tag.getCompound(PALETTE_TAG);
            blockData = tag.getByteArray(BLOCK_DATA_TAG);
            entityTags = tag.getList(this.version == 1 ? TILE_ENTITIES_TAG : BLOCK_ENTITIES_TAG, Tag.TAG_COMPOUND);
        } else {
            throw new IllegalArgumentException("Schematic " + name + " has the version " + declared + ", only Sponge versions 1 to 3 are supported");
        }

        for (var paletteKey : paletteTag.getAllKeys()) {
            this.palette.put(paletteTag.getInt(paletteKey), new SchematicBlock(name, SchematicFixer.fixBlockState(paletteKey, this.dataVersion)));
        }

        this.paletteMax = tag.contains(PALETTE_MAX_TAG) ? tag.getInt(PALETTE_MAX_TAG) : this.palette.size();

        for (var blockEntityTag : entityTags) {
            var blockEntity = SchematicBlockEntity.fromTag(name, (CompoundTag) blockEntityTag, this.version == 3, this.dataVersion);
            if (blockEntity != null) {
                this.blockEntities.put(blockEntity.position(), blockEntity);
            }
        }

        this.dimensions = new Vector3i(tag.getShort(WIDTH_TAG) & 0xFFFF, tag.getShort(HEIGHT_TAG) & 0xFFFF, tag.getShort(LENGTH_TAG) & 0xFFFF);
        var offsetsData = tag.getIntArray(OFFSETS_TAG);
        if (offsetsData.length == 3) {
            this.offsets = new Vector3i(offsetsData[0], offsetsData[1], offsetsData[2]);
        } else {
            this.offsets = new Vector3i(0, 0, 0);
        }

        this.metadata = tag.getCompound(METADATA_TAG);
        this.indices = this.decode(blockData);
    }

    /**
     * Decodes the varint block data into one palette index for each position, and checks it: it must hold exactly one
     * index for each block of the dimensions, and each index must be in the palette.
     *
     * @param blockData the encoded block data
     * @return the palette index of each position, in the order of the file
     * @throws IllegalArgumentException if the block data is corrupt
     */
    private int[] decode(byte[] blockData) {
        var size = (long) this.dimensions.x() * this.dimensions.y() * this.dimensions.z();
        if (size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Corrupt schematic " + this.name + ": it is too large");
        }

        var result = new int[(int) size];
        var index = 0;
        var i = 0;
        while (i < blockData.length) {
            var value = 0;
            var length = 0;
            while (true) {
                if (i >= blockData.length || length > 4) {
                    throw new IllegalArgumentException("Corrupt schematic " + this.name + ": a block index is cut off or too long");
                }

                value |= (blockData[i] & 127) << (length++ * 7);

                if ((blockData[i++] & 128) != 128) {
                    break;
                }
            }

            if (index >= result.length) {
                throw new IllegalArgumentException("Corrupt schematic " + this.name + ": it has more blocks than its size of " + this.dimensions.x() + "x" + this.dimensions.y() + "x" + this.dimensions.z());
            }

            if (!this.palette.containsKey(value)) {
                throw new IllegalArgumentException("Corrupt schematic " + this.name + ": block index " + value + " is not in the palette");
            }

            result[index++] = value;
        }

        if (index != result.length) {
            throw new IllegalArgumentException("Corrupt schematic " + this.name + ": it has " + index + " blocks, but its size needs " + result.length);
        }

        return result;
    }

    /**
     * @return the id of the schematic
     */
    public String name() {
        return this.name;
    }

    /**
     * Gets the {@code Offset} tag of the schematic file. It is the position of the schematic relative to the point
     * where it was copied. The place methods add it to the origin only if they are told to.
     *
     * @return a copy of the offset, or {@code 0, 0, 0} if the file has none
     */
    public Vector3i offset() {
        return new Vector3i(this.offsets);
    }

    /**
     * Turns the decoded block data into the list of blocks to place. The place methods call this when needed. The
     * block data was checked when the schematic was read, so this does not fail.
     */
    public void prepare() {
        var width = this.dimensions.x();
        var length = this.dimensions.z();
        for (var index = 0; index < this.indices.length; index++) {
            var y = index / (width * length);
            var z = (index % (width * length)) / width;
            var x = (index % (width * length)) % width;
            var pos = new BlockPos(x, y, z);
            this.preparedSchematic.put(pos, Pair.of(this.palette.get(this.indices[index]), this.blockEntities.get(pos)));
        }
    }

    /**
     * Removes the raw schematic data to free memory. Call this only after {@link #prepare()},
     * because {@link #prepare()} cannot decode the blocks after it.
     */
    public void clean() {
        this.palette.clear();
        this.blockEntities.clear();
        this.indices = new int[0];
        this.metadata = null;
    }

    /**
     * {@link #place(ServerLevel, BlockPos, int, boolean)} with one pass that skips air.
     */
    public void place(ServerLevel world, BlockPos origin) {
        this.place(world, origin, 1, true);
    }

    /**
     * Places every block now and adds the replaced blocks to the history of {@link Schematics}. The offset in the
     * schematic file is not used.
     *
     * @param world the level to place the blocks in
     * @param origin the lowest corner of the schematic
     * @param passes the number of times to place all blocks. More passes help blocks that need support from other
     *     blocks.
     * @param ignoreAir does not place the air blocks of the schematic, so the blocks at those positions stay
     */
    public void place(ServerLevel world, BlockPos origin, int passes, boolean ignoreAir) {
        this.place(world, origin, passes, ignoreAir, false);
    }

    /**
     * Places every block now and adds the replaced blocks to the history of {@link Schematics}.
     *
     * @param world the level to place the blocks in
     * @param origin the lowest corner of the schematic, before the offset
     * @param passes the number of times to place all blocks. More passes help blocks that need support from other
     *     blocks.
     * @param ignoreAir does not place the air blocks of the schematic, so the blocks at those positions stay
     * @param applyOffset adds {@link #offset()} to the origin
     */
    public void place(ServerLevel world, BlockPos origin, int passes, boolean ignoreAir, boolean applyOffset) {
        origin = this.applyOffset(origin, applyOffset);
        this.tryPrepare();
        var history = new SchematicHistory(world);
        for (var i = 0; i < passes; i++) {
            this.placeInner(world, origin, ignoreAir, history);
        }

        Schematics.offerHistory(history);
    }

    /**
     * Places the blocks in steps on the server thread. Each step places {@code blocksPerStep} blocks. The offset in
     * the schematic file is not used.
     *
     * @param level the level to place the blocks in
     * @param origin the lowest corner of the schematic
     * @param ignoreAir does not place the air blocks of the schematic, so the blocks at those positions stay
     * @param blocksPerStep the number of blocks to place in each step
     * @param ticksPerStep the delay between steps, in ticks
     * @return a future that completes on the server thread after the last block is placed. The history is also added to
     *     {@link Schematics}.
     */
    public CompletableFuture<SchematicHistory> placeAsync(ServerLevel level, BlockPos origin, boolean ignoreAir, int blocksPerStep, int ticksPerStep) {
        return this.placeAsync(level, origin, ignoreAir, blocksPerStep, ticksPerStep, false);
    }

    /**
     * Places the blocks in steps on the server thread. Each step places {@code blocksPerStep} blocks, at least one,
     * and the steps are at least one tick apart. The placement stops if the level is removed.
     *
     * @param level the level to place the blocks in
     * @param origin the lowest corner of the schematic, before the offset
     * @param ignoreAir does not place the air blocks of the schematic, so the blocks at those positions stay
     * @param blocksPerStep the number of blocks to place in each step
     * @param ticksPerStep the delay between steps, in ticks
     * @param applyOffset adds {@link #offset()} to the origin
     * @return a future that completes on the server thread after the last block is placed, or fails if the level is
     *     removed or a step throws. The history is added to {@link Schematics} only after the last block.
     */
    public CompletableFuture<SchematicHistory> placeAsync(ServerLevel level, BlockPos origin, boolean ignoreAir, int blocksPerStep, int ticksPerStep, boolean applyOffset) {
        var start = this.applyOffset(origin, applyOffset);
        var future = new CompletableFuture<SchematicHistory>();
        var history = new SchematicHistory(level);
        this.tryPrepare();
        var stepSize = Math.max(1, blocksPerStep);
        var millisPerStep = 50L * Math.max(1, ticksPerStep);
        Concurrency.async(() -> {
            var queue = new ConcurrentLinkedQueue<>(this.preparedSchematic.entrySet());
            Atlantis.THREAD_POOL.repeatUntilComplete(() -> {
                if (future.isDone()) {
                    return true;
                }

                var toPlace = new ArrayList<Map.Entry<BlockPos, Pair<SchematicBlock, SchematicBlockEntity>>>();
                for (var i = 0; i < stepSize; i++) {
                    var entry = queue.poll();
                    if (entry != null) {
                        toPlace.add(entry);
                    }
                }

                var done = queue.isEmpty();
                Concurrency.sync(() -> {
                    try {
                        if (level.getServer().getLevel(level.dimension()) != level) {
                            future.completeExceptionally(new IllegalStateException("The level " + level.dimension().location() + " was removed while schematic " + this.name + " was placed"));
                            return;
                        }

                        for (var entry : toPlace) {
                            this.placeMapEntry(level, start, entry, ignoreAir, history);
                        }

                        if (done) {
                            Schematics.offerHistory(history);
                            future.complete(history);
                        }
                    } catch (RuntimeException e) {
                        future.completeExceptionally(e);
                    }
                });

                return done;
            }, millisPerStep, TimeUnit.MILLISECONDS);
        });

        return future;
    }

    /**
     * Adds the offset of the schematic file to the origin, if told to.
     *
     * @param origin the origin of the placement
     * @param applyOffset adds {@link #offset()} to the origin
     * @return the origin of the blocks
     */
    private BlockPos applyOffset(BlockPos origin, boolean applyOffset) {
        if (!applyOffset || origin == null) {
            return origin;
        }
        return origin.offset(this.offsets.x(), this.offsets.y(), this.offsets.z());
    }

    /**
     * Places every prepared block once.
     *
     * @param world the level to place the blocks in
     * @param origin the lowest corner of the schematic
     * @param ignoreAir does not place the air blocks of the schematic
     * @param history the history that stores the replaced blocks
     */
    private void placeInner(ServerLevel world, BlockPos origin, boolean ignoreAir, SchematicHistory history) {
        for (var entry : this.preparedSchematic.entrySet()) {
            this.placeMapEntry(world, origin, entry, ignoreAir, history);
        }
    }

    /**
     * Places one prepared block relative to the origin. Logs a warning and places nothing if the entry, its block or
     * the origin is {@code null}.
     *
     * @param world the level to place the block in
     * @param origin the lowest corner of the schematic
     * @param entry the relative position, and the block with its block entity
     * @param ignoreAir does not place the block if it is air
     * @param history the history that stores the replaced block
     */
    private void placeMapEntry(ServerLevel world, BlockPos origin,
                               Map.Entry<BlockPos, Pair<SchematicBlock, SchematicBlockEntity>> entry,
                               boolean ignoreAir, SchematicHistory history) {
        if (entry == null) {
            AtlantisLogger.warn("Null schematic map entry");
            return;
        }

        var value = entry.getValue();

        if (value == null) {
            AtlantisLogger.warn("Null schematic map entry value");
            return;
        }

        var block = value.getA();

        if (block == null) {
            AtlantisLogger.warn("Null schematic block");
            return;
        }

        if (origin == null) {
            AtlantisLogger.warn("Null schematic origin");
            return;
        }

        block.place(world, origin.offset(entry.getKey()), value.getB(), ignoreAir, history);
    }

    /**
     * Calls {@link #prepare()} if no blocks are prepared yet, then {@link #clean()} if the settings enable it.
     */
    private void tryPrepare() {
        if (this.preparedSchematic.isEmpty()) {
            this.prepare();

            if (Settings.get().isCleanSchematicsAfterPrepare()) {
                this.clean();
            }
        }
    }
}

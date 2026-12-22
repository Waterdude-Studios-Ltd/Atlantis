package de.waterdu.atlantis.gametest.level;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.level.schematic.Schematic;
import de.waterdu.atlantis.level.schematic.SchematicHistory;
import de.waterdu.atlantis.level.schematic.Schematics;
import de.waterdu.atlantis.mod.Mods;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tests that load, place and undo schematics. The first test run writes the fixture:
 * <pre>
 *   y=1:  air    stone
 *   y=0:  stone  chest (5 diamonds in slot 0)
 *         x=0    x=1
 * </pre>
 * The schematic history is global. Thus, tests that undo run in batches where no other test places a schematic.
 */
public final class SchematicGameTest {

    private static final String BATCH = "atlantis_schematics";
    private static final String ASYNC_BATCH = "atlantis_schematics_async";
    private static final String COMMAND_BATCH = "atlantis_schematics_command";
    private static final String NAME = "atlantis_test_schematic";
    private static final int TIMEOUT = 100000;

    private static final AtomicBoolean WRITTEN = new AtomicBoolean();

    /**
     * Prevents instantiation.
     */
    private SchematicGameTest() {}

    /**
     * Checks that the loaded schematic is listed and has its name.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void loadListsTheSchematic(GameTestHelper helper) {
        helper.succeedWhen(() -> {
            loaded(helper);
            helper.assertTrue(Schematics.ids().contains(NAME), "schematic not listed");
            helper.assertValueEqual(Schematics.get(NAME).name(), NAME, "name");
        });
    }

    /**
     * Checks that placing the schematic sets its blocks and the chest contents, but keeps a block where the schematic
     * has air.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void placeSetsBlocksAndBlockEntitiesAndSkipsAir(GameTestHelper helper) {
        var origin = new BlockPos(1, 2, 1);
        helper.setBlock(origin.offset(0, 1, 0), Blocks.GLASS);

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> {
                    helper.assertTrue(Schematics.place(NAME, helper.getLevel(), helper.absolutePos(origin), 1, true), "place");
                    assertPlaced(helper, origin);
                    helper.assertBlockPresent(Blocks.GLASS, origin.offset(0, 1, 0));
                })
                .thenSucceed();
    }

    /**
     * Checks that placing the schematic with its air replaces a block where the schematic has air.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void placeWithAirReplacesBlocks(GameTestHelper helper) {
        var origin = new BlockPos(1, 2, 1);
        helper.setBlock(origin.offset(0, 1, 0), Blocks.GLASS);

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> {
                    helper.assertTrue(Schematics.place(NAME, helper.getLevel(), helper.absolutePos(origin), 1, false), "place");
                    assertPlaced(helper, origin);
                    helper.assertBlockPresent(Blocks.AIR, origin.offset(0, 1, 0));
                })
                .thenSucceed();
    }

    /**
     * Checks that the schematic reads its offset, and that placing it with the offset moves its blocks by the offset.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void placeWithTheOffsetMovesTheBlocks(GameTestHelper helper) {
        var origin = new BlockPos(0, 2, 0);

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> {
                    var offset = schematic().offset();
                    helper.assertTrue(offset.x() == 1 && offset.y() == 0 && offset.z() == 2, "offset is " + offset);
                    schematic().place(helper.getLevel(), helper.absolutePos(origin), 1, true, true);
                    assertPlaced(helper, origin.offset(1, 0, 2));
                    helper.assertBlockPresent(Blocks.AIR, origin);
                })
                .thenSucceed();
    }

    /**
     * Checks that placing the schematic at negative decimal coordinates rounds each coordinate down. The placement is
     * high above the spawn, outside the test structures, and is removed after the check.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void placeAtNegativeCoordinatesRoundsDown(GameTestHelper helper) {
        var level = helper.getLevel();
        var origin = new BlockPos(-9, 300, -9);

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(Schematics.place(NAME, level, -8.5, 300.0, -8.5, 1, true), "place");
                        helper.assertTrue(level.getBlockState(origin).is(Blocks.STONE), "no stone at " + origin);
                        helper.assertTrue(level.getBlockState(origin.offset(1, 0, 0)).is(Blocks.CHEST), "no chest at " + origin.offset(1, 0, 0));
                        helper.assertFalse(level.getBlockState(new BlockPos(-8, 300, -8)).is(Blocks.STONE), "the placement was truncated");
                    } finally {
                        for (var x = -9; x <= -7; x++) {
                            for (var y = 300; y <= 301; y++) {
                                var pos = new BlockPos(x, y, -9);
                                if (level.getBlockEntity(pos) instanceof Container container) {
                                    container.clearContent();
                                }

                                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                            }
                        }
                    }
                })
                .thenSucceed();
    }

    /**
     * Checks that placing a schematic that is not loaded returns {@code false}.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void placingAnUnknownSchematicFails(GameTestHelper helper) {
        helper.assertFalse(Schematics.place("atlantis_test_missing", helper.getLevel(), helper.absolutePos(BlockPos.ZERO)), "placed a missing schematic");
        helper.succeed();
    }

    /**
     * Checks that restoring the history of a placement in two passes puts back the blocks from before the placement
     * and removes the chest's block entity.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void undoRestoresTheBlocksFromBeforeEveryPass(GameTestHelper helper) {
        var origin = new BlockPos(1, 2, 1);
        fill(helper, origin, Blocks.DIRT);

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> {
                    helper.assertTrue(Schematics.place(NAME, helper.getLevel(), helper.absolutePos(origin), 2, false), "place");
                    assertPlaced(helper, origin);
                    var history = Schematics.pollHistory();
                    helper.assertTrue(history != null, "no history");
                    history.restore();
                    assertFilled(helper, origin, Blocks.DIRT);
                    helper.assertTrue(helper.getLevel().getBlockEntity(helper.absolutePos(origin.offset(1, 0, 0))) == null, "the chest's block entity was kept");
                })
                .thenSucceed();
    }

    /**
     * Checks that restoring the history of a placement puts back a chest with its contents from before the
     * placement, and that neither the placement nor the restore drops items.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void undoRestoresTheContentsOfAReplacedChest(GameTestHelper helper) {
        var origin = new BlockPos(1, 2, 1);
        var chestPos = origin.offset(1, 0, 0);
        helper.setBlock(chestPos, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.EAST));

        if (!(helper.getBlockEntity(chestPos) instanceof Container before)) {
            throw new GameTestAssertException("the chest has no block entity");
        }

        before.setItem(0, new ItemStack(Items.EMERALD, 3));

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> {
                    schematic().place(helper.getLevel(), helper.absolutePos(origin), 1, false);
                    assertPlaced(helper, origin);
                    var history = Schematics.pollHistory();
                    helper.assertTrue(history != null, "no history");
                    history.restore();
                    helper.assertBlockProperty(chestPos, ChestBlock.FACING, Direction.EAST);

                    if (!(helper.getBlockEntity(chestPos) instanceof Container after)) {
                        throw new GameTestAssertException("the restored chest has no block entity");
                    }

                    helper.assertTrue(after.getItem(0).is(Items.EMERALD) && after.getItem(0).getCount() == 3, "the restored chest has " + after.getItem(0));
                    helper.assertItemEntityNotPresent(Items.EMERALD);
                    helper.assertItemEntityNotPresent(Items.DIAMOND);
                })
                .thenSucceed();
    }

    /**
     * Checks that every block is placed when {@code placeAsync} completes, that its history is offered, and that the
     * history restores the air.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = ASYNC_BATCH, timeoutTicks = TIMEOUT)
    public static void placeAsyncPlacesEveryBlockBeforeCompleting(GameTestHelper helper) {
        var origin = new BlockPos(1, 2, 1);
        var completed = new AtomicReference<SchematicHistory>();
        var placedOnCompletion = new AtomicReference<RuntimeException>();

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> schematic().placeAsync(helper.getLevel(), helper.absolutePos(origin), false, 1, 1).thenAccept(history -> {
                    try {
                        assertPlaced(helper, origin);
                    } catch (RuntimeException e) {
                        placedOnCompletion.set(e);
                    }

                    completed.set(history);
                }))
                .thenWaitUntil(() -> helper.assertTrue(completed.get() != null, "placeAsync did not complete"))
                .thenExecute(() -> {
                    if (placedOnCompletion.get() != null) {
                        throw new GameTestAssertException("not every block was placed on completion: " + placedOnCompletion.get().getMessage());
                    }

                    helper.assertTrue(Schematics.pollHistory() == completed.get(), "the async placement's history was not offered");
                    completed.get().restore();
                    assertFilled(helper, origin, Blocks.AIR);
                })
                .thenSucceed();
    }

    /**
     * Checks that {@code /atlantis schematics place} places the schematic and that {@code /atlantis schematics undo}
     * removes it again.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = COMMAND_BATCH, timeoutTicks = TIMEOUT)
    public static void placeAndUndoCommands(GameTestHelper helper) {
        var start = helper.absolutePos(new BlockPos(1, 4, 1));
        var origin = new BlockPos(1, 2, 1);

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> execute(helper, "atlantis schematics place " + NAME + " " + start.getX() + " " + start.getY() + " " + start.getZ() + " floor minecraft:overworld"))
                .thenWaitUntil(() -> assertPlaced(helper, origin))
                .thenExecute(() -> helper.assertValueEqual(execute(helper, "atlantis schematics undo"), 1, "undo result"))
                .thenExecute(() -> assertFilled(helper, origin, Blocks.AIR))
                .thenSucceed();
    }

    /**
     * Checks that {@code /atlantis schematics reload} loads a new file, keeps the schematic whose file is still there, and
     * forgets the schematic of a deleted file.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = COMMAND_BATCH, timeoutTicks = TIMEOUT)
    public static void reloadCommandLoadsTheSchematics(GameTestHelper helper) {
        var added = NAME + "_added";
        var file = Mods.modLoader().configDir().resolve(Atlantis.ID).resolve("schematics").resolve(added + ".schem");

        helper.startSequence()
                .thenWaitUntil(() -> loaded(helper))
                .thenExecute(() -> {
                    writeFixture(file);
                    helper.assertFalse(Schematics.ids().contains(added), "schematic listed before the reload");
                    execute(helper, "atlantis schematics reload");
                })
                .thenWaitUntil(() -> helper.assertTrue(Schematics.ids().contains(added), "new schematic not listed after a reload"))
                .thenExecute(() -> {
                    helper.assertTrue(Schematics.ids().contains(NAME), "schematic not listed after a reload");
                    RuntimeLevelGameTest.delete(file);
                    execute(helper, "atlantis schematics reload");
                })
                .thenWaitUntil(() -> helper.assertFalse(Schematics.ids().contains(added), "deleted schematic still listed after a reload"))
                .thenExecute(() -> helper.assertTrue(Schematics.ids().contains(NAME), "schematic not listed after the second reload"))
                .thenSucceed();
    }

    /**
     * Writes the fixture schematic to a file.
     *
     * @param file the file
     * @throws UncheckedIOException if the file cannot be written
     */
    private static void writeFixture(Path file) {
        try {
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(fixture(), file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Checks that the fixture schematic is loaded. The first call writes the fixture to the schematics directory and
     * loads it.
     *
     * @param helper the helper of the running test
     * @throws UncheckedIOException if the fixture cannot be written
     */
    private static void loaded(GameTestHelper helper) {
        if (WRITTEN.compareAndSet(false, true)) {
            var file = Mods.modLoader().configDir().resolve(Atlantis.ID).resolve("schematics").resolve(NAME + ".schem");
            writeFixture(file);
            Schematics.load(file.toFile());
        }

        helper.assertTrue(Schematics.get(NAME) != null, "schematic not loaded yet");
    }

    /**
     * @return the fixture schematic, or {@code null} if it is not loaded
     */
    private static Schematic schematic() {
        return Schematics.get(NAME);
    }

    /**
     * Creates the fixture as a Sponge schematic of version 2.
     *
     * @return the schematic tag
     */
    private static CompoundTag fixture() {
        var tag = new CompoundTag();
        tag.putInt("Version", 2);
        tag.putInt("DataVersion", SharedConstants.getCurrentVersion().getDataVersion().getVersion());
        tag.putShort("Width", (short) 2);
        tag.putShort("Height", (short) 2);
        tag.putShort("Length", (short) 1);
        tag.putIntArray("Offset", new int[] {1, 0, 2});
        var palette = new CompoundTag();
        palette.putInt("minecraft:air", 0);
        palette.putInt("minecraft:stone", 1);
        palette.putInt("minecraft:chest[facing=north,type=single,waterlogged=false]", 2);
        tag.put("Palette", palette);
        tag.putInt("PaletteMax", 3);
        tag.putByteArray("BlockData", new byte[] {1, 2, 0, 1});
        var chest = new CompoundTag();
        chest.putString("Id", "minecraft:chest");
        chest.put("Pos", new IntArrayTag(new int[] {1, 0, 0}));
        var items = new ListTag();
        var diamonds = new CompoundTag();
        diamonds.putByte("Slot", (byte) 0);
        diamonds.putString("id", "minecraft:diamond");
        diamonds.putInt("count", 5);
        items.add(diamonds);
        chest.put("Items", items);
        var blockEntities = new ListTag();
        blockEntities.add(chest);
        tag.put("BlockEntities", blockEntities);

        return tag;
    }

    /**
     * Checks that the stone blocks and the chest with 5 diamonds of the fixture are at the origin.
     *
     * @param helper the helper of the running test
     * @param origin the origin of the placement, relative to the test structure
     */
    private static void assertPlaced(GameTestHelper helper, BlockPos origin) {
        helper.assertBlockPresent(Blocks.STONE, origin);
        helper.assertBlockPresent(Blocks.CHEST, origin.offset(1, 0, 0));
        helper.assertBlockPresent(Blocks.STONE, origin.offset(1, 1, 0));

        if (!(helper.getBlockEntity(origin.offset(1, 0, 0)) instanceof Container chest)) {
            throw new GameTestAssertException("the chest has no block entity");
        }

        helper.assertTrue(chest.getItem(0).is(Items.DIAMOND), "the chest's item is " + chest.getItem(0));
        helper.assertValueEqual(chest.getItem(0).getCount(), 5, "diamonds in the chest");
    }

    /**
     * Sets the block in the 2 by 2 area of the fixture at the origin.
     *
     * @param helper the helper of the running test
     * @param origin the origin of the area, relative to the test structure
     * @param block the block to set
     */
    private static void fill(GameTestHelper helper, BlockPos origin, net.minecraft.world.level.block.Block block) {
        for (var x = 0; x < 2; x++) {
            for (var y = 0; y < 2; y++) {
                helper.setBlock(origin.offset(x, y, 0), block);
            }
        }
    }

    /**
     * Checks that the 2 by 2 area of the fixture at the origin contains only the block.
     *
     * @param helper the helper of the running test
     * @param origin the origin of the area, relative to the test structure
     * @param block the expected block
     */
    private static void assertFilled(GameTestHelper helper, BlockPos origin, net.minecraft.world.level.block.Block block) {
        for (var x = 0; x < 2; x++) {
            for (var y = 0; y < 2; y++) {
                helper.assertBlockPresent(block, origin.offset(x, y, 0));
            }
        }
    }

    /**
     * Runs a command as the server, without output.
     *
     * @param helper the helper of the running test
     * @param command the command, without the leading {@code /}
     * @return the result of the command
     * @throws GameTestAssertException if the command cannot be parsed or fails
     */
    private static int execute(GameTestHelper helper, String command) {
        var server = helper.getLevel().getServer();
        try {
            return server.getCommands().getDispatcher().execute(command, server.createCommandSourceStack().withSuppressedOutput());
        } catch (CommandSyntaxException e) {
            throw new GameTestAssertException("/" + command + " failed: " + e.getMessage());
        }
    }
}

package de.waterdu.atlantis.level.schematic;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Tests that {@link Schematic} reads Sponge schematics of each version, checks their block data, and updates old block
 * states.
 */
@MinecraftBootstrapped
class SchematicTest {

    /**
     * Checks that a version 2 schematic with two blocks reads and prepares both.
     */
    @Test
    void readsVersionTwo() {
        var schematic = Schematic.read("v2", SchematicTest.version2(new byte[] {0, 1}));

        schematic.prepare();

        assertThat(schematic.name()).isEqualTo("v2");
    }

    /**
     * Checks that a version 3 schematic, with its data in a {@code Schematic} and a {@code Blocks} compound, reads.
     */
    @Test
    void readsVersionThree() {
        var blocks = new CompoundTag();
        blocks.put("Palette", SchematicTest.palette());
        blocks.putByteArray("Data", new byte[] {1, 0});
        var schematic = new CompoundTag();
        schematic.putInt("Version", 3);
        schematic.putInt("DataVersion", SchematicFixer.currentDataVersion());
        schematic.putShort("Width", (short) 2);
        schematic.putShort("Height", (short) 1);
        schematic.putShort("Length", (short) 1);
        schematic.put("Blocks", blocks);
        var root = new CompoundTag();
        root.put("Schematic", schematic);

        var read = Schematic.read("v3", root);

        read.prepare();
        assertThat(read.name()).isEqualTo("v3");
    }

    /**
     * Checks that block data with fewer blocks than the size, or an index that is not in the palette, fails to read.
     */
    @Test
    void corruptBlockDataFailsToRead() {
        assertThatIllegalArgumentException().isThrownBy(() -> Schematic.read("short", SchematicTest.version2(new byte[] {0}))).withMessageContaining("Corrupt schematic");
        assertThatIllegalArgumentException().isThrownBy(() -> Schematic.read("unknown", SchematicTest.version2(new byte[] {0, 7}))).withMessageContaining("not in the palette");
        assertThatIllegalArgumentException().isThrownBy(() -> Schematic.read("cut", SchematicTest.version2(new byte[] {0, (byte) 0x80}))).withMessageContaining("Corrupt schematic");
    }

    /**
     * Checks that an unknown version fails to read.
     */
    @Test
    void anUnknownVersionFailsToRead() {
        var tag = SchematicTest.version2(new byte[] {0, 1});
        tag.putInt("Version", 9);

        assertThatIllegalArgumentException().isThrownBy(() -> Schematic.read("future", tag)).withMessageContaining("version 9");
    }

    /**
     * Checks that a block state from before 1.20.3 is updated with the DataFixer.
     */
    @Test
    void oldBlockStatesAreUpdated() {
        assertThat(SchematicFixer.fixBlockState("minecraft:grass", 3465)).isEqualTo("minecraft:short_grass");
        assertThat(SchematicFixer.fixBlockState("minecraft:stone", SchematicFixer.currentDataVersion())).isEqualTo("minecraft:stone");
    }

    /**
     * Creates a version 2 schematic of two blocks in a row.
     *
     * @param blockData the encoded block data
     * @return the root tag
     */
    private static CompoundTag version2(byte[] blockData) {
        var tag = new CompoundTag();
        tag.putInt("Version", 2);
        tag.putInt("DataVersion", SchematicFixer.currentDataVersion());
        tag.putShort("Width", (short) 2);
        tag.putShort("Height", (short) 1);
        tag.putShort("Length", (short) 1);
        tag.put("Palette", SchematicTest.palette());
        tag.putInt("PaletteMax", 2);
        tag.putByteArray("BlockData", blockData);

        return tag;
    }

    /**
     * @return a palette with air as 0 and stone as 1
     */
    private static CompoundTag palette() {
        var palette = new CompoundTag();
        palette.putInt("minecraft:air", 0);
        palette.putInt("minecraft:stone", 1);

        return palette;
    }
}

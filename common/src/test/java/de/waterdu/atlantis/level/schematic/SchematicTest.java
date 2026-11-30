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
     * Checks that block data with fewer blocks than the size, or an index that is not in the palette, fails to read.
     */
    @Test
    void corruptBlockDataFailsToRead() {
        assertThatIllegalArgumentException().isThrownBy(() -> Schematic.read("short", SchematicTest.version2(new byte[] {0}))).withMessageContaining("Corrupt schematic");
        assertThatIllegalArgumentException().isThrownBy(() -> Schematic.read("unknown", SchematicTest.version2(new byte[] {0, 7}))).withMessageContaining("not in the palette");
        assertThatIllegalArgumentException().isThrownBy(() -> Schematic.read("cut", SchematicTest.version2(new byte[] {0, (byte) 0x80}))).withMessageContaining("Corrupt schematic");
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

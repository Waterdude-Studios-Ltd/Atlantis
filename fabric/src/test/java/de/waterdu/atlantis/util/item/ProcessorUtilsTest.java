package de.waterdu.atlantis.util.item;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Tests the item processors of {@link ProcessorUtils}.
 */
@ExtendWith(AtlantisTestEnvironment.class)
class ProcessorUtilsTest {

    /**
     * Bootstraps Minecraft once before the tests.
     */
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /**
     * Checks that the two int values go to their own tags, and that values beyond the short range are kept.
     */
    @Test
    void dualIntValuesGoToTheirOwnTags() {
        var stack = new ItemStack(Items.STONE);

        ProcessorUtils.dualIntValue(new String[]{"offset", "5,40000"}, stack, "x", "y", "offset");

        assertThat(tag(stack).getInt("x")).isEqualTo(5);
        assertThat(tag(stack).getInt("y")).isEqualTo(40000);
    }

    /**
     * Checks that the two float values go to their own tags, and that one value goes to both tags.
     */
    @Test
    void dualFloatValuesGoToTheirOwnTags() {
        var pair = new ItemStack(Items.STONE);
        var single = new ItemStack(Items.STONE);

        ProcessorUtils.dualFloatValue(new String[]{"scale", "1.5,2.5"}, pair, "x", "y", "scale");
        ProcessorUtils.dualFloatValue(new String[]{"scale", "3"}, single, "x", "y", "scale");

        assertThat(tag(pair).getFloat("x")).isEqualTo(1.5F);
        assertThat(tag(pair).getFloat("y")).isEqualTo(2.5F);
        assertThat(tag(single).getFloat("x")).isEqualTo(3F);
        assertThat(tag(single).getFloat("y")).isEqualTo(3F);
    }

    /**
     * Checks that a six-digit color has an alpha of 1, and that the argument array does not change.
     */
    @Test
    void sixDigitColorsHaveFullAlpha() {
        var stack = new ItemStack(Items.STONE);
        var kv = new String[]{"color", "FF8000"};

        ProcessorUtils.colorValue(kv, stack, "r", "g", "b", "a", "color");

        assertThat(tag(stack).getFloat("r")).isEqualTo(1F);
        assertThat(tag(stack).getFloat("g")).isCloseTo(128 / 255F, within(0.001F));
        assertThat(tag(stack).getFloat("b")).isEqualTo(0F);
        assertThat(tag(stack).getFloat("a")).isEqualTo(1F);
        assertThat(kv[1]).isEqualTo("FF8000");
    }

    /**
     * Checks that an eight-digit color is read as {@code AARRGGBB}.
     */
    @Test
    void eightDigitColorsHaveTheirAlpha() {
        var stack = new ItemStack(Items.STONE);

        ProcessorUtils.colorValue(new String[]{"color", "#80FF0000"}, stack, "r", "g", "b", "a", "color");

        assertThat(tag(stack).getFloat("a")).isCloseTo(128 / 255F, within(0.001F));
        assertThat(tag(stack).getFloat("r")).isEqualTo(1F);
        assertThat(tag(stack).getFloat("g")).isEqualTo(0F);
    }

    /**
     * Gets the custom data tag of the stack.
     *
     * @param stack the stack
     * @return a copy of the tag, or an empty tag if the stack has none
     */
    private static CompoundTag tag(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }
}

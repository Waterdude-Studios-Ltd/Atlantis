package de.waterdu.atlantis.util.item;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.world.item.ItemStack;

/**
 * Parses processor arguments and writes them as tags on an item stack. Each method logs a warning when the argument
 * is not valid.
 */
public final class ProcessorUtils {

    public static final String INVALID_PROCESSOR_ERROR = "Invalid argument for ConfigurableItemStack processor {}: {}";

    private ProcessorUtils() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Reads {@code kv[1]} as a short and stores it under the tag.
     *
     * @param kv the key and value of the processor argument
     * @param s the item stack to change
     * @param tag the name of the tag
     * @param processor the name of the processor, used in the warning
     */
    public static void shortValue(String[] kv, ItemStack s, String tag, String processor) {
        try {
            ItemUtils.tag(s, c -> c.putShort(tag, Short.parseShort(kv[1])));
        } catch (NumberFormatException e) {
            AtlantisLogger.warn(INVALID_PROCESSOR_ERROR, processor, kv[1]);
        }
    }

    /**
     * Reads {@code kv[1]} as an int and stores it under the tag.
     *
     * @param kv the key and value of the processor argument
     * @param s the item stack to change
     * @param tag the name of the tag
     * @param processor the name of the processor, used in the warning
     */
    public static void intValue(String[] kv, ItemStack s, String tag, String processor) {
        try {
            ItemUtils.tag(s, c -> c.putInt(tag, Integer.parseInt(kv[1])));
        } catch (NumberFormatException e) {
            AtlantisLogger.warn(INVALID_PROCESSOR_ERROR, processor, kv[1]);
        }
    }

    /**
     * Reads {@code kv[1]} as a float and stores it under the tag.
     *
     * @param kv the key and value of the processor argument
     * @param s the item stack to change
     * @param tag the name of the tag
     * @param processor the name of the processor, used in the warning
     */
    public static void floatValue(String[] kv, ItemStack s, String tag, String processor) {
        try {
            ItemUtils.tag(s, c -> c.putFloat(tag, Float.parseFloat(kv[1])));
        } catch (NumberFormatException e) {
            AtlantisLogger.warn(INVALID_PROCESSOR_ERROR, processor, kv[1]);
        }
    }

    /**
     * Reads {@code kv[1]} as one or two ints separated by {@code ,}. The first value goes under the first tag, and the
     * second value under the second tag. With one value, both tags get it. Nothing is stored if a value is not valid.
     *
     * @param kv the key and value of the processor argument
     * @param s the item stack to change
     * @param tag1 the name of the first tag
     * @param tag2 the name of the second tag
     * @param processor the name of the processor, used in the warning
     */
    public static void dualIntValue(String[] kv, ItemStack s, String tag1, String tag2, String processor) {
        var splitTemp = kv[1].split(",");
        String[] split;
        if (splitTemp.length == 1) {
            split = new String[]{splitTemp[0], splitTemp[0]};
        } else {
            split = splitTemp;
        }

        try {
            var first = Integer.parseInt(split[0].trim());
            var second = Integer.parseInt(split[1].trim());
            ItemUtils.tag(s, c -> c.putInt(tag1, first));
            ItemUtils.tag(s, c -> c.putInt(tag2, second));
        } catch (NumberFormatException e) {
            AtlantisLogger.warn(INVALID_PROCESSOR_ERROR, processor, kv[1]);
        }
    }

    /**
     * Reads {@code kv[1]} as one or two floats separated by {@code ,}. The first value goes under the first tag, and the
     * second value under the second tag. With one value, both tags get it. Nothing is stored if a value is not valid.
     *
     * @param kv the key and value of the processor argument
     * @param s the item stack to change
     * @param tag1 the name of the first tag
     * @param tag2 the name of the second tag
     * @param processor the name of the processor, used in the warning
     */
    public static void dualFloatValue(String[] kv, ItemStack s, String tag1, String tag2, String processor) {
        var splitTemp = kv[1].split(",");
        String[] split;
        if (splitTemp.length == 1) {
            split = new String[]{splitTemp[0], splitTemp[0]};
        } else {
            split = splitTemp;
        }

        try {
            var first = Float.parseFloat(split[0].trim());
            var second = Float.parseFloat(split[1].trim());
            ItemUtils.tag(s, c -> c.putFloat(tag1, first));
            ItemUtils.tag(s, c -> c.putFloat(tag2, second));
        } catch (NumberFormatException e) {
            AtlantisLogger.warn(INVALID_PROCESSOR_ERROR, processor, kv[1]);
        }
    }

    /**
     * Reads {@code kv[1]} as a value from 0 to 1 if it contains a dot. Otherwise, reads it as a value from 0 to 255.
     */
    public static void singleColorValue(String[] kv, ItemStack s, String tag, String processor) {
        try {
            float value;
            if (kv[1].contains(".")) {
                value = Float.parseFloat(kv[1]);
            } else {
                value = Integer.parseInt(kv[1]) / 255F;
            }

            ItemUtils.tag(s, c -> c.putFloat(tag, value));
        } catch (NumberFormatException e) {
            AtlantisLogger.warn(INVALID_PROCESSOR_ERROR, processor, kv[1]);
        }
    }

    /**
     * Reads {@code kv[1]} as a hexadecimal color, with or without {@code #}. Six digits are {@code RRGGBB}, with an
     * alpha of 1. Eight digits are {@code AARRGGBB}, the order that Minecraft uses. {@code kv} does not change.
     */
    public static void colorValue(String[] kv, ItemStack s, String r, String g, String b, String a, String processor) {
        var hex = kv[1].startsWith("#") ? kv[1].substring(1) : kv[1];
        try {
            if (hex.length() != 6 && hex.length() != 8) {
                throw new NumberFormatException("Expected 6 or 8 hexadecimal digits");
            }

            var value = Long.parseLong(hex, 16);
            var alpha = hex.length() == 8 ? ((value >> 24) & 0xFF) / 255F : 1F;
            var red = ((value >> 16) & 0xFF) / 255F;
            var green = ((value >> 8) & 0xFF) / 255F;
            var blue = (value & 0xFF) / 255F;
            ItemUtils.tag(s, c -> c.putFloat(r, red));
            ItemUtils.tag(s, c -> c.putFloat(g, green));
            ItemUtils.tag(s, c -> c.putFloat(b, blue));
            ItemUtils.tag(s, c -> c.putFloat(a, alpha));
        } catch (NumberFormatException e) {
            AtlantisLogger.warn(INVALID_PROCESSOR_ERROR, processor, kv[1]);
        }
    }
}

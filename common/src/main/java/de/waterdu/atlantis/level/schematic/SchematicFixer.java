package de.waterdu.atlantis.level.schematic;

import com.mojang.datafixers.DSL;
import com.mojang.serialization.Dynamic;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;

import java.util.ArrayList;
import java.util.TreeMap;

/**
 * Brings the block states and block entities of a schematic up to the data version of the running game with the
 * DataFixer of Minecraft, so that schematics from older versions place the right blocks and items.
 */
final class SchematicFixer {

    private SchematicFixer() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * @return the data version of the running game
     */
    static int currentDataVersion() {
        return SharedConstants.getCurrentVersion().getDataVersion().getVersion();
    }

    /**
     * Updates a block state string, such as {@code minecraft:grass[snowy=false]}, from the data version of the
     * schematic. A state string of the current version, or one that cannot be read, is returned unchanged.
     *
     * @param state the block state string from the palette
     * @param dataVersion the data version of the schematic
     * @return the block state string for the running game
     */
    static String fixBlockState(String state, int dataVersion) {
        if (dataVersion <= 0 || dataVersion >= SchematicFixer.currentDataVersion()) {
            return state;
        }

        var tag = new CompoundTag();
        var bracket = state.indexOf('[');
        tag.putString("Name", bracket < 0 ? state : state.substring(0, bracket));

        if (bracket >= 0 && state.endsWith("]")) {
            var properties = new CompoundTag();
            for (var property : state.substring(bracket + 1, state.length() - 1).split(",")) {
                var equals = property.indexOf('=');
                if (equals > 0) {
                    properties.putString(property.substring(0, equals).trim(), property.substring(equals + 1).trim());
                }
            }

            tag.put("Properties", properties);
        }

        var fixed = (CompoundTag) SchematicFixer.update(References.BLOCK_STATE, tag, dataVersion);
        var name = fixed.getString("Name");
        if (!fixed.contains("Properties", Tag.TAG_COMPOUND) || fixed.getCompound("Properties").isEmpty()) {
            return name;
        }

        var sorted = new TreeMap<String, String>();
        var properties = fixed.getCompound("Properties");
        for (var key : properties.getAllKeys()) {
            sorted.put(key, properties.getString(key));
        }

        var parts = new ArrayList<String>();
        sorted.forEach((key, value) -> parts.add(key + "=" + value));
        return name + "[" + String.join(",", parts) + "]";
    }

    /**
     * Updates the NBT of a block entity, with its {@code id}, from the data version of the schematic.
     *
     * @param tag the block entity tag with its {@code id}
     * @param dataVersion the data version of the schematic
     * @return the tag for the running game, or the same tag if it is of the current version
     */
    static CompoundTag fixBlockEntity(CompoundTag tag, int dataVersion) {
        if (dataVersion <= 0 || dataVersion >= SchematicFixer.currentDataVersion()) {
            return tag;
        }
        return (CompoundTag) SchematicFixer.update(References.BLOCK_ENTITY, tag, dataVersion);
    }

    /**
     * Runs the DataFixer of Minecraft on a tag.
     *
     * @param type the type of the data
     * @param tag the tag
     * @param dataVersion the data version of the tag
     * @return the updated tag
     */
    private static Tag update(DSL.TypeReference type, Tag tag, int dataVersion) {
        return DataFixers.getDataFixer().update(type, new Dynamic<>(NbtOps.INSTANCE, tag), dataVersion, SchematicFixer.currentDataVersion()).getValue();
    }
}

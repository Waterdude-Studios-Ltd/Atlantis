package de.waterdu.atlantis.gametest;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.function.Predicate;

/**
 * Finds private fields of Minecraft by what they are and not by name, because a normal Fabric server has no Mojang names.
 */
public final class GameTestFields {

    /**
     * Prevents instantiation.
     */
    private GameTestFields() {}

    /**
     * Finds the only field of a type.
     *
     * @param owner the class that declares the field
     * @param type the type of the field
     * @return the field, which can be read and written
     */
    public static Field ofType(Class<?> owner, Class<?> type) {
        return GameTestFields.find(owner, field -> field.getType() == type);
    }

    /**
     * Finds the only field that matches.
     *
     * @param owner the class that declares the field
     * @param filter selects the field
     * @return the field, which can be read and written
     * @throws IllegalStateException if no field or more than one matches
     */
    public static Field find(Class<?> owner, Predicate<Field> filter) {
        var fields = Arrays.stream(owner.getDeclaredFields()).filter(filter).toList();
        if (fields.size() != 1) {
            throw new IllegalStateException("Expected one field in " + owner.getName() + ", but found " + fields);
        }

        fields.getFirst().setAccessible(true);
        return fields.getFirst();
    }
}

package de.waterdu.atlantis.file.database;

import java.lang.annotation.*;

/**
 * Marks a field of a configuration as a column for database storage.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
@Documented
public @interface DatabaseSerializable {

    /**
     * The SQL column type. If it is one of {@link DatabaseEncoders.Defaults}, {@link DatabaseSerializableValidator}
     * checks it against the field type at compile time.
     */
    String type() default DatabaseEncoders.Defaults.JSON;

    /**
     * The name of an encoder in {@link DatabaseEncoders}. Case does not matter.
     * If no encoder has this name, the data of the config is not available.
     */
    String encoder() default DatabaseEncoders.Defaults.JSON;

    /**
     * @return {@code true} if the column is the primary key of the table
     */
    boolean primaryKey() default false;

    /**
     * Atlantis does not write this column. The database sets the value.
     */
    boolean autoIncrement() default false;

    /**
     * Makes the value of the column unique. A save whose value another row already has fails. Ignored on the name of
     * player data, because a player can take the old name of another player.
     *
     * @return {@code true} if the column has a unique key
     */
    boolean uniqueKey() default false;

    /**
     * Use {@code false} for a field that can be {@code null}. In a field with {@code true}, SQL {@code NULL} means that
     * the row is older than the column, and reads as the default value of the field.
     *
     * @return {@code true} if the column cannot hold {@code NULL}
     */
    boolean notNull() default true;
}

package de.waterdu.atlantis.permission;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method that lists permission nodes that are not known at compile time, for example nodes from a config. The
 * method must be static, have no parameters, and return a {@code Collection<String>} or a
 * {@code Map<String, PermissionDefault>}. The {@code de.waterdu.atlantis.permissions} Gradle plugin records the method
 * in the permission manifest of the jar. Atlantis calls it when the server starts, after the configs of its mod were
 * read, and again after {@code /atlantis reload}.
 */
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.METHOD)
public @interface DynamicPermissions {

    /**
     * @return the default of each node of a returned collection. Not used for a returned map.
     */
    PermissionDefault value() default PermissionDefault.GAMEMASTER;
}

package de.waterdu.atlantis.trident;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks the main class of a Tine. A Tine is a mod that the {@link Trident} loads. A Tine jar can contain at most one
 * main class. A {@code tine.json} file in the jar's resources declares the Tine's ID, version, and dependencies.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Documented
public @interface Tine {

    /**
     * Marks the static, parameterless initialization method of a Tine. Trident calls barbs in Tine load order after
     * {@link de.waterdu.atlantis.mod.Mods} has bootstrapped. It calls them before all other bootstrap entrypoints and
     * modloader-specific lifecycle events.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @Documented
    @interface Barb {}

    /**
     * Marks the static, parameterless teardown method of a Tine. Trident calls it first when it tears the Tine down,
     * in reverse load order. Use it for state that ownership tracking cannot see, such as static caches, external
     * connections and open files.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @Documented
    @interface Unbarb {}

    /**
     * Marks the static, parameterless method that saves the state of a Tine before a reload. It must return a
     * {@link net.minecraft.nbt.CompoundTag} or a {@link com.google.gson.JsonElement}. The state may only hold JDK,
     * Minecraft or Atlantis types, never the classes of the Tine.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @Documented
    @interface Persist {}

    /**
     * Marks the static method that receives the state that {@link Persist} saved, after a reload. It takes one
     * {@link net.minecraft.nbt.CompoundTag} or {@link com.google.gson.JsonElement} parameter, of the type that
     * {@link Persist} returns.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @Documented
    @interface Restore {}
}

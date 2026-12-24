package de.waterdu.atlantis.trident;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks the main class of an addon. An addon is a mod that the {@link Trident} loads. An addon jar can contain at most
 * one main class. An {@code addon.json} file in the jar's resources declares the addon's ID, version, and dependencies.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Documented
public @interface Addon {

    /**
     * Marks the static, parameterless initialization method of an addon. Trident calls setup methods in addon load
     * order after {@link de.waterdu.atlantis.mod.Mods} has bootstrapped. It calls them before all other bootstrap
     * entrypoints and modloader-specific lifecycle events.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @Documented
    @interface Setup {}

    /**
     * Marks the static, parameterless teardown method of an addon. Trident calls it first when it tears the addon down,
     * in reverse load order. Use it for state that ownership tracking cannot see, such as static caches, external
     * connections and open files.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @Documented
    @interface Teardown {}

    /**
     * Marks the static, parameterless method that saves the state of an addon before a reload. It must return a
     * {@link net.minecraft.nbt.CompoundTag} or a {@link com.google.gson.JsonElement}. The state may only hold JDK,
     * Minecraft or Atlantis types, never the classes of the addon.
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

    /**
     * Marks the static, parameterless client entry point of an addon. It must be in a class of the {@code client}
     * source set, and an addon has at most one. On a client, Atlantis calls it at the end of its own client setup, as
     * the addon, in addon load order: on Fabric in {@code onInitializeClient}, on NeoForge during mod construction.
     * Thus it runs before the client registrations of the loaders, such as key mappings. It runs only if the
     * {@code client} value of the {@code addon.json} is {@code optional} or {@code required}. A dedicated server never
     * calls it. After it ran, the addon needs a restart of the game to reinitialize, reload, hotswap or unload.
     * <p>
     * On NeoForge it runs on a mod loading worker thread during mod construction, at the same time as the construction
     * of other mods. On Fabric it runs on the main thread, in the constructor of {@code Minecraft}. Thus do not change
     * game state that is not thread-safe there. Register key bindings only here, through
     * {@link de.waterdu.atlantis.client.keybind.KeyBindings}, which is thread-safe.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @Documented
    @interface Client {}
}

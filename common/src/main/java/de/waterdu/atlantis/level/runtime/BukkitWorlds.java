package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.jspecify.annotations.Nullable;

/**
 * Uses the Bukkit API for runtime levels. Only {@link HybridLevels} calls this, and only on a hybrid server, so this
 * class never loads where Bukkit is missing.
 */
final class BukkitWorlds {

    private BukkitWorlds() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Finds the Bukkit world of a level.
     *
     * @param level the level
     * @return the Bukkit world, or {@code null} if the level is not a Bukkit world
     */
    static @Nullable World find(ServerLevel level) {
        for (var world : Bukkit.getWorlds()) {
            if (BukkitWorlds.handle(world) == level) {
                return world;
            }
        }
        return null;
    }

    /**
     * Gets the level of a Bukkit world through {@code CraftWorld.getHandle()}.
     *
     * @param world the Bukkit world
     * @return the level, or {@code null} if it cannot be read
     */
    static @Nullable ServerLevel handle(Object world) {
        try {
            return world.getClass().getMethod("getHandle").invoke(world) instanceof ServerLevel level ? level : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Gets the name of the Bukkit world of a level.
     *
     * @param level the level
     * @return the name, or {@code null} if the level is not a Bukkit world
     */
    static @Nullable String name(ServerLevel level) {
        var world = BukkitWorlds.find(level);
        return world == null ? null : world.getName();
    }

    /**
     * Fires {@link WorldInitEvent} and {@link WorldLoadEvent} for a level that was added.
     *
     * @param level the level
     */
    static void fireInitAndLoad(ServerLevel level) {
        var world = BukkitWorlds.find(level);
        if (world == null) {
            return;
        }

        Bukkit.getPluginManager().callEvent(new WorldInitEvent(world));
        Bukkit.getPluginManager().callEvent(new WorldLoadEvent(world));
    }

    /**
     * Fires {@link WorldUnloadEvent} for a level that is removed. A cancel is logged and ignored.
     *
     * @param level the level
     */
    static void fireUnload(ServerLevel level) {
        var world = BukkitWorlds.find(level);
        if (world == null) {
            return;
        }

        var event = new WorldUnloadEvent(world);
        Bukkit.getPluginManager().callEvent(event);

        if (event.isCancelled()) {
            AtlantisLogger.warn("A plugin cancelled the unload of the runtime level {}. Runtime level removals cannot be cancelled, so the level is removed anyway.", level.dimension().location());
        }
    }
}

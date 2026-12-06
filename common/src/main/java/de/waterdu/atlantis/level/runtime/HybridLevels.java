package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Method;

/**
 * Connects runtime levels to the Bukkit side of a hybrid server. Only Arclight is supported, because it is the only
 * hybrid that was researched and tested (see the plan of runtime levels). On Arclight, a level that Atlantis builds is
 * a Bukkit world at once; this class fires the Bukkit world events that Arclight only fires for startup levels, and
 * removes levels through Arclight's {@code MinecraftServer.removeLevel}, which also takes the world out of Bukkit.
 */
public final class HybridLevels {

    private static final String ARCLIGHT = "io.izzel.arclight.common.bridge.core.server.MinecraftServerBridge";

    private static volatile @Nullable Boolean supported;

    private HybridLevels() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if the server is a hybrid server.
     *
     * @return {@code true} if the Bukkit API is present
     */
    public static boolean isHybrid() {
        return Mods.modLoader().isHybrid();
    }

    /**
     * Checks if the server is a hybrid server that runtime levels support.
     *
     * @return {@code true} if the server is Arclight
     */
    public static boolean isSupportedHybrid() {
        var value = supported;
        if (value == null) {
            try {
                Class.forName(ARCLIGHT, false, HybridLevels.class.getClassLoader());
                value = true;
            } catch (ClassNotFoundException | LinkageError e) {
                value = false;
            }

            supported = value;
        }
        return value;
    }

    /**
     * Fires {@code WorldInitEvent} and {@code WorldLoadEvent} for a level that was added, and checks that it is a
     * Bukkit world.
     *
     * @param level the level that was added
     * @throws IllegalStateException if the level is not a Bukkit world, for example because its {@code uid.dat} is
     *     used by another world
     */
    static void onAdded(ServerLevel level) {
        if (!HybridLevels.isHybrid()) {
            return;
        }

        if (BukkitWorlds.find(level) == null) {
            throw new IllegalStateException("The level " + level.dimension().location() + " is not a Bukkit world. Another world may use the same uid.dat.");
        }

        BukkitWorlds.fireInitAndLoad(level);
    }

    /**
     * Fires {@code WorldUnloadEvent} for a level that is removed. A plugin cannot stop the removal; a cancel is logged.
     *
     * @param level the level that is removed
     */
    static void beforeRemoval(ServerLevel level) {
        if (!HybridLevels.isHybrid()) {
            return;
        }

        try {
            BukkitWorlds.fireUnload(level);
        } catch (RuntimeException | LinkageError e) {
            AtlantisLogger.error("A plugin failed while the runtime level " + level.dimension().location() + " unloaded", e);
        }
    }

    /**
     * Removes a level from the server through Arclight's {@code MinecraftServer.removeLevel}, which fires the loader
     * unload event, removes the level from the level map and takes the world out of Bukkit.
     *
     * @param server the server
     * @param level the level to remove
     * @return {@code true} if Arclight removed the level, {@code false} if this is not Arclight or the call failed, so
     *     the caller removes the level itself
     */
    static boolean removeLevel(MinecraftServer server, ServerLevel level) {
        if (!HybridLevels.isHybrid() || !HybridLevels.isSupportedHybrid()) {
            return false;
        }

        try {
            Method method = server.getClass().getMethod("removeLevel", ServerLevel.class);
            method.invoke(server, level);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            AtlantisLogger.error("Cannot remove the runtime level " + level.dimension().location() + " through Arclight. Atlantis removes it itself.", e);
            return false;
        }
    }

    /**
     * Gets the name of the Bukkit world of a level.
     *
     * @param level the level
     * @return the name, or {@code null} if this is not a hybrid server or the level is not a Bukkit world
     */
    public static @Nullable String bukkitWorldName(ServerLevel level) {
        return HybridLevels.isHybrid() ? BukkitWorlds.name(level) : null;
    }

    /**
     * Checks if a plugin must not unload a Bukkit world with {@code Bukkit.unloadWorld}, because it is a runtime
     * level. A mixin into the CraftBukkit server calls this.
     *
     * @param world the Bukkit world
     * @return {@code true} if the unload must be refused
     */
    public static boolean refusesBukkitUnload(Object world) {
        var level = BukkitWorlds.handle(world);
        if (level == null || !RuntimeLevels.isRuntime(level.dimension())) {
            return false;
        }

        AtlantisLogger.warn("A plugin tried to unload the runtime level {} with Bukkit.unloadWorld. Use /atlantis level remove or RuntimeLevels.remove instead.", level.dimension().location());
        return true;
    }
}

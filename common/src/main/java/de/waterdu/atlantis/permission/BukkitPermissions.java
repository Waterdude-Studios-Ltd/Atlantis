package de.waterdu.atlantis.permission;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * Checks permission nodes on a hybrid server, and registers them as Bukkit permissions. Arclight passes the permission
 * checks of the mod loader to Bukkit and does not use their defaults. Bukkit then uses the default of the registered
 * Bukkit permission, or gives an unknown permission to operators only. Bukkit has no operator levels, so every
 * {@link PermissionDefault} with a level becomes {@code OP} there, and {@link #check} compares the operator level
 * itself. Only {@link Permissions} calls this, and only on a hybrid server, so this class never loads where Bukkit is
 * missing.
 */
final class BukkitPermissions {

    private static final Map<String, org.bukkit.permissions.PermissionDefault> OWN = new ConcurrentHashMap<>();
    private static final Set<String> FOREIGN = ConcurrentHashMap.newKeySet();
    private static volatile boolean listening;

    private BukkitPermissions() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks a node of a player on a hybrid server. A value that a plugin sets for the player always decides, through
     * the loader. Without such a value:
     * <ul>
     *     <li>If the Bukkit permission of the node is not registered yet, which happens for the first check of a node
     *     from another thread than the server thread, the default decides.</li>
     *     <li>If Bukkit gives the node to the player only because the player is an operator, the player also needs the
     *     operator level of the default.</li>
     * </ul>
     * A permission mod on the mod side that gives a node to an operator of a lower level than the default is not
     * detected when Bukkit also gives it by default. Then the check fails.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod or plugin sets the node
     * @param loader checks the node through the mod loader
     * @return {@code true} if the player has the node
     */
    static boolean check(ServerPlayer player, String node, PermissionDefault fallback, BooleanSupplier loader) {
        var registered = BukkitPermissions.ensure(node, fallback);
        var bukkit = BukkitPermissions.bukkitPlayer(player);
        if (bukkit == null || bukkit.isPermissionSet(node)) {
            return loader.getAsBoolean();
        }

        if (!registered) {
            return fallback.test(player);
        }

        var allowed = loader.getAsBoolean();
        if (allowed && fallback.level() > 0 && !fallback.test(player) && bukkit.hasPermission(node)) {
            return false;
        }

        return allowed;
    }

    /**
     * Registers the node as a Bukkit permission, if it is not registered yet. The first call also registers every
     * known node that has a default, and every such node that becomes known later. A node without a known default is
     * registered with the default of the check. The registration runs on the server thread.
     *
     * @param node the permission node
     * @param fallback the default of the check
     * @return {@code true} if the Bukkit permission of the node exists now. {@code false} if its registration waits for
     *     the server thread.
     */
    private static boolean ensure(String node, PermissionDefault fallback) {
        if (!listening) {
            synchronized (BukkitPermissions.class) {
                if (!listening) {
                    listening = true;
                    PermissionRegistry.listen(known -> {
                        if (known.declared()) {
                            BukkitPermissions.register(known.node(), known.fallback());
                        }
                    });
                }
            }
        }

        var effective = PermissionRegistry.find(node).filter(PermissionRegistry.Node::declared).map(PermissionRegistry.Node::fallback).orElse(fallback);
        if (FOREIGN.contains(node) || OWN.get(node) == BukkitPermissions.bukkitDefault(effective)) {
            return true;
        }

        return BukkitPermissions.register(node, effective);
    }

    /**
     * Registers the Bukkit permission of the node, or updates the default of a permission that Atlantis registered. A
     * permission that a plugin registered is not changed. Off the server thread, the registration is queued.
     *
     * @param node the permission node
     * @param fallback the default of the node
     * @return {@code true} if the Bukkit permission of the node exists now
     */
    private static boolean register(String node, PermissionDefault fallback) {
        var server = ServerUtils.server();
        if (server == null) {
            return false;
        }

        if (!server.isSameThread()) {
            server.execute(() -> BukkitPermissions.register(node, fallback));
            return false;
        }

        try {
            var manager = Bukkit.getPluginManager();
            var existing = manager.getPermission(node);
            var bukkitDefault = BukkitPermissions.bukkitDefault(fallback);
            if (existing == null) {
                manager.addPermission(new Permission(node, bukkitDefault));
                OWN.put(node, bukkitDefault);
            } else if (OWN.containsKey(node)) {
                if (existing.getDefault() != bukkitDefault) {
                    existing.setDefault(bukkitDefault);
                }

                OWN.put(node, bukkitDefault);
            } else {
                FOREIGN.add(node);
            }

            return true;
        } catch (RuntimeException | LinkageError e) {
            AtlantisLogger.warn("Cannot register the Bukkit permission {}: {}", node, e.toString());
            return false;
        }
    }

    /**
     * @param player the player
     * @return the Bukkit player of the player, or {@code null} if Bukkit does not know the player
     */
    private static @Nullable Player bukkitPlayer(ServerPlayer player) {
        try {
            return Bukkit.getPlayer(player.getUUID());
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * @param fallback the default of a node
     * @return the Bukkit default with the same meaning. Operator levels become {@code OP}.
     */
    private static org.bukkit.permissions.PermissionDefault bukkitDefault(PermissionDefault fallback) {
        return switch (fallback) {
            case ALL -> org.bukkit.permissions.PermissionDefault.TRUE;
            case NONE -> org.bukkit.permissions.PermissionDefault.FALSE;
            default -> org.bukkit.permissions.PermissionDefault.OP;
        };
    }
}

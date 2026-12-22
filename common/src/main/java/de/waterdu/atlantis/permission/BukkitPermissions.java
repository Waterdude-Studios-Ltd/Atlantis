package de.waterdu.atlantis.permission;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Checks permission nodes on a hybrid server, and registers them as Bukkit permissions. Arclight passes the permission
 * checks of the mod loader to Bukkit and does not use their defaults. Bukkit has no operator levels, so a Bukkit
 * permission cannot hold the default of a node: only {@link PermissionDefault#ALL} becomes {@code TRUE} there, and every
 * other default becomes {@code FALSE}. A node with another default is thus set for a player only if a plugin sets it,
 * and {@link #check} uses the default of the check for a node that is not set. Only {@link Permissions} calls this, and
 * only on a hybrid server, so this class never loads where Bukkit is missing.
 */
final class BukkitPermissions {

    private static final Map<String, Permission> OWN = new ConcurrentHashMap<>();
    private static final ClassValue<Optional<Method>> BUKKIT_ENTITY = new ClassValue<>() {

        /**
         * Finds the {@code getBukkitEntity} method of a player class.
         *
         * @param type the class of the player
         * @return the method, or nothing if the class has none
         */
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            try {
                return Optional.of(type.getMethod("getBukkitEntity"));
            } catch (NoSuchMethodException | RuntimeException | LinkageError e) {
                return Optional.empty();
            }
        }
    };
    private static volatile boolean listening;

    private BukkitPermissions() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks a node of a player on a hybrid server.
     * <ul>
     *     <li>If the loader does not pass its checks to Bukkit, the loader decides.</li>
     *     <li>Without a Bukkit player, the default decides.</li>
     *     <li>A value that a plugin sets for the player decides, for each operator level. A permission that a plugin or
     *     {@code permissions.yml} registers for the node decides too, through its own Bukkit default.</li>
     *     <li>Else a permission mod decides, if its answer is not the answer of Bukkit.</li>
     *     <li>Else the default decides, with the exact operator level.</li>
     * </ul>
     * A permission mod that denies a node that no plugin sets gives the same answer as Bukkit, so the default decides
     * then. To deny a node on Arclight, set it with a Bukkit plugin.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod or plugin sets the node
     * @param loader the mod loader, which checks the node with the permission system of the platform
     * @return {@code true} if the player has the node
     */
    static boolean check(ServerPlayer player, String node, PermissionDefault fallback, ModLoaderDelegate loader) {
        BukkitPermissions.ensure(node, fallback);
        if (!loader.forwardsPermissionsToBukkit()) {
            return loader.checkPermission(player, node, fallback);
        }

        var bukkit = BukkitPermissions.bukkitPlayer(player);
        if (bukkit == null) {
            return fallback.test(player);
        }

        var permission = BukkitPermissions.find(node);
        if (bukkit.isPermissionSet(node) || BukkitPermissions.isForeign(node, permission)) {
            return loader.checkPermission(player, node, fallback);
        }

        if (permission == null) {
            return fallback.test(player);
        }

        var allowed = loader.checkPermission(player, node, fallback);
        return allowed == bukkit.hasPermission(node) ? fallback.test(player) : allowed;
    }

    /**
     * Registers the node as a Bukkit permission, if it is not registered yet. The first call also registers every
     * known node that has a default, and every such node that becomes known later. A node without a known default is
     * registered with the default of the check. If Bukkit lost a permission that Atlantis registered, which happens at
     * a reload of Bukkit, every known node that Bukkit lost is registered again. The registration runs on the server
     * thread.
     *
     * @param node the permission node
     * @param fallback the default of the check
     */
    private static void ensure(String node, PermissionDefault fallback) {
        if (!listening) {
            synchronized (BukkitPermissions.class) {
                if (!listening) {
                    listening = true;
                    PermissionRegistry.listen(BukkitPermissions::register);
                }
            }
        }

        var existing = BukkitPermissions.find(node);
        if (existing == null && BukkitPermissions.own(node) != null && BukkitPermissions.isServerThread()) {
            PermissionRegistry.nodes().forEach(BukkitPermissions::register);
        }

        var known = PermissionRegistry.find(node);
        var effective = known != null && known.declared() ? known.fallback() : fallback;
        if (existing == null || (!BukkitPermissions.isForeign(node, existing) && existing.getDefault() != BukkitPermissions.bukkitDefault(effective))) {
            BukkitPermissions.register(node, effective);
        }
    }

    /**
     * Registers the Bukkit permission of a known node, if an owner of the node gives it a default.
     *
     * @param known the known node
     */
    private static void register(PermissionRegistry.Node known) {
        if (known.declared()) {
            BukkitPermissions.register(known.node(), known.fallback());
        }
    }

    /**
     * Registers the Bukkit permission of the node, or updates the default of a permission that Atlantis registered. A
     * permission that Bukkit lost is registered again as the same object, because Bukkit can still hold it as a default.
     * A permission that a plugin registered is not changed. Off the server thread, the registration is queued.
     *
     * @param node the permission node
     * @param fallback the default of the node
     */
    private static void register(String node, PermissionDefault fallback) {
        var server = ServerUtils.server();
        if (server == null) {
            return;
        }

        if (!server.isSameThread()) {
            server.execute(() -> BukkitPermissions.register(node, fallback));
            return;
        }

        try {
            var manager = Bukkit.getPluginManager();
            var existing = manager.getPermission(node);
            if (BukkitPermissions.isForeign(node, existing)) {
                return;
            }

            var bukkitDefault = BukkitPermissions.bukkitDefault(fallback);
            var permission = OWN.computeIfAbsent(BukkitPermissions.key(node), key -> new Permission(node, bukkitDefault));
            if (existing == null) {
                manager.addPermission(permission);
            }

            if (permission.getDefault() != bukkitDefault) {
                permission.setDefault(bukkitDefault);
            }
        } catch (RuntimeException | LinkageError e) {
            AtlantisLogger.warn("Cannot register the Bukkit permission {}: {}", node, e.toString());
        }
    }

    /**
     * @return {@code true} if the current thread is the thread of the running server
     */
    private static boolean isServerThread() {
        var server = ServerUtils.server();
        return server != null && server.isSameThread();
    }

    /**
     * Finds the Bukkit permission of a node.
     *
     * @param node the permission node
     * @return the permission, or {@code null} if none is registered
     */
    private static @Nullable Permission find(String node) {
        try {
            return Bukkit.getPluginManager().getPermission(node);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * Checks if a plugin or {@code permissions.yml} registered a Bukkit permission.
     *
     * @param node the permission node
     * @param permission the registered permission of the node, or {@code null} if there is none
     * @return {@code true} if the permission exists and Atlantis did not register it
     */
    private static boolean isForeign(String node, @Nullable Permission permission) {
        return permission != null && permission != BukkitPermissions.own(node);
    }

    /**
     * @param node the permission node
     * @return the permission that Atlantis made for the node, also when Bukkit lost it, or {@code null} if there is none
     */
    private static @Nullable Permission own(String node) {
        return OWN.get(BukkitPermissions.key(node));
    }

    /**
     * @param node the permission node
     * @return the node in lower case, as Bukkit compares permissions
     */
    private static String key(String node) {
        return node.toLowerCase(Locale.ENGLISH);
    }

    /**
     * Forgets the registered permissions, so that each test starts as a new server.
     */
    static void resetForTesting() {
        listening = false;
        OWN.clear();
    }

    /**
     * Gets the Bukkit player from the {@code getBukkitEntity} method that CraftBukkit adds to each entity. A joining
     * player gets the commands before the player is in the player list, so {@link Bukkit#getPlayer(UUID)} is only used
     * without that method.
     *
     * @param player the player
     * @return the Bukkit player of the player, or {@code null} if Bukkit does not know the player
     */
    private static @Nullable Player bukkitPlayer(ServerPlayer player) {
        var method = BUKKIT_ENTITY.get(player.getClass()).orElse(null);
        if (method == null) {
            return BukkitPermissions.listedPlayer(player);
        }

        try {
            return method.invoke(player) instanceof Player bukkit ? bukkit : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return BukkitPermissions.listedPlayer(player);
        }
    }

    /**
     * @param player the player
     * @return the Bukkit player with the UUID of the player, or {@code null} if none is in the player list
     */
    private static @Nullable Player listedPlayer(ServerPlayer player) {
        try {
            return Bukkit.getPlayer(player.getUUID());
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * @param fallback the default of a node
     * @return {@code TRUE} for {@link PermissionDefault#ALL}, else {@code FALSE}
     */
    private static org.bukkit.permissions.PermissionDefault bukkitDefault(PermissionDefault fallback) {
        return fallback == PermissionDefault.ALL ? org.bukkit.permissions.PermissionDefault.TRUE : org.bukkit.permissions.PermissionDefault.FALSE;
    }
}

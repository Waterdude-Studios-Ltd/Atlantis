package de.waterdu.atlantis.mod.impl.neoforge.modloader.permission;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.handler.IPermissionHandler;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registers the known permission nodes with NeoForge's {@link PermissionAPI} and checks nodes through it.
 * {@code PermissionAPI} refuses nodes that were not registered when the server started, but the permission handlers
 * behind it (the default handler, LuckPerms and Arclight's handler) answer any node. So a node that is not registered
 * is checked with the active handler directly, which it reads from the private field {@code PermissionAPI.activeHandler}.
 * Tested with NeoForge 21.1.265.
 */
public final class NeoForgePermissions {

    private static final ResourceLocation ARCLIGHT_HANDLER = ResourceLocation.fromNamespaceAndPath("arclight", "permission");
    private static final Set<String> REGISTERED = ConcurrentHashMap.newKeySet();
    private static final @Nullable MethodHandle ACTIVE_HANDLER = NeoForgePermissions.findActiveHandler();

    private NeoForgePermissions() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Registers each known node, with its known default. Nodes that another mod registered already are skipped.
     *
     * @param event the event that gathers the permission nodes
     */
    public static void gather(PermissionGatherEvent.Nodes event) {
        REGISTERED.clear();
        var present = event.getNodes();
        for (var known : PermissionRegistry.nodes()) {
            var node = NeoForgePermissions.node(known.node(), known.fallback());
            if (present.contains(node)) {
                AtlantisLogger.debug("The permission node {} is registered by another mod already.", known.node());
            } else {
                event.addNodes(node);
            }

            REGISTERED.add(known.node());
        }
    }

    /**
     * Checks a node of an online player.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node
     */
    public static boolean check(ServerPlayer player, String node, PermissionDefault fallback) {
        var permissionNode = NeoForgePermissions.node(node, fallback);
        if (REGISTERED.contains(node)) {
            return PermissionAPI.getPermission(player, permissionNode);
        }

        var handler = NeoForgePermissions.activeHandler();
        return handler == null ? fallback.test(player) : handler.getPermission(player, permissionNode);
    }

    /**
     * Checks a node of an offline player.
     *
     * @param server the running server
     * @param uuid the UUID of the player
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return a completed future with {@code true} if the player has the node
     */
    public static CompletableFuture<Boolean> checkOffline(MinecraftServer server, UUID uuid, String node, PermissionDefault fallback) {
        var permissionNode = new PermissionNode<>(NeoForgePermissions.namespace(node), NeoForgePermissions.path(node), PermissionTypes.BOOLEAN, (player, id, context) -> player != null ? fallback.test(player) : NeoForgePermissions.offlineDefault(server, id, fallback));
        if (REGISTERED.contains(node)) {
            return CompletableFuture.completedFuture(PermissionAPI.getOfflinePermission(uuid, permissionNode));
        }

        var handler = NeoForgePermissions.activeHandler();
        return CompletableFuture.completedFuture(handler == null ? NeoForgePermissions.offlineDefault(server, uuid, fallback) : handler.getOfflinePermission(uuid, permissionNode));
    }

    /**
     * Checks if the active handler is the one of Arclight, which asks Bukkit for each boolean node of an online player.
     * Arclight installs it only with {@code compatibility.forward-permission = true}.
     *
     * @return {@code true} if Bukkit answers the checks, or if the active handler cannot be read
     */
    public static boolean forwardsToBukkit() {
        return NeoForgePermissions.forwardsToBukkit(NeoForgePermissions.activeHandler());
    }

    /**
     * Checks if a handler is the one of Arclight. A handler that cannot be read counts as the one of Arclight, because
     * that is its default, and Bukkit would otherwise deny each operator node.
     *
     * @param handler the active handler, or {@code null} if it cannot be read
     * @return {@code true} if Bukkit answers the checks of the handler, or if there is no handler
     */
    @ApiStatus.Internal
    public static boolean forwardsToBukkit(@Nullable IPermissionHandler handler) {
        return handler == null || ARCLIGHT_HANDLER.equals(handler.getIdentifier());
    }

    /**
     * Makes a boolean node whose default resolver checks the default.
     *
     * @param node the name of the node
     * @param fallback the default
     * @return the node
     */
    private static PermissionNode<Boolean> node(String node, PermissionDefault fallback) {
        return new PermissionNode<>(NeoForgePermissions.namespace(node), NeoForgePermissions.path(node), PermissionTypes.BOOLEAN, (player, uuid, context) -> fallback.test(player));
    }

    /**
     * Checks the default against the operator level of the profile of an offline player.
     *
     * @param server the running server
     * @param uuid the UUID of the player
     * @param fallback the default
     * @return {@code true} if the default gives the permission
     */
    private static boolean offlineDefault(MinecraftServer server, UUID uuid, PermissionDefault fallback) {
        if (fallback == PermissionDefault.ALL || fallback == PermissionDefault.NONE) {
            return fallback == PermissionDefault.ALL;
        }

        var profile = server.getProfileCache() == null ? null : server.getProfileCache().get(uuid).orElse(null);
        return profile != null && fallback.test(server.getProfilePermissions(profile));
    }

    /**
     * @param node the name of a node
     * @return the part before the first dot
     */
    private static String namespace(String node) {
        var dot = node.indexOf('.');
        return dot < 0 ? node : node.substring(0, dot);
    }

    /**
     * @param node the name of a node
     * @return the part after the first dot
     */
    private static String path(String node) {
        var dot = node.indexOf('.');
        return dot < 0 ? "" : node.substring(dot + 1);
    }

    /**
     * @return the active permission handler, or {@code null} before the first server start or if it cannot be read
     */
    private static @Nullable IPermissionHandler activeHandler() {
        if (ACTIVE_HANDLER == null) {
            return null;
        }
        try {
            return (IPermissionHandler) ACTIVE_HANDLER.invokeExact();
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Finds the getter of {@code PermissionAPI.activeHandler}.
     *
     * @return the getter, or {@code null} if the field cannot be read
     */
    private static @Nullable MethodHandle findActiveHandler() {
        try {
            return MethodHandles.privateLookupIn(PermissionAPI.class, MethodHandles.lookup()).findStaticGetter(PermissionAPI.class, "activeHandler", IPermissionHandler.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            AtlantisLogger.warn("Cannot read the active NeoForge permission handler. Permission nodes that are not registered use their defaults: {}", e.toString());
            return null;
        }
    }
}

package de.waterdu.atlantis.ext.player;

import de.waterdu.atlantis.permission.PermissionDefault;

/**
 * Adds permission checks to players and command sources. The interface is injected into those classes.
 */
public interface PermissionsExt {

    /**
     * Checks the permission node with its known default. Throws an exception on the client player.
     *
     * @param node the permission node
     * @return {@code true} if this player or source has the node. {@code false} for players that are not server
     *     players.
     */
    default boolean hasPermission(String node) {
        return false;
    }

    /**
     * Checks the permission node. Throws an exception on the client player.
     *
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if this player or source has the node. {@code false} for players that are not server
     *     players.
     */
    default boolean hasPermission(String node, PermissionDefault fallback) {
        return false;
    }
}

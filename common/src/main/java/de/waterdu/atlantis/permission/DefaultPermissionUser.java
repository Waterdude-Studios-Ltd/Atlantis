package de.waterdu.atlantis.permission;

import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

import java.util.function.Predicate;

/**
 * Selects the players that have a permission node when no permission handler sets it.
 */
public enum DefaultPermissionUser {

    ALL(player -> true),
    OP(Permissions::isOperator),
    NONE(player -> false),
    ;

    private final Predicate<@Nullable ServerPlayer> test;

    /**
     * @param test checks if a player has the node by default
     */
    DefaultPermissionUser(Predicate<@Nullable ServerPlayer> test) {
        this.test = test;
    }

    /**
     * Checks if the player has the node by default.
     *
     * @param player the player to check, or {@code null} for an offline check. Only {@link #ALL} gives
     *     {@code true} for {@code null}.
     * @return {@code true} if the player has the node
     */
    public boolean test(@Nullable ServerPlayer player) {
        return this.test.test(player);
    }

    /**
     * Checks if the player has the node by default, for a group with a permission level. An operator needs at least
     * that level, from the operator list.
     *
     * @param player the player to check, or {@code null} for an offline check
     * @param permissionLevel the permission level of the group
     * @return {@code true} if the player has the node
     */
    public boolean test(@Nullable ServerPlayer player, int permissionLevel) {
        return this == OP ? Permissions.isOperator(player, permissionLevel) : this.test(player);
    }
}

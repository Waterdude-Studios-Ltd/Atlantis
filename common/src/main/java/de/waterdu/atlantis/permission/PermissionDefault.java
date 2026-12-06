package de.waterdu.atlantis.permission;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Gives the value of a permission when no permission mod sets it. The operator levels are the vanilla levels of
 * {@code Commands.LEVEL_*}.
 */
public enum PermissionDefault {

    ALL(0),
    NONE(-1),
    MODERATOR(1),
    GAMEMASTER(2),
    ADMIN(3),
    OWNER(4);

    private final int level;

    PermissionDefault(int level) {
        this.level = level;
    }

    /**
     * @return the lowest operator level that has the permission. {@code 0} for {@link #ALL}, {@code -1} for
     *     {@link #NONE}.
     */
    public int level() {
        return this.level;
    }

    /**
     * Checks the default for a player.
     *
     * @param player the player, or {@code null} for a check without an online player
     * @return {@code true} if the default gives the permission. Without a player, only {@link #ALL} gives it.
     */
    public boolean test(@Nullable ServerPlayer player) {
        if (this == ALL) {
            return true;
        }
        return player != null && this != NONE && player.hasPermissions(this.level);
    }

    /**
     * Checks the default for a command source with its permission level.
     *
     * @param source the command source
     * @return {@code true} if the default gives the permission
     */
    public boolean test(CommandSourceStack source) {
        if (this == ALL) {
            return true;
        }
        return this != NONE && source.hasPermission(this.level);
    }

    /**
     * Checks the default for a permission level.
     *
     * @param level the permission level of the source
     * @return {@code true} if the default gives the permission
     */
    public boolean test(int level) {
        if (this == ALL) {
            return true;
        }
        return this != NONE && level >= this.level;
    }

    /**
     * Gets the stricter of two defaults. {@link #NONE} is the strictest, then the higher operator levels.
     *
     * @param other the other default
     * @return the default that gives the permission to fewer players
     */
    public PermissionDefault stricter(PermissionDefault other) {
        return this.rank() >= other.rank() ? this : other;
    }

    /**
     * @return the strictness of the default, higher is stricter
     */
    private int rank() {
        return this == NONE ? Integer.MAX_VALUE : this.level;
    }
}

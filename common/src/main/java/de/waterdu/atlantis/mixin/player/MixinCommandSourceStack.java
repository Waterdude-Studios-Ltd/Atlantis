package de.waterdu.atlantis.mixin.player;

import de.waterdu.atlantis.ext.player.PermissionsExt;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Implements {@link PermissionsExt} on {@link CommandSourceStack}.
 */
@Mixin(CommandSourceStack.class)
public abstract class MixinCommandSourceStack implements PermissionsExt {

    /**
     * Checks the permission node with {@link Permissions#hasPermission(CommandSourceStack, String)}.
     *
     * @param node the permission node
     * @return {@code true} if this source has the node
     */
    @Override
    public boolean hasPermission(String node) {
        return Permissions.hasPermission(this.self(), node);
    }

    /**
     * Checks the permission node with {@link Permissions#check(CommandSourceStack, String, PermissionDefault)}.
     *
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if this source has the node
     */
    @Override
    public boolean hasPermission(String node, PermissionDefault fallback) {
        return Permissions.check(this.self(), node, fallback);
    }

    /**
     * @return this mixin cast to {@link CommandSourceStack}
     */
    @Unique
    private CommandSourceStack self() {
        return (CommandSourceStack) (Object) this;
    }
}

package de.waterdu.atlantis.mixin.player;

import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Gives access to the permission level of a {@link CommandSourceStack}. Arclight changes the result of
 * {@code hasPermission(int)}, but not this field.
 */
@Mixin(CommandSourceStack.class)
public interface MixinCommandSourceStackLevel {

    /**
     * @return the permission level of the source
     */
    @Accessor("permissionLevel")
    int atlantis$getPermissionLevel();
}

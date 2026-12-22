package de.waterdu.tridentbroken.mixin;

import net.minecraft.server.ServerInterface;
import org.spongepowered.asm.mixin.Mixin;

/**
 * A broken mixin: its target is an interface, but it is a class. Its config is not required, so Mixin only logs the
 * error.
 */
@Mixin(ServerInterface.class)
public abstract class InterfaceMixin {}

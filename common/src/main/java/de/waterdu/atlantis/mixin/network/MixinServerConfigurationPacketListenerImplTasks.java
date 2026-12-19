package de.waterdu.atlantis.mixin.network;

import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Gives access to {@code finishCurrentTask} of a {@link ServerConfigurationPacketListenerImpl}, which vanilla and Fabric
 * keep private and NeoForge makes public. Atlantis finishes its own configuration task with it, as vanilla finishes its
 * tasks.
 */
@Mixin(ServerConfigurationPacketListenerImpl.class)
public interface MixinServerConfigurationPacketListenerImplTasks {

    /**
     * Finishes the current task and starts the next one.
     *
     * @param type the type of the current task
     * @throws IllegalStateException if the current task has another type
     */
    @Invoker("finishCurrentTask")
    void atlantis$finishCurrentTask(ConfigurationTask.Type type);
}

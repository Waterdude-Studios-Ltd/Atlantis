package de.waterdu.atlantis.mixin.network.client;

import de.waterdu.atlantis.client.network.ClientNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl;
import net.minecraft.client.multiplayer.CommonListenerCookie;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tells {@link ClientNetwork} that a configuration of a connection starts: at the join, and at each reconfiguration,
 * for example when a proxy moves the player to another server. The client then forgets the addons whose messages were
 * on, until the hello request of the new configuration says them again, forgets the synced values, and fails the
 * requests that wait for a reply.
 */
@Mixin(ClientConfigurationPacketListenerImpl.class)
public abstract class MixinClientConfigurationPacketListenerImpl {

    /**
     * Passes the connection of the new configuration listener to the client network.
     *
     * @param minecraft the client
     * @param connection the connection
     * @param cookie the data of the connection that the listeners share
     * @param ci the callback info
     */
    @Inject(method = "<init>", at = @At("TAIL"))
    private void atlantis$startConfiguration(Minecraft minecraft, Connection connection, CommonListenerCookie cookie, CallbackInfo ci) {
        ClientNetwork.onConfigurationStart(connection);
    }
}

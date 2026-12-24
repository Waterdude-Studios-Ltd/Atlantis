package de.waterdu.atlantis.client;

import de.waterdu.atlantis.client.network.ClientChannel;
import de.waterdu.atlantis.client.network.ClientNetwork;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.Frames;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;

/**
 * Starts the client side of Atlantis on Fabric. It is the {@code client} entry point, so a dedicated server never loads
 * it. The payload types of the channel are registered for both sides by {@code FabricProxy}.
 */
public final class AtlantisFabricClient implements ClientModInitializer {

    /**
     * Installs the Fabric {@link ClientChannel}, registers the client receivers of the channel for the configuration
     * phase and the game, and runs {@link ClientNetwork#tick()} at the end of each client tick. The receivers are also
     * what tells the server that this client can get the channel. Fabric runs the game receiver on the client main
     * thread, maybe after the client dropped its player: then the frame is dropped. Then it connects the client events
     * to Fabric API. Last, it starts the client with {@link AtlantisClient#start(ClientDelegate)}, which runs the
     * {@code @Addon.Client} method of each addon. Fabric runs every {@code client} entry point after every
     * {@code main} entry point, so the addons are set up already, and before the options of the game exist, so the
     * addons can still register key bindings.
     */
    @Override
    public void onInitializeClient() {
        ClientNetwork.install(new Channel());
        ClientConfigurationNetworking.registerGlobalReceiver(AtlantisFrame.TYPE, (payload, context) -> Frames.receiveOnClient(context.networkHandler(), payload.data()));
        ClientPlayNetworking.registerGlobalReceiver(AtlantisFrame.TYPE, (payload, context) -> {
            var player = context.client().player;
            if (player != null) {
                Frames.receiveOnClient(player.connection, payload.data());
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(__ -> ClientNetwork.tick());

        var delegate = new FabricClientDelegate();
        delegate.listen();
        AtlantisClient.start(delegate);
    }

    /**
     * The client side of the {@code atlantis:main} channel on Fabric.
     */
    private static final class Channel implements ClientChannel {

        /**
         * Checks if the server has the channel, with {@code canSend} of the phase of the listener. Fabric reads the
         * channels of the connection of the phase that runs, which is the connection of the listener.
         *
         * @param listener the client listener of the connection
         * @return {@code true} if the server said that it can get the channel
         */
        @Override
        public boolean canSend(PacketListener listener) {
            try {
                if (listener instanceof ClientConfigurationPacketListenerImpl) {
                    return ClientConfigurationNetworking.canSend(AtlantisFrame.TYPE);
                }
                return listener instanceof ClientPacketListener && ClientPlayNetworking.canSend(AtlantisFrame.TYPE);
            } catch (IllegalStateException e) {
                return false;
            }
        }

        /**
         * Sends one frame to the server.
         *
         * @param listener the client listener of the connection
         * @param frame the data of the frame
         */
        @Override
        public void send(PacketListener listener, byte[] frame) {
            ((ClientCommonPacketListenerImpl) listener).send(new ServerboundCustomPayloadPacket(new AtlantisFrame(frame)));
        }
    }
}

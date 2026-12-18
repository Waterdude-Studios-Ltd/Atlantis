package de.waterdu.atlantis.client;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.client.network.ClientChannel;
import de.waterdu.atlantis.client.network.ClientNetwork;
import de.waterdu.atlantis.network.internal.AtlantisFrame;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Starts the client side of Atlantis on NeoForge. NeoForge constructs it only on a client, after
 * {@code AtlantisNeoForge}. The channel itself is registered for both sides by {@code NeoForgeProxy}.
 */
@Mod(value = Atlantis.ID, dist = Dist.CLIENT)
public final class AtlantisNeoForgeClient {

    /**
     * Installs the NeoForge {@link ClientChannel}, and runs {@link ClientNetwork#tick()} at the end of each client
     * tick.
     */
    public AtlantisNeoForgeClient() {
        ClientNetwork.install(new Channel());
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, __ -> ClientNetwork.tick());
    }

    /**
     * The client side of the {@code atlantis:main} channel on NeoForge.
     */
    private static final class Channel implements ClientChannel {

        /**
         * Checks if the server has the channel in the phase of the listener, with {@code hasChannel}.
         *
         * @param listener the client listener of the connection
         * @return {@code true} if NeoForge can send the channel to the server
         */
        @Override
        public boolean canSend(PacketListener listener) {
            return listener instanceof ClientCommonPacketListenerImpl common && common.hasChannel(AtlantisFrame.TYPE);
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

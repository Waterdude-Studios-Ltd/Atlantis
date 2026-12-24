package de.waterdu.atlantis.client;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.client.network.ClientChannel;
import de.waterdu.atlantis.client.network.ClientNetwork;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.payload.MinecraftRegisterPayload;

import java.util.Set;

/**
 * Starts the client side of Atlantis on NeoForge. NeoForge constructs it only on a client, after
 * {@code AtlantisNeoForge}. The channel itself is registered for both sides by {@code NeoForgeProxy}.
 */
@Mod(value = Atlantis.ID, dist = Dist.CLIENT)
public final class AtlantisNeoForgeClient {

    /**
     * Installs the NeoForge {@link ClientChannel}, runs {@link ClientNetwork#tick()} at the end of each client tick,
     * and registers the channel in the game of a server that is not NeoForge, at each login. Then it connects the
     * client events to NeoForge, and listens to {@code RegisterKeyMappingsEvent} on the mod bus, to register the key
     * bindings of the addons. Last, it starts the client with {@link AtlantisClient#start(ClientDelegate)}, which runs
     * the {@code @Addon.Client} method of each addon. NeoForge constructs this class during mod construction,
     * after {@code AtlantisNeoForge}, which set the addons up, and before the client registration events, such as
     * {@code RegisterKeyMappingsEvent} and {@code RegisterClientReloadListenersEvent}.
     *
     * @param modBus the event bus of Atlantis
     */
    public AtlantisNeoForgeClient(IEventBus modBus) {
        ClientNetwork.install(new Channel());
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, __ -> ClientNetwork.tick());
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingIn.class, event -> AtlantisNeoForgeClient.registerInGame(event.getPlayer().connection));

        var delegate = new NeoForgeClientDelegate();
        delegate.listen(modBus);
        AtlantisClient.start(delegate);
    }

    /**
     * Tells a server that is not NeoForge, such as a Fabric server, that this client can get {@code atlantis:main} in
     * the game. A Fabric server lets a mod send on a channel in the game only after the client registered it in the
     * game. NeoForge sends the register of its game channels at the end of the configuration, so a Fabric server puts
     * it into the configuration and drops it, and its {@code canSend} stays {@code false} for the whole game. Thus
     * this client sends a {@code minecraft:register} for the channel again when the game starts, at each login, also
     * after a reconfiguration. A NeoForge server negotiates the channel in the configuration, so it gets nothing. A
     * vanilla server ignores the register.
     * <p>
     * Checked against NeoForge 21.1.265: {@link MinecraftRegisterPayload} is NeoForge-internal
     * ({@code @ApiStatus.Internal}). It is one of the built-in payloads of {@code NetworkRegistry}, so
     * {@code NetworkRegistry.checkPacket} lets the client send it on every connection.
     * {@code ClientPacketListener.getConnectionType()} is a NeoForge patch, and {@code ClientHooks.firePlayerLogin}
     * fires {@link ClientPlayerNetworkEvent.LoggingIn} from {@code handleLogin}, on the client main thread.
     *
     * @param listener the game listener of the connection
     */
    private static void registerInGame(ClientPacketListener listener) {
        if (listener.getConnectionType().isOther()) {
            listener.send(new ServerboundCustomPayloadPacket(new MinecraftRegisterPayload(Set.of(AtlantisFrame.ID))));
        }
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

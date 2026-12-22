package de.waterdu.atlantis.gametest.pixelmon;

import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.ShowTeamSelectPacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Records the packets that the server sends to each player. Pixelmon stops every packet on a GameTest server before it
 * reaches the connection, so the tests cannot read them there.
 */
public final class SentPackets {

    private static final Map<ServerCommonPacketListenerImpl, List<Packet<?>>> PACKETS = new WeakHashMap<>();
    private static final Set<ServerCommonPacketListenerImpl> BROKEN = Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * Prevents instantiation.
     */
    private SentPackets() {}

    /**
     * Makes the packet that opens a team selection fail for a player, as code of Pixelmon does that does not fit to another
     * version.
     *
     * @param listener the listener of the connection
     */
    static synchronized void breakConnection(ServerCommonPacketListenerImpl listener) {
        BROKEN.add(listener);
    }

    /**
     * Records a packet.
     *
     * @param listener the listener of the connection that sends the packet
     * @param packet the packet
     * @throws NoSuchMethodError if the connection is broken for a test
     */
    public static synchronized void record(ServerCommonPacketListenerImpl listener, Packet<?> packet) {
        if (BROKEN.contains(listener) && packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof ShowTeamSelectPacket) {
            throw new NoSuchMethodError("Broken for a test");
        }

        PACKETS.computeIfAbsent(listener, key -> new ArrayList<>()).add(packet);
    }

    /**
     * Gives the packets since the last call and forgets them.
     *
     * @param listener the listener of the connection
     * @return the packets, in the order they were sent
     */
    static synchronized List<Packet<?>> drain(ServerCommonPacketListenerImpl listener) {
        var packets = PACKETS.remove(listener);
        return packets == null ? List.of() : packets;
    }
}

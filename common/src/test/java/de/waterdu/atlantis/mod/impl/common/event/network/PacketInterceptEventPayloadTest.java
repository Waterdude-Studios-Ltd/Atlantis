package de.waterdu.atlantis.mod.impl.common.event.network;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.BrandPayload;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link PacketInterceptEventPayload} without a connection.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PacketInterceptEventPayloadTest {

    /**
     * Checks that a replaced packet also replaces the custom payload, and that a packet without one clears it.
     */
    @Test
    void replacingThePacketReplacesTheCustomPayload() {
        var payload = new PacketInterceptEventPayload(null, null, new ClientboundCustomPayloadPacket(new BrandPayload("first")));
        var second = new BrandPayload("second");

        payload.setPacket(new ClientboundCustomPayloadPacket(second));
        assertThat(payload.<BrandPayload>customPacket()).isSameAs(second);

        payload.setPacket(new ClientboundSetTimePacket(1L, 1L, true));
        assertThat(payload.isCustomPacket()).isFalse();
    }
}

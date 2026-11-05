package de.waterdu.atlantis.util.network;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import io.netty.channel.local.LocalAddress;
import de.waterdu.atlantis.util.entity.PlayerReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link NetworkUtils}.
 */
@ExtendWith(AtlantisTestEnvironment.class)
class NetworkUtilsTest {

    /**
     * Checks that {@link NetworkUtils#addressToIP} gives the IPv4 address with no port.
     *
     * @throws UnknownHostException if the address cannot be parsed
     */
    @Test
    void ipv4() throws UnknownHostException {
        var address = new InetSocketAddress(InetAddress.getByName("192.168.0.12"), 25565);

        assertThat(NetworkUtils.addressToIP(address)).isEqualTo("192.168.0.12");
    }

    /**
     * Checks that {@link NetworkUtils#addressToIP} gives the full form of an IPv6 address with no port.
     *
     * @throws UnknownHostException if the address cannot be parsed
     */
    @Test
    void ipv6() throws UnknownHostException {
        var address = new InetSocketAddress(InetAddress.getByName("::1"), 25565);

        assertThat(NetworkUtils.addressToIP(address)).isEqualTo("0:0:0:0:0:0:0:1");
    }

    /**
     * Checks that {@link NetworkUtils#addressToIP} gives the host name of an unresolved address.
     */
    @Test
    void unresolvedHost() {
        assertThat(NetworkUtils.addressToIP(InetSocketAddress.createUnresolved("example.com", 25565))).isEqualTo("example.com");
    }

    /**
     * Checks that {@link NetworkUtils#addressToIP} gives the string form of a local channel address.
     */
    @Test
    void localChannel() {
        var address = new LocalAddress("local-test");

        assertThat(NetworkUtils.addressToIP(address)).isEqualTo(address.toString());
    }

    /**
     * Checks that two logins from the same host with different ports count as one address, and that the sets of
     * players cannot be changed.
     *
     * @throws UnknownHostException if the address cannot be parsed
     */
    @Test
    void addressesIgnoreThePort() throws UnknownHostException {
        var host = InetAddress.getByName("10.20.30.40");
        var player = PlayerReference.get(UUID.randomUUID());

        NetworkUtils.record(player, new InetSocketAddress(host, 50001));
        NetworkUtils.record(player, new InetSocketAddress(host, 50002));

        var players = NetworkUtils.player(new InetSocketAddress(host, 60000));
        assertThat(players).containsExactly(player);
        assertThat(NetworkUtils.player("10.20.30.40")).containsExactly(player);
        assertThatThrownBy(() -> players.add(PlayerReference.get(UUID.randomUUID()))).isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * Checks that an unknown IP gives an empty set that cannot be changed.
     */
    @Test
    void unknownIpsGiveAnEmptySetThatCannotChange() {
        var players = NetworkUtils.player("203.0.113.99");

        assertThat(players).isEmpty();
        assertThatThrownBy(() -> players.add(PlayerReference.get(UUID.randomUUID()))).isInstanceOf(UnsupportedOperationException.class);
    }
}

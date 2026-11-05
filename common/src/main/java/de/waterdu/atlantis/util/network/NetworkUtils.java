package de.waterdu.atlantis.util.network;

import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerPlayer;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Records the network addresses and IPs of the players that log in, and finds players by address or IP.
 */
public final class NetworkUtils {

    private static final Map<PlayerReference, Optional<SocketAddress>> ADDRESS_MAP = new ConcurrentHashMap<>();
    private static final Map<PlayerReference, Optional<String>> IP_MAP = new ConcurrentHashMap<>();

    private static final Map<SocketAddress, Set<PlayerReference>> INVERSE_ADDRESS_MAP = new ConcurrentHashMap<>();
    private static final Map<String, Set<PlayerReference>> INVERSE_IP_MAP = new ConcurrentHashMap<>();

    private NetworkUtils() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Atlantis calls this when a player logs in. The entries stay after the player logs out, so the history of each
     * address and IP grows only by the players that use it.
     */
    public static void addAddress(ServerPlayer player) {
        var address = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection().getRemoteAddress();
        NetworkUtils.record(PlayerReference.get(player), address);
    }

    /**
     * Records that the player logged in from the address. Addresses are stored without their port, because the port
     * of a client changes with each connection.
     *
     * @param reference the player
     * @param address the address of the connection
     */
    static void record(PlayerReference reference, SocketAddress address) {
        var host = NetworkUtils.withoutPort(address);
        var ip = NetworkUtils.addressToIP(address);
        NetworkUtils.ADDRESS_MAP.put(reference, Optional.of(address));
        NetworkUtils.INVERSE_ADDRESS_MAP.computeIfAbsent(host, k -> ConcurrentHashMap.newKeySet()).add(reference);
        NetworkUtils.IP_MAP.put(reference, Optional.of(ip));
        NetworkUtils.INVERSE_IP_MAP.computeIfAbsent(ip, k -> ConcurrentHashMap.newKeySet()).add(reference);
    }

    /**
     * Removes the port from an {@link InetSocketAddress}. Other addresses stay as they are.
     *
     * @param address the address
     * @return the address with port 0
     */
    private static SocketAddress withoutPort(SocketAddress address) {
        if (address instanceof InetSocketAddress inet) {
            return inet.getAddress() != null ? new InetSocketAddress(inet.getAddress(), 0) : InetSocketAddress.createUnresolved(inet.getHostString(), 0);
        }
        return address;
    }

    /**
     * Gets the last address that the player logged in from. The cast to {@code T} is not checked.
     *
     * @param reference the player
     * @param <T> the type of the address
     * @return the address, or an empty {@link Optional} if the player did not log in since the server started
     */
    @SuppressWarnings("unchecked")
    public static <T extends SocketAddress> Optional<T> address(PlayerReference reference) {
        return (Optional<T>) NetworkUtils.ADDRESS_MAP.getOrDefault(reference, Optional.empty());
    }

    /**
     * Gets the last IP that the player logged in from.
     *
     * @param reference the player
     * @return the IP, or an empty {@link Optional} if the player did not log in since the server started
     */
    public static Optional<String> ip(PlayerReference reference) {
        return NetworkUtils.IP_MAP.getOrDefault(reference, Optional.empty());
    }

    /**
     * Gets the players that logged in from the host of this address since the server started. The port does not
     * matter.
     *
     * @param address the address
     * @return a read-only view of the players
     */
    public static Set<PlayerReference> player(SocketAddress address) {
        var players = NetworkUtils.INVERSE_ADDRESS_MAP.get(NetworkUtils.withoutPort(address));
        return players == null ? Set.of() : Collections.unmodifiableSet(players);
    }

    /**
     * Gets the players that logged in from this IP since the server started.
     *
     * @param ip the IP
     * @return a read-only view of the players
     */
    public static Set<PlayerReference> player(String ip) {
        var players = NetworkUtils.INVERSE_IP_MAP.get(ip);
        return players == null ? Set.of() : Collections.unmodifiableSet(players);
    }

    /**
     * Gets the IP of an address. For an {@link InetSocketAddress} this is the host address, or the host name if it
     * is not resolved. For other addresses it is {@link SocketAddress#toString()}.
     *
     * @param address the address
     * @return the IP as text
     */
    public static String addressToIP(SocketAddress address) {
        if (address instanceof InetSocketAddress inet) {
            return inet.getAddress() != null ? inet.getAddress().getHostAddress() : inet.getHostString();
        }
        return address.toString();
    }
}

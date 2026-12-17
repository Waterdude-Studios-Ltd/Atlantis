package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.ApiStatus;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Keeps a creative client from writing the buttons of a closed page into the real inventory.
 * <p>
 * While a page that is not draggable is open, the client holds the button displays, or nothing, in its own copy of
 * the player inventory. A creative client sends the contents of its inventory slots to the server when the creative
 * screen opens, and the server takes them as they are. If the creative screen opens after a page closes, but before
 * the client gets the real items again, the server would replace the real items with button icons or clear them.
 * Thus, from the close of the page until the client answers a ping that the server sends after the real items, the
 * server refuses creative slot packets. A refused packet makes the guard send the real items again, with a new ping.
 */
@ApiStatus.Internal
public final class CreativeSlotGuard {

    /**
     * The ticks after which a guard without an answer ends, so that a client that does not answer pings can still use
     * its creative inventory.
     */
    static final int TIMEOUT_TICKS = 600;

    private static final Map<UUID, Guard> GUARDS = new ConcurrentHashMap<>();

    private CreativeSlotGuard() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Starts a guard after the real items of the player inventory went to the client, and sends the ping that ends
     * it. Call it on the server thread.
     *
     * @param player the player whose page closed
     */
    public static void start(ServerPlayer player) {
        var id = ThreadLocalRandom.current().nextInt();
        GUARDS.put(player.getUUID(), new Guard(id, player.server.getTickCount() + TIMEOUT_TICKS));
        player.connection.send(new ClientboundPingPacket(id));
    }

    /**
     * Checks a creative slot packet of the player. Call it on the server thread, before the server sets the slot.
     *
     * @param player the player that sent the packet
     * @return {@code true} if the server must ignore the packet
     */
    public static boolean refuses(ServerPlayer player) {
        var uuid = player.getUUID();
        var guard = GUARDS.get(uuid);
        if (guard == null) {
            return false;
        }

        if (player.server.getTickCount() > guard.until) {
            GUARDS.remove(uuid, guard);
            return false;
        }

        guard.refused = true;
        return true;
    }

    /**
     * Handles a pong of the player. A pong for the ping of the guard ends the guard on the server thread, after the
     * packets that the client sent before it. If the guard refused a packet, it sends the real items again and starts
     * a new guard instead, so that the client shows what the server has.
     *
     * @param player the player that sent the pong
     * @param id the ID of the pong
     */
    public static void pong(ServerPlayer player, int id) {
        var uuid = player.getUUID();
        var guard = GUARDS.get(uuid);
        if (guard == null || guard.id != id) {
            return;
        }

        player.server.execute(() -> {
            if (!GUARDS.remove(uuid, guard) || !guard.refused || player.hasDisconnected()) {
                return;
            }

            player.inventoryMenu.sendAllDataToRemote();
            CreativeSlotGuard.start(player);
        });
    }

    /**
     * Ends the guard of a player who logs out.
     *
     * @param uuid the UUID of the player
     */
    public static void forget(UUID uuid) {
        GUARDS.remove(uuid);
    }

    /**
     * Checks if a guard of the player waits for its pong.
     *
     * @param uuid the UUID of the player
     * @return {@code true} if creative slot packets of the player are refused now
     */
    public static boolean isGuarded(UUID uuid) {
        return GUARDS.containsKey(uuid);
    }

    /**
     * The guard of one player.
     */
    private static final class Guard {

        private final int id;
        private final int until;
        private volatile boolean refused;

        /**
         * Creates a guard.
         *
         * @param id the ID of the ping that ends the guard
         * @param until the last server tick of the guard
         */
        private Guard(int id, int until) {
            this.id = id;
            this.until = until;
        }
    }
}

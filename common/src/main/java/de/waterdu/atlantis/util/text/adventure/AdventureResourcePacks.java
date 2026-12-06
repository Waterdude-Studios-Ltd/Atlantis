package de.waterdu.atlantis.util.text.adventure;

import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.kyori.adventure.resource.ResourcePackCallback;
import net.kyori.adventure.resource.ResourcePackStatus;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Calls the callbacks of resource pack requests when the client answers. A callback is kept until its pack reaches a
 * final status or the player logs out.
 */
final class AdventureResourcePacks {

    private static final Map<UUID, Map<UUID, ResourcePackCallback>> CALLBACKS = new ConcurrentHashMap<>();

    private AdventureResourcePacks() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Keeps the callback of a resource pack that was sent to a player. Does nothing for
     * {@link ResourcePackCallback#noOp()}.
     *
     * @param player the UUID of the player
     * @param pack the ID of the resource pack
     * @param callback the callback
     */
    static void track(UUID player, UUID pack, ResourcePackCallback callback) {
        if (callback == ResourcePackCallback.noOp()) {
            return;
        }

        AdventureResourcePacks.CALLBACKS.computeIfAbsent(player, key -> new ConcurrentHashMap<>()).put(pack, callback);
    }

    /**
     * Calls the callback of the resource pack in the answer of a player on the server thread.
     *
     * @param player the UUID of the player
     * @param packet the answer of the client
     */
    static void handle(UUID player, ServerboundResourcePackPacket packet) {
        var callbacks = AdventureResourcePacks.CALLBACKS.get(player);
        if (callbacks == null) {
            return;
        }

        var callback = packet.action().isTerminal() ? callbacks.remove(packet.id()) : callbacks.get(packet.id());
        if (callback == null) {
            return;
        }

        var status = ResourcePackStatus.valueOf(packet.action().name());
        Concurrency.sync(() -> callback.packEventReceived(packet.id(), status, Audiences.player(player)));
    }

    /**
     * Removes the callbacks of a player, for example when the player logs out.
     *
     * @param player the UUID of the player
     */
    static void forget(UUID player) {
        AdventureResourcePacks.CALLBACKS.remove(player);
    }
}

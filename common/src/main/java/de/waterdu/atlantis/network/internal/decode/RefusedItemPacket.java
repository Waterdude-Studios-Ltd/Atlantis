package de.waterdu.atlantis.network.internal.decode;

import de.waterdu.atlantis.mixin.entity.MixinAbstractContainerMenu;
import de.waterdu.atlantis.ui.internal.CreativeSlotGuard;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.inventory.InventoryMenu;
import org.jspecify.annotations.NullMarked;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Takes the place of a packet with item stacks that the server did not read, because the player has no decode time left
 * ({@link ItemPackets}). It is a class of its own, so no listener or handler takes it for a click of the player. It changes
 * no item. It only shows the client again what the server has.
 */
@NullMarked
sealed interface RefusedItemPacket extends Packet<ServerGamePacketListener> {

    /**
     * Shows the player what the server has. Runs on the server thread.
     *
     * @param player the player
     */
    void resend(ServerPlayer player);

    /**
     * Goes to the server thread as each packet of vanilla does, and then calls {@link #resend(ServerPlayer)}.
     *
     * @param listener the listener of the player
     */
    @Override
    default void handle(ServerGamePacketListener listener) {
        if (!(listener instanceof ServerGamePacketListenerImpl game)) {
            return;
        }

        PacketUtils.ensureRunningOnSameThread(this, listener, game.player.serverLevel());
        game.player.resetLastActionTime();
        this.resend(game.player);
    }

    /**
     * A click in a container.
     *
     * @param pending {@code true} while the client did a refused click after the server last sent the container. The
     *     clicks of a connection share it, so that many refused clicks in one tick send the container once.
     */
    record Click(AtomicBoolean pending) implements RefusedItemPacket {

        /**
         * @return the type of the packet that was refused
         */
        @Override
        public PacketType<? extends Packet<ServerGamePacketListener>> type() {
            return GamePacketTypes.SERVERBOUND_CONTAINER_CLICK;
        }

        /**
         * Sends the open container with the carried stack, as vanilla does for a click with an old state ID. A drag ends,
         * because a drag without one of its packets would take the next click as its end. The offhand and the experience follow,
         * because the client changes them too for a swap with the offhand or a repair, and no other container has them.
         *
         * @param player the player
         */
        @Override
        public void resend(ServerPlayer player) {
            if (!this.pending.compareAndSet(true, false)) {
                return;
            }

            ((MixinAbstractContainerMenu) player.containerMenu).atlantis$resetQuickCraft();
            player.containerMenu.sendAllDataToRemote();
            if (player.containerMenu != player.inventoryMenu) {
                var inventory = player.inventoryMenu;
                player.connection.send(new ClientboundContainerSetSlotPacket(inventory.containerId, inventory.incrementStateId(), InventoryMenu.SHIELD_SLOT, player.getOffhandItem().copy()));
            }

            player.connection.send(new ClientboundSetExperiencePacket(player.experienceProgress, player.totalExperience, player.experienceLevel));
        }
    }

    /**
     * A change of a slot in the creative inventory.
     *
     * @param slot the number of the slot in the menu of the player inventory
     */
    record CreativeSlot(int slot) implements RefusedItemPacket {

        private static final int FIRST_SLOT = 1;

        private static final int LAST_SLOT = 45;

        private static final int PLAYER_INVENTORY = -2;

        /**
         * @return the type of the packet that was refused
         */
        @Override
        public PacketType<? extends Packet<ServerGamePacketListener>> type() {
            return GamePacketTypes.SERVERBOUND_SET_CREATIVE_MODE_SLOT;
        }

        /**
         * Sends the slot. It does not send the whole inventory, because that holds the carried stack too, which only the
         * client knows in creative mode, so the client would lose it. The client takes a slot of the player inventory by its
         * number in the inventory in each tab of the creative screen.
         *
         * @param player the player
         */
        @Override
        public void resend(ServerPlayer player) {
            if (!player.gameMode.isCreative() || this.slot < FIRST_SLOT || this.slot > LAST_SLOT || CreativeSlotGuard.refuses(player)) {
                return;
            }

            var menu = player.inventoryMenu;
            var target = menu.getSlot(this.slot);
            var inInventory = target.container == player.getInventory();
            player.connection.send(new ClientboundContainerSetSlotPacket(inInventory ? PLAYER_INVENTORY : menu.containerId,
                inInventory ? 0 : menu.incrementStateId(), inInventory ? target.getContainerSlot() : this.slot, target.getItem().copy()));
        }
    }
}

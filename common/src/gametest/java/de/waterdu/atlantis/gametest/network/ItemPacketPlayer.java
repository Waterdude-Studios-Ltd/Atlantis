package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.UnconfiguredPipelineHandler;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A player in survival mode whose connection decodes the bytes of packets as in the game: the login of the player puts
 * vanilla's packet decoder into the pipeline, and the packets decode on another thread than the server thread.
 */
public final class ItemPacketPlayer {

    /**
     * The slots of the chest of the player.
     */
    static final int CHEST_SLOTS = 27;

    private static final String CONFIG = "inbound_config";

    private final Connection connection = GameTestPlayers.connection();

    private final Relay relay = new Relay();

    private final ServerPlayer player;

    private final ProtocolInfo<ServerGamePacketListener> protocol;

    private final Container chest = new SimpleContainer(CHEST_SLOTS);

    /**
     * Logs the player in.
     *
     * @param helper the helper of the running test
     */
    public ItemPacketPlayer(GameTestHelper helper) {
        GameTestConnections.acceptAllPayloads(this.connection);
        GameTestConnections.channel(this.connection).pipeline().addFirst(CONFIG, new UnconfiguredPipelineHandler.Inbound()).addAfter(CONFIG, "relay", this.relay);
        this.player = GameTestPlayers.survival(helper, this.connection);
        this.player.getInventory().clearContent();
        this.protocol = GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(helper.getLevel().registryAccess()));
        GameTestWaits.atTheEnd(helper, () -> {
            if (!this.player.hasDisconnected()) {
                GameTestPlayers.logOut(this.player);
            }
        });
    }

    /**
     * @return the player
     */
    public ServerPlayer player() {
        return this.player;
    }

    /**
     * @return the connection of the player
     */
    public Connection connection() {
        return this.connection;
    }

    /**
     * @return the chest of the player
     */
    Container chest() {
        return this.chest;
    }

    /**
     * Opens the chest of the player, and forgets what the server sent for it.
     *
     * @return the menu
     */
    AbstractContainerMenu openChest() {
        this.player.openMenu(new SimpleMenuProvider((id, inventory, __) -> ChestMenu.threeRows(id, inventory, this.chest), Component.literal("Chest")));
        this.sent();
        return this.player.containerMenu;
    }

    /**
     * Makes a click in the open menu with the state that the server has.
     *
     * @param slot the slot
     * @param button the button
     * @param type the kind of the click
     * @param carried the stack on the cursor after the click
     * @param changed the slots that the click changed
     * @return the packet
     */
    ServerboundContainerClickPacket clickPacket(int slot, int button, ClickType type, ItemStack carried, Int2ObjectMap<ItemStack> changed) {
        var menu = this.player.containerMenu;
        return new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), slot, button, type, carried, changed);
    }

    /**
     * Sends a click in the open menu with the state that the server has.
     *
     * @param slot the slot
     * @param button the button
     * @param type the kind of the click
     * @param carried the stack on the cursor after the click
     * @param changed the slots that the click changed
     */
    void click(int slot, int button, ClickType type, ItemStack carried, Int2ObjectMap<ItemStack> changed) {
        this.receive(this.clickPacket(slot, button, type, carried, changed));
    }

    /**
     * Gives the bytes of a packet to the connection on another thread, and then handles the packet on the calling thread, which
     * is the server thread.
     *
     * @param packet the packet
     */
    public void receive(Packet<? super ServerGamePacketListener> packet) {
        var bytes = this.encode(packet);
        this.relay.holds = true;
        ItemPacketPlayer.onNetworkThread(() -> this.deliver(bytes));
        this.relay.holds = false;
        this.relay.release();
    }

    /**
     * Encodes a packet as the client does.
     *
     * @param packet the packet
     * @return the bytes
     */
    public byte[] encode(Packet<? super ServerGamePacketListener> packet) {
        var buffer = Unpooled.buffer();
        this.protocol.codec().encode(buffer, packet);
        var bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);
        return bytes;
    }

    /**
     * Gives bytes to the connection on the calling thread.
     *
     * @param bytes the bytes of one packet
     */
    void deliver(byte[] bytes) {
        GameTestConnections.channel(this.connection).writeInbound(Unpooled.wrappedBuffer(bytes));
    }

    /**
     * Runs an action on another thread and waits for its end.
     *
     * @param action the action
     */
    static void onNetworkThread(Runnable action) {
        var problem = new AtomicReference<Throwable>();
        var thread = new Thread(action, "GameTest network thread");
        thread.setUncaughtExceptionHandler((__, e) -> problem.set(e));
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }

        if (problem.get() != null) {
            throw new IllegalStateException("The network thread failed", problem.get());
        }
    }

    /**
     * @return {@code true} if the server did not disconnect the player
     */
    public boolean isConnected() {
        return this.connection.isConnected();
    }

    /**
     * @return the packets that the server sent since the last call
     */
    public List<Packet<?>> sent() {
        return GameTestConnections.sent(this.connection);
    }

    /**
     * @return how many times the server sent a container since the last call
     */
    public long containersSent() {
        return this.sent().stream().filter(ClientboundContainerSetContentPacket.class::isInstance).count();
    }

    /**
     * Counts all items of the player, the chest and the cursor.
     *
     * @return the number of items by their stack without its count, with the slot of each stack
     */
    public TreeMap<String, Integer> items() {
        var items = new TreeMap<String, Integer>();
        for (var container : List.of(this.chest, this.player.getInventory())) {
            for (var slot = 0; slot < container.getContainerSize(); slot++) {
                var stack = container.getItem(slot);
                if (!stack.isEmpty()) {
                    items.put(container.getClass().getSimpleName() + slot + stack.getItem() + stack.getComponentsPatch().hashCode(), stack.getCount());
                }
            }
        }

        var carried = this.player.containerMenu.getCarried();
        items.put("cursor" + carried.getItem(), carried.getCount());
        return items;
    }

    /**
     * Holds the decoded packets, so that the server thread can handle them at once.
     */
    private static final class Relay extends ChannelInboundHandlerAdapter {

        private final Queue<Object> packets = new ConcurrentLinkedQueue<>();

        private volatile boolean holds;

        private volatile ChannelHandlerContext context;

        /**
         * Remembers the place in the pipeline.
         *
         * @param context the context of this handler
         */
        @Override
        public void handlerAdded(ChannelHandlerContext context) {
            this.context = context;
        }

        /**
         * Holds a packet, or gives it to the connection.
         *
         * @param context the context of this handler
         * @param message the packet
         */
        @Override
        public void channelRead(ChannelHandlerContext context, Object message) {
            if (this.holds) {
                this.packets.add(message);
            } else {
                context.fireChannelRead(message);
            }
        }

        /**
         * Gives the held packets to the connection on the calling thread.
         */
        void release() {
            Object packet;
            while ((packet = this.packets.poll()) != null) {
                this.context.fireChannelRead(packet);
            }
        }
    }
}

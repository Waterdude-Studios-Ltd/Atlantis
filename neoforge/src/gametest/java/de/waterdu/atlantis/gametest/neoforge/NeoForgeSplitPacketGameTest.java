package de.waterdu.atlantis.gametest.neoforge;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestLog;
import de.waterdu.atlantis.gametest.network.ItemPacketPlayer;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.StorageDataSource;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.network.filters.GenericPacketSplitter;
import net.neoforged.neoforge.network.payload.SplitPacketPayload;

import java.util.Optional;

/**
 * Tests the time limit of vanilla's packets with item stacks for a packet that a NeoForge client sends in parts. NeoForge joins
 * the parts and decodes the packet on the server thread.
 */
public final class NeoForgeSplitPacketGameTest {

    private static final byte FIRST = 1;

    private static final byte LAST = 2;

    /**
     * The nested separators of the hostile texts. Vanilla needs some seconds for them, and then accepts them.
     */
    private static final int BOMB_DEPTH = 24;

    /**
     * Prevents instantiation.
     */
    private NeoForgeSplitPacketGameTest() {}

    /**
     * Checks that a hostile click in parts ends, that the player stays and gets the inventory again, and that the log does not
     * say that the player was disconnected. The next packets have no time left, because they use the short time of the messages.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aHostilePacketInPartsIsRefused(GameTestHelper helper) {
        var player = player(helper);
        var name = player.player().getGameProfile().getName();
        player.player().getInventory().setItem(0, new ItemStack(Items.DIAMOND, 7));
        var before = player.items();
        var bomb = new ItemStack(Items.STONE);
        bomb.set(DataComponents.CUSTOM_NAME, separators());
        player.sent();

        try (var log = new GameTestLog()) {
            sendInParts(player, new ServerboundContainerClickPacket(0, 0, 36, 0, ClickType.PICKUP, bomb, Int2ObjectMaps.emptyMap()));

            helper.assertValueEqual(log.count("Refused an inventory click of " + name + ": The packet takes too long"), 1L, "lines for the refused click");
            helper.assertValueEqual(log.count("Disconnected " + name), 0L, "lines for a disconnect");
        }

        helper.assertTrue(player.isConnected(), "the player was disconnected");
        helper.assertValueEqual(player.items(), before, "items");
        helper.assertValueEqual(player.containersSent(), 1L, "containers sent");
        helper.succeed();
    }

    /**
     * Checks that an honest packet in parts works.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void anHonestPacketInPartsWorks(GameTestHelper helper) {
        var player = player(helper);
        player.player().setGameMode(GameType.CREATIVE);

        sendInParts(player, new ServerboundSetCreativeModeSlotPacket(36, new ItemStack(Items.APPLE, 3)));

        helper.assertValueEqual(player.player().getInventory().getItem(0).getCount(), 3, "apples in the slot");
        helper.succeed();
    }

    /**
     * Logs a player in whose connection can join packets.
     *
     * @param helper the helper of the running test
     * @return the player
     */
    private static ItemPacketPlayer player(GameTestHelper helper) {
        var player = new ItemPacketPlayer(helper);
        var pipeline = GameTestConnections.channel(player.connection()).pipeline();
        if (pipeline.get(GenericPacketSplitter.CHANNEL_HANDLER_NAME) == null) {
            pipeline.addFirst(GenericPacketSplitter.CHANNEL_HANDLER_NAME, new GenericPacketSplitter());
        }

        return player;
    }

    /**
     * Sends a packet in two parts, as the client of NeoForge does for a large one.
     *
     * @param player the player
     * @param packet the packet
     */
    private static void sendInParts(ItemPacketPlayer player, Packet<? super ServerGamePacketListener> packet) {
        var bytes = player.encode(packet);
        var half = bytes.length / 2;
        player.receive(new ServerboundCustomPayloadPacket(part(FIRST, bytes, 0, half)));
        player.receive(new ServerboundCustomPayloadPacket(part(LAST, bytes, half, bytes.length)));
    }

    /**
     * Makes one part.
     *
     * @param state the state of the part
     * @param bytes the bytes of the packet
     * @param from the first byte
     * @param to the byte after the last one
     * @return the payload
     */
    private static SplitPacketPayload part(byte state, byte[] bytes, int from, int to) {
        var part = new byte[to - from + 1];
        part[0] = state;
        System.arraycopy(bytes, from, part, 1, to - from);
        return new SplitPacketPayload(part);
    }

    /**
     * Makes NBT contents whose separators nest.
     *
     * @return the outermost text
     */
    private static MutableComponent separators() {
        MutableComponent text = Component.literal("x");
        for (var i = 0; i < BOMB_DEPTH; i++) {
            text = Component.nbt("a", false, Optional.of(text), new StorageDataSource(ResourceLocation.withDefaultNamespace("a")));
        }

        return text;
    }
}

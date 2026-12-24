package de.waterdu.atlantis.gametest.network;

import com.mojang.authlib.properties.PropertyMap;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestLog;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.mixin.entity.MixinAbstractContainerMenu;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.network.internal.decode.EncoderCacheBypass;
import de.waterdu.atlantis.network.internal.decode.ItemPackets;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.StorageDataSource;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.GameType;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/**
 * Tests the time limit of vanilla's packets with item stacks. The bytes of each packet go through vanilla's packet decoder
 * and the connection of a player, with the codecs of the loader.
 */
public final class ItemPacketsGameTest {

    /**
     * The nested separators of the hostile texts. Vanilla needs 2<sup>24</sup> steps for them, which takes seconds on each
     * machine, and not hours, so the test ends also when there is no limit. Vanilla accepts the packet in the end.
     */
    private static final int BOMB_DEPTH = 24;

    private static final int CHEST_SLOTS = ItemPacketPlayer.CHEST_SLOTS;

    private static final int FIRST_HOTBAR_SLOT = CHEST_SLOTS + 27;

    private static final int OUTSIDE = -999;

    private static final int PLAYER_INVENTORY = -2;

    private static final long ALL_TIME = TimeUnit.HOURS.toNanos(1);

    /**
     * Prevents instantiation.
     */
    private ItemPacketsGameTest() {}

    /**
     * Checks that a click and a creative slot packet with nested separators disconnect the player, also without the game mode
     * for the packet, and that the log names the setting. Without the limit, vanilla accepts both after some seconds.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aHostilePacketDisconnects(GameTestHelper helper) {
        var bomb = with(new ItemStack(Items.STONE), DataComponents.CUSTOM_NAME, separators(BOMB_DEPTH));
        var box = with(new ItemStack(Items.SHULKER_BOX), DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(bomb)));

        try (var log = new GameTestLog()) {
            for (var stack : List.of(bomb, box)) {
                assertDisconnects(helper, log, click(1, 0, 0, 0, ClickType.PICKUP, stack, Int2ObjectMaps.emptyMap()));
                assertDisconnects(helper, log, click(1, 0, 0, 0, ClickType.PICKUP, ItemStack.EMPTY, Int2ObjectMaps.singleton(0, stack)));
                assertDisconnects(helper, log, new ServerboundSetCreativeModeSlotPacket(9, stack));
            }
        }

        helper.succeed();
    }

    /**
     * Checks that player heads without a complete profile count before vanilla looks them up: a packet with too many of them
     * disconnects the player, and one with a full box of them does not.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void playerHeadsCountBeforeTheirLookup(GameTestHelper helper) {
        var boxes = new Int2ObjectOpenHashMap<ItemStack>();
        for (var i = 0; i < 20; i++) {
            var box = i;
            boxes.put(i, with(new ItemStack(Items.SHULKER_BOX), DataComponents.CONTAINER, ItemContainerContents.fromItems(
                IntStream.range(0, CHEST_SLOTS).mapToObj(head -> head("h" + box + "_" + head)).toList()
            )));
        }

        var honest = new ItemPacketPlayer(helper);
        honest.receive(click(0, 0, OUTSIDE, 0, ClickType.PICKUP, ItemStack.EMPTY, Int2ObjectMaps.singleton(9, boxes.get(0))));
        helper.assertTrue(honest.isConnected(), "a box of heads disconnected the player");

        try (var log = new GameTestLog()) {
            assertDisconnects(helper, log, click(0, 0, OUTSIDE, 0, ClickType.PICKUP, ItemStack.EMPTY, boxes));
            helper.assertTrue(log.count("player heads without a complete profile") > 0, "the heads were not the reason");
        }

        helper.succeed();
    }

    /**
     * Checks that honest clicks with a full box of rich items work as in vanilla: the box moves, and the server finds what the
     * client predicted, so it sends no slot and no container again. It covers a pickup, a place, a shift click, a swap with
     * the hotbar and a drag.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void honestClicksWorkAsInVanilla(GameTestHelper helper) {
        var player = new ItemPacketPlayer(helper);
        var box = richBox();
        var stones = new ItemStack(Items.STONE, 64);
        player.chest().setItem(0, box.copy());
        player.chest().setItem(1, stones.copy());
        var menu = player.openChest();

        player.click(0, 0, ClickType.PICKUP, box, slots(0, ItemStack.EMPTY));
        helper.assertTrue(ItemStack.matches(menu.getCarried(), box), "the box is not on the cursor");
        player.click(5, 0, ClickType.PICKUP, ItemStack.EMPTY, slots(5, box));
        helper.assertTrue(ItemStack.matches(player.chest().getItem(5), box), "the box is not in the slot");
        player.click(5, 0, ClickType.QUICK_MOVE, ItemStack.EMPTY, slots(5, ItemStack.EMPTY, FIRST_HOTBAR_SLOT + 8, box));
        player.click(6, 8, ClickType.SWAP, ItemStack.EMPTY, slots(6, box, FIRST_HOTBAR_SLOT + 8, ItemStack.EMPTY));
        helper.assertTrue(ItemStack.matches(player.chest().getItem(6), box), "the box did not come back from the hotbar");

        player.click(1, 0, ClickType.PICKUP, stones, slots(1, ItemStack.EMPTY));
        player.click(OUTSIDE, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT, stones, Int2ObjectMaps.emptyMap());
        for (var slot = 10; slot < 14; slot++) {
            player.click(slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT, stones, Int2ObjectMaps.emptyMap());
        }

        var some = new ItemStack(Items.STONE, 16);
        player.click(OUTSIDE, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT, ItemStack.EMPTY, slots(10, some, 11, some, 12, some, 13, some));
        helper.assertValueEqual(player.chest().getItem(13).getCount(), 16, "stones in the last slot of the drag");

        var resent = player.sent().stream().filter(packet -> packet instanceof ClientboundContainerSetSlotPacket || packet instanceof ClientboundContainerSetContentPacket).count();
        helper.assertValueEqual(resent, 0L, "packets that correct the client");
        helper.succeed();
    }

    /**
     * Checks that a click of a player without time left changes no item, for each kind of click, that the player stays, and
     * that the client gets the container and the cursor again.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRefusedClickChangesNoItem(GameTestHelper helper) {
        for (var type : ClickType.values()) {
            for (var carried : List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND, 3))) {
                var player = new ItemPacketPlayer(helper);
                player.chest().setItem(0, richBox());
                player.chest().setItem(1, new ItemStack(Items.DIAMOND, 7));
                player.player().getInventory().setItem(0, new ItemStack(Items.DIAMOND, 5));
                player.player().setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD));
                var menu = player.openChest();
                menu.setCarried(carried.copy());
                var before = player.items();
                ItemPackets.takeTime(player.player(), ALL_TIME);

                for (var slot : List.of(0, 1, FIRST_HOTBAR_SLOT)) {
                    player.click(slot, 0, type, new ItemStack(Items.NETHER_STAR), slots(slot, new ItemStack(Items.NETHER_STAR, 64)));
                }

                var name = type + " with " + carried + " on the cursor";
                helper.assertTrue(player.isConnected(), name + " disconnected the player");
                helper.assertValueEqual(player.items(), before, "items after " + name);

                var sent = player.sent();
                var contents = sent.stream().filter(ClientboundContainerSetContentPacket.class::isInstance).map(ClientboundContainerSetContentPacket.class::cast).toList();
                helper.assertFalse(contents.isEmpty(), "the client did not get the container after " + name);
                var last = contents.getLast();
                helper.assertValueEqual(last.getContainerId(), menu.containerId, "container after " + name);
                helper.assertValueEqual(last.getStateId(), menu.getStateId(), "state after " + name);
                helper.assertTrue(ItemStack.matches(last.getCarriedItem(), carried), "the client got another cursor after " + name);

                var offhand = sent.stream().filter(ClientboundContainerSetSlotPacket.class::isInstance).map(ClientboundContainerSetSlotPacket.class::cast)
                        .filter(packet -> packet.getContainerId() == player.player().inventoryMenu.containerId && packet.getSlot() == InventoryMenu.SHIELD_SLOT).toList();
                helper.assertFalse(offhand.isEmpty(), "the client did not get the offhand after " + name);
                helper.assertTrue(offhand.getLast().getItem().is(Items.SHIELD), "the client got another offhand after " + name);
                helper.assertTrue(sent.stream().anyMatch(ClientboundSetExperiencePacket.class::isInstance), "the client did not get the experience after " + name);
                for (var slot = 0; slot < menu.slots.size(); slot++) {
                    helper.assertTrue(ItemStack.matches(last.getItems().get(slot), menu.getSlot(slot).getItem()), "the client got another slot " + slot + " after " + name);
                }
            }
        }

        helper.succeed();
    }

    /**
     * Checks that a drag whose end is refused ends without an effect, so that the next click is a normal click.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRefusedClickEndsTheDrag(GameTestHelper helper) {
        var player = new ItemPacketPlayer(helper);
        var menu = player.openChest();
        var stones = new ItemStack(Items.STONE, 64);
        menu.setCarried(stones.copy());
        player.click(OUTSIDE, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT, stones, Int2ObjectMaps.emptyMap());
        player.click(3, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT, stones, Int2ObjectMaps.emptyMap());
        helper.assertValueEqual(((MixinAbstractContainerMenu) menu).atlantis$getQuickcraftStatus(), 1, "step of the drag");

        ItemPackets.takeTime(player.player(), ALL_TIME);
        player.click(OUTSIDE, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT, ItemStack.EMPTY, slots(3, stones));

        helper.assertValueEqual(((MixinAbstractContainerMenu) menu).atlantis$getQuickcraftStatus(), 0, "step of the drag after the refusal");
        helper.assertTrue(player.chest().isEmpty(), "the drag put items into the chest");
        menu.clicked(3, 0, ClickType.PICKUP, player.player());
        helper.assertValueEqual(player.chest().getItem(3).getCount(), 64, "stones after a normal click");
        helper.succeed();
    }

    /**
     * Checks that the player can click again after some seconds without a new connection.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 1_000_000)
    public static void thePlayerCanClickAgain(GameTestHelper helper) {
        var player = new ItemPacketPlayer(helper);
        player.chest().setItem(0, new ItemStack(Items.DIAMOND, 7));
        var menu = player.openChest();
        ItemPackets.takeTime(player.player(), TimeUnit.MILLISECONDS.toNanos(1_800));
        player.click(0, 0, ClickType.PICKUP, new ItemStack(Items.DIAMOND, 7), slots(0, ItemStack.EMPTY));
        helper.assertTrue(menu.getCarried().isEmpty(), "the first click was not refused");

        helper.succeedWhen(() -> {
            player.click(0, 0, ClickType.PICKUP, new ItemStack(Items.DIAMOND, 7), slots(0, ItemStack.EMPTY));
            helper.assertValueEqual(menu.getCarried().getCount(), 7, "diamonds on the cursor");
        });
    }

    /**
     * Checks that a refused click that comes on another thread, as from the network, shows the client the container on the
     * server thread, and that many of them do it at most once for each click.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 10_000)
    public static void refusedClicksOfANetworkThreadSendTheContainerOnce(GameTestHelper helper) {
        var player = new ItemPacketPlayer(helper);
        player.chest().setItem(0, new ItemStack(Items.DIAMOND, 7));
        var menu = player.openChest();
        ItemPackets.takeTime(player.player(), ALL_TIME);

        var click = player.encode(player.clickPacket(0, 0, ClickType.PICKUP, new ItemStack(Items.DIAMOND, 7), slots(0, ItemStack.EMPTY)));
        ItemPacketPlayer.onNetworkThread(() -> {
            for (var i = 0; i < 20; i++) {
                player.deliver(click);
            }
        });
        helper.assertValueEqual(player.containersSent(), 0L, "containers before the server thread ran");

        helper.startSequence()
            .thenWaitUntil(() -> helper.assertTrue(player.containersSent() == 1L, "the client did not get the container"))
            .thenWaitUntil(GameTestWaits.settled(helper))
            .thenExecute(() -> {
                helper.assertValueEqual(player.containersSent(), 0L, "containers sent again");
                helper.assertValueEqual(player.chest().getItem(0).getCount(), 7, "diamonds in the chest");
                helper.assertTrue(menu.getCarried().isEmpty(), "the cursor holds " + menu.getCarried());
            })
            .thenSucceed();
    }

    /**
     * Checks that a refused creative slot packet changes no slot, and that the client gets this slot again but not the cursor,
     * which only the client knows in creative mode. A packet that drops an item, or that names no slot, does nothing.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRefusedCreativeSlotIsSentAgain(GameTestHelper helper) {
        var player = new ItemPacketPlayer(helper);
        player.player().setGameMode(GameType.CREATIVE);
        player.player().getInventory().setItem(4, new ItemStack(Items.DIAMOND, 7));
        player.player().getInventory().setItem(20, new ItemStack(Items.EMERALD, 3));
        player.receive(new ServerboundSetCreativeModeSlotPacket(10, new ItemStack(Items.APPLE)));
        helper.assertTrue(player.player().getInventory().getItem(10).is(Items.APPLE), "an accepted packet did not change the slot");
        var before = player.items();
        player.sent();
        ItemPackets.takeTime(player.player(), ALL_TIME);

        for (var slot : List.of(40, 20, 1, -1, 0, 46)) {
            player.receive(new ServerboundSetCreativeModeSlotPacket(slot, richBox()));
        }

        helper.assertTrue(player.isConnected(), "the player was disconnected");
        helper.assertValueEqual(player.items(), before, "items after refused packets");
        var sent = player.sent();
        var slots = sent.stream().filter(ClientboundContainerSetSlotPacket.class::isInstance).map(ClientboundContainerSetSlotPacket.class::cast)
            .map(packet -> packet.getContainerId() + ":" + packet.getSlot() + "=" + packet.getItem()).toList();
        helper.assertValueEqual(slots, List.of(PLAYER_INVENTORY + ":4=" + new ItemStack(Items.DIAMOND, 7), PLAYER_INVENTORY + ":20=" + new ItemStack(Items.EMERALD, 3),
            "0:1=" + ItemStack.EMPTY), "slots that the client got");
        helper.assertTrue(sent.stream().noneMatch(ClientboundContainerSetContentPacket.class::isInstance), "the client got the cursor of the server");
        helper.succeed();
    }

    /**
     * Checks that the setting {@code 0} gives the behavior of vanilla: a packet with some nested separators and a click of a
     * player without time left go.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void withoutTheSettingThereIsNoLimit(GameTestHelper helper) {
        var player = new ItemPacketPlayer(helper);
        player.chest().setItem(0, new ItemStack(Items.DIAMOND, 7));
        var menu = player.openChest();
        ItemPackets.takeTime(player.player(), ALL_TIME);
        var settings = Settings.get();
        var limit = settings.getNetworkItemPacketMillisPerSecond();

        settings.setNetworkItemPacketMillisPerSecond(0);
        try {
            player.click(0, 0, ClickType.PICKUP, with(new ItemStack(Items.STONE), DataComponents.CUSTOM_NAME, separators(8)), slots(0, ItemStack.EMPTY));
        } finally {
            settings.setNetworkItemPacketMillisPerSecond(limit);
        }

        helper.assertTrue(player.isConnected(), "the player was disconnected");
        helper.assertValueEqual(menu.getCarried().getCount(), 7, "diamonds on the cursor");
        helper.succeed();
    }

    /**
     * Checks that the components with a cache of vanilla have the way around it, and that a buffer on NeoForge keeps its
     * connection type when it gets other registries, because the codecs of NeoForge ask for it.
     *
     * @param helper the helper of the running test
     * @throws ReflectiveOperationException if the buffer of NeoForge changed
     */
    @AtlantisGameTest
    public static void theLoaderHasTheChanges(GameTestHelper helper) throws ReflectiveOperationException {
        var codec = GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(helper.getLevel().registryAccess())).codec();
        helper.assertTrue(ItemPackets.reachesTheLimit(codec, click(0, 0, 0, 0, ClickType.PICKUP, ItemStack.EMPTY, Int2ObjectMaps.emptyMap())), "clicks do not reach the limit");
        helper.assertTrue(ItemPackets.reachesTheLimit(codec, new ServerboundSetCreativeModeSlotPacket(0, ItemStack.EMPTY)), "creative slots do not reach the limit");
        helper.assertFalse(ItemPackets.reachesTheLimit(codec, new ServerboundSetCarriedItemPacket(0)), "another packet reached the limit");
        helper.assertTrue(DataComponents.CUSTOM_NAME.codec() instanceof EncoderCacheBypass, "the codec of the custom name is " + DataComponents.CUSTOM_NAME.codec());

        if (AtlantisGameTest.Loader.running() == AtlantisGameTest.Loader.NEOFORGE) {
            var type = Class.forName("net.neoforged.neoforge.network.connection.ConnectionType");
            var neoForge = type.getEnumConstants()[0];
            helper.assertValueEqual(String.valueOf(neoForge), "NEOFORGE", "first connection type");
            var access = helper.getLevel().registryAccess();
            var buffer = RegistryFriendlyByteBuf.class.getConstructor(ByteBuf.class, RegistryAccess.class, type).newInstance(Unpooled.buffer(), access, neoForge);
            var view = Mods.modLoader().withRegistries(buffer, access);
            helper.assertValueEqual(RegistryFriendlyByteBuf.class.getMethod("getConnectionType").invoke(view), neoForge, "connection type of the view");
        }

        helper.succeed();
    }

    /**
     * Checks that the item of a hover event counts too if it is a player head without a complete profile.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void playerHeadsInHoverEventsCount(GameTestHelper helper) {
        MutableComponent text = Component.empty();
        for (var i = 0; i < 60; i++) {
            var hover = new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(head("v" + i)));
            text.append(Component.literal("a").withStyle(style -> style.withHoverEvent(hover)));
        }

        try (var log = new GameTestLog()) {
            assertDisconnects(helper, log, click(0, 0, OUTSIDE, 0, ClickType.PICKUP, with(new ItemStack(Items.STONE), DataComponents.CUSTOM_NAME, text), Int2ObjectMaps.emptyMap()));
            helper.assertTrue(log.count("player heads without a complete profile") > 0, "the heads were not the reason");
        }

        helper.succeed();
    }

    /**
     * Sends a packet as a new player and checks that it disconnects the player and that the log names the player and the
     * setting.
     *
     * @param helper the helper of the running test
     * @param log the log
     * @param packet the packet
     */
    private static void assertDisconnects(GameTestHelper helper, GameTestLog log, Packet<ServerGamePacketListener> packet) {
        var player = new ItemPacketPlayer(helper);
        player.receive(packet);

        helper.assertFalse(player.isConnected(), "the player is still connected after a hostile " + packet.type());
        helper.assertTrue(log.count("Disconnected " + player.player().getGameProfile().getName() + " for an inventory click:") == 1L, "no line in the log for " + packet.type());
        helper.assertTrue(log.count("network_item_packet_millis_per_second") > 0L, "the log does not name the setting");
    }

    /**
     * Makes a click.
     *
     * @param container the ID of the container
     * @param state the state ID
     * @param slot the slot
     * @param button the button
     * @param type the kind of the click
     * @param carried the stack on the cursor after the click
     * @param changed the slots that the click changed
     * @return the packet
     */
    private static ServerboundContainerClickPacket click(int container, int state, int slot, int button, ClickType type, ItemStack carried, Int2ObjectMap<ItemStack> changed) {
        return new ServerboundContainerClickPacket(container, state, slot, button, type, carried, changed);
    }

    /**
     * Makes the slots that a click changed.
     *
     * @param content the numbers of the slots, each with its stack after it
     * @return the slots
     */
    private static Int2ObjectMap<ItemStack> slots(Object... content) {
        var slots = new Int2ObjectOpenHashMap<ItemStack>();
        for (var i = 0; i < content.length; i += 2) {
            slots.put((int) content[i], ((ItemStack) content[i + 1]).copy());
        }

        return slots;
    }

    /**
     * @return a shulker box full of swords with a name and lore
     */
    private static ItemStack richBox() {
        var sword = with(new ItemStack(Items.DIAMOND_SWORD), DataComponents.CUSTOM_NAME, Component.literal("Sword").withStyle(style -> style.withColor(0xFFAA00)));
        with(sword, DataComponents.LORE, new ItemLore(IntStream.range(0, 20).<Component>mapToObj(line -> Component.literal("Line " + line)).toList()));
        return with(new ItemStack(Items.SHULKER_BOX), DataComponents.CONTAINER, ItemContainerContents.fromItems(Collections.nCopies(CHEST_SLOTS, sword)));
    }

    /**
     * Makes a player head that only has a name, before a client sends it, so nothing looks it up here.
     *
     * @param name the name of the player
     * @return the head
     */
    private static ItemStack head(String name) {
        return with(new ItemStack(Items.PLAYER_HEAD), DataComponents.PROFILE, new ResolvableProfile(Optional.of(name), Optional.empty(), new PropertyMap()));
    }

    /**
     * Sets a component of a stack.
     *
     * @param stack the stack
     * @param type the component type
     * @param value the component
     * @param <T> the type of the component
     * @return the stack
     */
    private static <T> ItemStack with(ItemStack stack, DataComponentType<T> type, T value) {
        stack.set(type, value);
        return stack;
    }

    /**
     * Makes NBT contents whose separators nest.
     *
     * @param depth the number of nested separators
     * @return the outermost text
     */
    private static MutableComponent separators(int depth) {
        MutableComponent text = Component.literal("x");
        for (var i = 0; i < depth; i++) {
            text = Component.nbt("a", false, Optional.of(text), new StorageDataSource(ResourceLocation.withDefaultNamespace("a")));
        }

        return text;
    }
}

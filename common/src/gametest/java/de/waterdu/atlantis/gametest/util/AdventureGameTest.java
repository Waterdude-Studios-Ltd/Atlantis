package de.waterdu.atlantis.gametest.util;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import de.waterdu.atlantis.util.text.adventure.Adventure;
import de.waterdu.atlantis.util.text.adventure.Audiences;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.resource.ResourcePackStatus;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentIteratorType;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import net.minecraft.ChatFormatting;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundOpenBookPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Items;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Tests the Adventure support: the component conversions, MiniMessage text and the player audience.
 */
public final class AdventureGameTest {

    /**
     * Prevents instantiation.
     */
    private AdventureGameTest() {}

    /**
     * Checks that an Adventure component keeps its text, color, decoration and click event when it is converted to a
     * Minecraft component and back.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void componentsRoundTrip(GameTestHelper helper) {
        var adventure = Component.text("Hello", NamedTextColor.RED, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand("/help"))
                .append(Component.translatable("item.minecraft.stone"));

        var minecraft = Adventure.toNative(adventure);

        helper.assertValueEqual(minecraft.getString().substring(0, 5), "Hello", "converted text");
        helper.assertTrue(minecraft.getSiblings().getFirst().getContents() instanceof TranslatableContents contents && contents.getKey().equals("item.minecraft.stone"), "the sibling is not the translatable component");
        helper.assertValueEqual(minecraft.getStyle().getColor(), TextColor.fromLegacyFormat(ChatFormatting.RED), "converted color");
        helper.assertTrue(minecraft.getStyle().isBold(), "converted component is not bold");
        helper.assertValueEqual(minecraft.getStyle().getClickEvent().getValue(), "/help", "converted click event");
        helper.assertValueEqual(Adventure.toAdventure(minecraft), adventure.compact(), "component after the round trip");
        helper.succeed();
    }

    /**
     * Checks that MiniMessage text compiles with its styling, and that {@link TextUtils} converts Adventure
     * components.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void miniMessageTextCompiles(GameTestHelper helper) {
        var compiled = Text.of("<green>Hi <bold>there").miniMessage().compile();
        var kept = Text.of(Component.text("Kept", NamedTextColor.AQUA));

        helper.assertValueEqual(compiled.getString(), "Hi there", "compiled text");
        helper.assertTrue(AdventureGameTest.hasColor(compiled, ChatFormatting.GREEN), "compiled text is not green");
        helper.assertTrue(AdventureGameTest.hasColor(kept.compile(), ChatFormatting.AQUA), "text made from a component is not aqua");
        helper.assertValueEqual(TextUtils.asComponent(Component.text("Plain")).getString(), "Plain", "asComponent text");
        helper.assertTrue(AdventureGameTest.hasColor(Text.of("&cRed").asComponent(), ChatFormatting.RED), "text as an Adventure component is not red");
        helper.succeed();
    }

    /**
     * Checks that the audience of a player sends messages, action bars, titles, player list text and sounds.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void playerAudienceSendsContent(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var audience = player.audience();
        GameTestConnections.sent(player);

        audience.sendMessage(Component.text("Message"));
        audience.sendActionBar(Component.text("Bar"));
        audience.showTitle(Title.title(Component.text("Title"), Component.text("Subtitle"), Title.Times.times(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3))));
        audience.sendPlayerListHeaderAndFooter(Component.text("Header"), Component.text("Footer"));
        audience.playSound(Sound.sound(Key.key("entity.experience_orb.pickup"), Sound.Source.PLAYER, 1F, 1F));
        var sent = GameTestConnections.sent(player);

        var chat = AdventureGameTest.find(sent, ClientboundSystemChatPacket.class, packet -> !packet.overlay());
        var actionBar = AdventureGameTest.find(sent, ClientboundSystemChatPacket.class, ClientboundSystemChatPacket::overlay);
        var times = AdventureGameTest.find(sent, ClientboundSetTitlesAnimationPacket.class, packet -> true);
        var sound = AdventureGameTest.find(sent, ClientboundSoundPacket.class, packet -> true);
        helper.assertValueEqual(chat.content().getString(), "Message", "system message");
        helper.assertValueEqual(actionBar.content().getString(), "Bar", "action bar");
        helper.assertValueEqual(AdventureGameTest.find(sent, ClientboundSetTitleTextPacket.class, packet -> true).text().getString(), "Title", "title");
        helper.assertValueEqual(AdventureGameTest.find(sent, ClientboundSetSubtitleTextPacket.class, packet -> true).text().getString(), "Subtitle", "subtitle");
        helper.assertValueEqual(List.of(times.getFadeIn(), times.getStay(), times.getFadeOut()), List.of(20, 40, 60), "title times");
        helper.assertValueEqual(AdventureGameTest.find(sent, ClientboundTabListPacket.class, packet -> true).header().getString(), "Header", "player list header");
        helper.assertTrue(sound.getSound().is(SoundEvents.EXPERIENCE_ORB_PICKUP.getLocation()), "the sound is not the registered sound event");
        helper.succeed();
    }

    /**
     * Checks that a book opens in the selected slot and that the real item is sent again.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void playerAudienceOpensBook(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.sent(player);

        player.audience().openBook(Book.book(Component.text("A title that is longer than thirty-two characters"), Component.text("Author"), Component.text("Page")));
        var sent = GameTestConnections.sent(player);

        var slots = sent.stream().filter(ClientboundContainerSetSlotPacket.class::isInstance).map(ClientboundContainerSetSlotPacket.class::cast).toList();
        helper.assertValueEqual(slots.size(), 2, "number of slot packets");
        helper.assertTrue(slots.getFirst().getItem().is(Items.WRITTEN_BOOK), "the first slot packet does not hold a written book");
        helper.assertTrue(sent.stream().anyMatch(ClientboundOpenBookPacket.class::isInstance), "no open book packet was sent");
        helper.assertTrue(slots.getLast().getItem().isEmpty(), "the real item was not sent again");
        helper.succeed();
    }

    /**
     * Checks that a boss bar is shown, follows its changes and is hidden again, also when the player logs out.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void bossBarFollowsChanges(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var other = GameTestPlayers.mock(helper);
        var bar = BossBar.bossBar(Component.text("Bar"), 1F, BossBar.Color.RED, BossBar.Overlay.PROGRESS);

        player.audience().showBossBar(bar);
        other.audience().showBossBar(bar);
        GameTestConnections.sent(other);
        helper.assertValueEqual(AdventureGameTest.count(GameTestConnections.sent(player), ClientboundBossEventPacket.class), 1L, "boss event packets after show");

        bar.progress(0.5F);
        helper.assertValueEqual(AdventureGameTest.count(GameTestConnections.sent(player), ClientboundBossEventPacket.class), 1L, "boss event packets after a change");

        player.audience().hideBossBar(bar);
        helper.assertValueEqual(AdventureGameTest.count(GameTestConnections.sent(player), ClientboundBossEventPacket.class), 1L, "boss event packets after hide");

        bar.progress(0.25F);
        helper.assertValueEqual(AdventureGameTest.count(GameTestConnections.sent(player), ClientboundBossEventPacket.class), 0L, "boss event packets after a change while hidden");

        GameTestPlayers.logOut(other);
        GameTestConnections.sent(other);
        bar.progress(0F);
        helper.assertValueEqual(AdventureGameTest.count(GameTestConnections.sent(other), ClientboundBossEventPacket.class), 0L, "boss event packets after logout");
        helper.succeed();
    }

    /**
     * Checks that a resource pack is pushed and that its callback gets the answer of the client.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void resourcePackCallbackGetsAnswer(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var id = UUID.randomUUID();
        var status = new AtomicReference<ResourcePackStatus>();
        var request = ResourcePackRequest.resourcePackRequest()
                .packs(ResourcePackInfo.resourcePackInfo(id, URI.create("https://example.com/pack.zip"), "0000000000000000000000000000000000000000"))
                .callback((pack, packStatus, audience) -> status.set(packStatus))
                .build();
        GameTestConnections.sent(player);

        Audiences.player(player).sendResourcePacks(request);
        helper.assertValueEqual(AdventureGameTest.find(GameTestConnections.sent(player), ClientboundResourcePackPushPacket.class, packet -> true).id(), id, "pushed resource pack ID");

        GameTestConnections.channel(player).writeInbound(new ServerboundResourcePackPacket(id, ServerboundResourcePackPacket.Action.SUCCESSFULLY_LOADED));
        helper.succeedWhen(() -> helper.assertValueEqual(status.get(), ResourcePackStatus.SUCCESSFULLY_LOADED, "status in the callback"));
    }

    /**
     * Finds the first packet of a type that matches.
     *
     * @param packets the packets to search
     * @param type the type of the packet
     * @param filter the test for each packet of the type
     * @param <T> the type of the packet
     * @return the packet
     * @throws IllegalStateException if no packet matches
     */
    private static <T extends Packet<?>> T find(List<Packet<?>> packets, Class<T> type, Predicate<T> filter) {
        return packets.stream()
                .filter(type::isInstance)
                .map(type::cast)
                .filter(filter)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No " + type.getSimpleName() + " was sent"));
    }

    /**
     * Checks whether a part of a component has a color.
     *
     * @param component the component
     * @param color the color
     * @return {@code true} if a part of the component has the color
     */
    private static boolean hasColor(net.minecraft.network.chat.Component component, ChatFormatting color) {
        var expected = TextColor.fromLegacyFormat(color);
        return component.toFlatList().stream().anyMatch(part -> expected.equals(part.getStyle().getColor()));
    }

    /**
     * Checks whether a part of an Adventure component has the color of a formatting code.
     *
     * @param component the Adventure component
     * @param color the formatting code of the color
     * @return {@code true} if a part of the component has the color
     */
    private static boolean hasColor(Component component, ChatFormatting color) {
        var expected = color.getColor();
        for (var part : component.iterable(ComponentIteratorType.DEPTH_FIRST)) {
            if (part.color() != null && expected != null && part.color().value() == expected) {
                return true;
            }
        }

        return false;
    }

    /**
     * Counts the packets of a type.
     *
     * @param packets the packets to count
     * @param type the type of the packet
     * @return the number of packets of the type
     */
    private static long count(List<Packet<?>> packets, Class<? extends Packet<?>> type) {
        return packets.stream().filter(type::isInstance).count();
    }
}

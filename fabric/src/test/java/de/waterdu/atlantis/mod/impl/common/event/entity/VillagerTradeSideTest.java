package de.waterdu.atlantis.mod.impl.common.event.entity;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.npc.ClientSideMerchant;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that the villager trade events fire only on the server side. In single player, the client predicts each click
 * with its own menu in the same process, so a listener would otherwise run twice.
 */
@ExtendWith(AtlantisTestEnvironment.class)
class VillagerTradeSideTest {

    /**
     * Bootstraps Minecraft once before the tests.
     */
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /**
     * Checks that a click makes the trade on both sides, and fires the events only on the server side. The GameTests check
     * the shift click on the server side, whose sound needs a merchant that is an entity.
     *
     * @param client {@code true} for the client side
     * @param type the type of the click
     * @throws ReflectiveOperationException if the side of the level cannot be set
     */
    @ParameterizedTest
    @CsvSource({"true, PICKUP", "true, QUICK_MOVE", "true, SWAP", "false, PICKUP", "false, SWAP"})
    void theEventsFireOnlyOnTheServerSide(boolean client, ClickType type) throws ReflectiveOperationException {
        var level = VillagerTradeSideTest.level(client);
        when(level.enabledFeatures()).thenReturn(FeatureFlags.DEFAULT_FLAGS);
        var player = mock(Player.class);
        when(player.level()).thenReturn(level);
        var inventory = new Inventory(player);
        when(player.getInventory()).thenReturn(inventory);
        var merchant = new ClientSideMerchant(player);
        var offers = new MerchantOffers();
        offers.add(new MerchantOffer(new ItemCost(Items.EMERALD), new ItemStack(Items.DIAMOND), 10, 1, 0F));
        merchant.overrideOffers(offers);
        var menu = new MerchantMenu(1, inventory, merchant);
        player.containerMenu = menu;
        menu.getSlot(0).set(new ItemStack(Items.EMERALD));
        var events = new ArrayList<String>();
        Mods.modLoader().event(UEvent.VILLAGER_TRADE_PRE).listen(__ -> VillagerTradeSideTest.record(events, "pre"));
        Mods.modLoader().event(UEvent.VILLAGER_TRADE_XP).listen(__ -> VillagerTradeSideTest.record(events, "xp"));
        Mods.modLoader().event(UEvent.VILLAGER_TRADE_POST).listen(__ -> VillagerTradeSideTest.record(events, "post"));

        menu.clicked(2, 0, type, player);

        assertThat(menu.getCarried().getCount() + inventory.countItem(Items.DIAMOND)).isEqualTo(1);
        assertThat(menu.getSlot(0).getItem().isEmpty()).isTrue();
        assertThat(offers.getFirst().getUses()).isEqualTo(1);
        assertThat(events).isEqualTo(client ? List.of() : List.of("pre", "xp", "post"));
    }

    /**
     * Makes a level of one side. Minecraft reads the side from the method and from the field.
     *
     * @param client {@code true} for the client side
     * @return the level
     * @throws ReflectiveOperationException if the field cannot be written
     */
    private static Level level(boolean client) throws ReflectiveOperationException {
        var level = mock(Level.class);
        when(level.isClientSide()).thenReturn(client);
        var side = Arrays.stream(Level.class.getDeclaredFields())
                .filter(field -> field.getType() == boolean.class && Modifier.isFinal(field.getModifiers()) && Modifier.isPublic(field.getModifiers()))
                .findFirst()
                .orElseThrow();
        side.setAccessible(true);
        side.set(level, client);
        return level;
    }

    /**
     * @param events the list that gets the event
     * @param event the name of the event
     * @return {@link InteractionResult#PASS}
     */
    private static InteractionResult record(List<String> events, String event) {
        events.add(event);
        return InteractionResult.PASS;
    }
}

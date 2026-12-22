package de.waterdu.atlantis.gametest.pixelmon;

import com.pixelmonmod.pixelmon.Pixelmon;
import com.pixelmonmod.pixelmon.api.events.HeldItemChangedEvent;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.comm.packetHandlers.SetHeldItemPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.pc.SwapHeldItemPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.pc.WithdrawHeldItemPacket;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.impl.pixelmon.HeldItemChanges;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.EventPriority;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests that no item is lost or duplicated when a player changes the held item of a Pokémon and a listener of
 * {@link UEvent#POKEMON_HELD_ITEM_PRE} cancels or changes it. Each test sends the packet that the Pixelmon screen sends.
 */
public final class PixelmonHeldItemGameTest {

    private static final int SLOTS = 36;

    /**
     * Prevents instantiation.
     */
    private PixelmonHeldItemGameTest() {}

    /**
     * Checks that a cancelled offer to a Pokémon without an item keeps the item on the cursor.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledOfferKeepsTheCursor(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        PixelmonHeldItemGameTest.forbid(pokemon);
        player.inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 1));

        PixelmonHeldItemGameTest.offer(player, pokemon);

        PixelmonHeldItemGameTest.check(helper, player, pokemon, new ItemStack(Items.DIAMOND, 1), ItemStack.EMPTY);
    }

    /**
     * Checks that a cancelled offer of one item to a Pokémon that holds another item keeps both where they are, and
     * that the cursor does not share the stack of the Pokémon.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledExchangeKeepsBothItems(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        pokemon.setHeldItem(new ItemStack(Items.EMERALD));
        PixelmonHeldItemGameTest.forbid(pokemon);
        player.inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 1));

        PixelmonHeldItemGameTest.offer(player, pokemon);

        PixelmonHeldItemGameTest.check(helper, player, pokemon, new ItemStack(Items.DIAMOND, 1), new ItemStack(Items.EMERALD));
    }

    /**
     * Checks that a cancelled offer from a stack of many items keeps the stack, the item of the Pokémon and the
     * inventory.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledExchangeWithAStackKeepsAllItems(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        pokemon.setHeldItem(new ItemStack(Items.EMERALD));
        PixelmonHeldItemGameTest.forbid(pokemon);
        player.inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 10));

        PixelmonHeldItemGameTest.offer(player, pokemon);

        PixelmonHeldItemGameTest.check(helper, player, pokemon, new ItemStack(Items.DIAMOND, 10), new ItemStack(Items.EMERALD));
    }

    /**
     * Checks that a Pokémon keeps its item when a listener cancels that the player takes it with an empty cursor.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledTakeKeepsTheHeldItem(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        pokemon.setHeldItem(new ItemStack(Items.EMERALD));
        PixelmonHeldItemGameTest.forbid(pokemon);

        PixelmonHeldItemGameTest.offer(player, pokemon);

        PixelmonHeldItemGameTest.check(helper, player, pokemon, ItemStack.EMPTY, new ItemStack(Items.EMERALD));
    }

    /**
     * Checks that a cancelled click with the same item, which would put the held item on the cursor, changes nothing.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledClickWithTheSameItemChangesNothing(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        pokemon.setHeldItem(new ItemStack(Items.EMERALD));
        PixelmonHeldItemGameTest.forbid(pokemon);
        player.inventoryMenu.setCarried(new ItemStack(Items.EMERALD, 3));

        PixelmonHeldItemGameTest.offer(player, pokemon);

        PixelmonHeldItemGameTest.check(helper, player, pokemon, new ItemStack(Items.EMERALD, 3), new ItemStack(Items.EMERALD));
    }

    /**
     * Checks each exchange that no listener cancels: the items move as Pixelmon moves them, and the total stays.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void anAllowedExchangeMovesTheItems(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");

        player.inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 10));
        PixelmonHeldItemGameTest.offer(player, pokemon);
        PixelmonHeldItemGameTest.expect(helper, player.inventoryMenu.getCarried(), new ItemStack(Items.DIAMOND, 9), "cursor after the first offer");
        PixelmonHeldItemGameTest.expect(helper, pokemon.getHeldItem(), new ItemStack(Items.DIAMOND), "held item after the first offer");

        player.inventoryMenu.setCarried(new ItemStack(Items.EMERALD, 5));
        PixelmonHeldItemGameTest.offer(player, pokemon);
        PixelmonHeldItemGameTest.expect(helper, player.inventoryMenu.getCarried(), new ItemStack(Items.EMERALD, 4), "cursor after the exchange");
        PixelmonHeldItemGameTest.expect(helper, pokemon.getHeldItem(), new ItemStack(Items.EMERALD), "held item after the exchange");
        helper.assertValueEqual(PixelmonHeldItemGameTest.count(player, Items.DIAMOND), 1, "diamonds in the inventory");

        player.inventoryMenu.setCarried(ItemStack.EMPTY);
        PixelmonHeldItemGameTest.offer(player, pokemon);
        PixelmonHeldItemGameTest.expect(helper, player.inventoryMenu.getCarried(), new ItemStack(Items.EMERALD), "cursor after the take");
        helper.assertTrue(pokemon.getHeldItem().isEmpty(), "the Pokémon still holds an item");
        helper.succeed();
    }

    /**
     * Checks that an exchange with a full inventory drops the old held item once.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void anExchangeWithAFullInventoryDropsTheOldItem(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        pokemon.setHeldItem(new ItemStack(Items.NETHER_STAR));
        for (var slot = 0; slot < SLOTS; slot++) {
            player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }
        player.inventoryMenu.setCarried(new ItemStack(Items.EMERALD, 5));

        PixelmonHeldItemGameTest.offer(player, pokemon);

        PixelmonHeldItemGameTest.expect(helper, pokemon.getHeldItem(), new ItemStack(Items.EMERALD), "held item");
        var dropped = helper.getLevel().getEntitiesOfClass(ItemEntity.class, player.getBoundingBox().inflate(4), entity -> entity.getItem().is(Items.NETHER_STAR));
        helper.assertValueEqual(dropped.size(), 1, "dropped stacks");
        dropped.forEach(ItemEntity::discard);
        helper.succeed();
    }

    /**
     * Checks that a swap between two Pokémon changes nothing when a listener cancels the change of the first one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSwapCancelledForTheFirstPokemonChangesNothing(GameTestHelper helper) {
        PixelmonHeldItemGameTest.cancelledSwap(helper, true);
    }

    /**
     * Checks that a swap between two Pokémon changes nothing when a listener cancels the change of the second one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSwapCancelledForTheSecondPokemonChangesNothing(GameTestHelper helper) {
        PixelmonHeldItemGameTest.cancelledSwap(helper, false);
    }

    /**
     * Checks that an allowed swap between two Pokémon exchanges the items.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void anAllowedSwapExchangesTheItems(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var first = PixelmonFixture.give(player, "pikachu");
        var second = PixelmonFixture.give(player, "eevee");
        first.setHeldItem(new ItemStack(Items.EMERALD));
        second.setHeldItem(new ItemStack(Items.DIAMOND));

        PixelmonFixture.receive(player, new SwapHeldItemPacket(first.getPosition(), first.getUUID(), second.getPosition(), second.getUUID()));

        PixelmonHeldItemGameTest.expect(helper, first.getHeldItem(), new ItemStack(Items.DIAMOND), "first held item");
        PixelmonHeldItemGameTest.expect(helper, second.getHeldItem(), new ItemStack(Items.EMERALD), "second held item");
        helper.succeed();
    }

    /**
     * Checks that a Pokémon keeps its item when a listener cancels that the player withdraws it to the inventory.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledWithdrawalKeepsTheHeldItem(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        pokemon.setHeldItem(new ItemStack(Items.EMERALD));
        PixelmonHeldItemGameTest.forbid(pokemon);

        PixelmonFixture.receive(player, new WithdrawHeldItemPacket(pokemon.getPosition(), pokemon.getUUID()));

        PixelmonHeldItemGameTest.check(helper, player, pokemon, ItemStack.EMPTY, new ItemStack(Items.EMERALD));
    }

    /**
     * Checks that an allowed withdrawal moves the item to the inventory, and that a full inventory leaves it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aWithdrawalMovesTheItemIfItFits(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        pokemon.setHeldItem(new ItemStack(Items.EMERALD));
        for (var slot = 0; slot < SLOTS; slot++) {
            player.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }

        PixelmonFixture.receive(player, new WithdrawHeldItemPacket(pokemon.getPosition(), pokemon.getUUID()));
        PixelmonHeldItemGameTest.expect(helper, pokemon.getHeldItem(), new ItemStack(Items.EMERALD), "held item with a full inventory");

        player.getInventory().setItem(3, new ItemStack(Items.EMERALD, 7));
        PixelmonFixture.receive(player, new WithdrawHeldItemPacket(pokemon.getPosition(), pokemon.getUUID()));
        helper.assertTrue(pokemon.getHeldItem().isEmpty(), "the Pokémon still holds an item");
        helper.assertValueEqual(PixelmonHeldItemGameTest.count(player, Items.EMERALD), 8, "emeralds in the inventory");
        helper.succeed();
    }

    /**
     * Checks that a listener can give each Pokémon the same stack: every Pokémon gets a copy with one item, and the
     * stack of the listener does not change.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theStackOfAListenerIsCopied(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var first = PixelmonFixture.give(player, "pikachu");
        var second = PixelmonFixture.give(player, "eevee");
        var replacement = new ItemStack(Items.GOLD_INGOT, 5);
        PixelmonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.player() == player, payload -> payload.setItem(replacement));

        for (var pokemon : new Pokemon[]{first, second}) {
            player.inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 1));
            PixelmonHeldItemGameTest.offer(player, pokemon);
            helper.assertTrue(player.inventoryMenu.getCarried().isEmpty(), "the offered item stayed on the cursor");
            PixelmonHeldItemGameTest.expect(helper, pokemon.getHeldItem(), new ItemStack(Items.GOLD_INGOT), "held item");
        }

        helper.assertTrue(first.getHeldItem() != second.getHeldItem(), "two Pokémon share one stack");
        helper.assertValueEqual(replacement.getCount(), 5, "count of the stack of the listener");
        helper.succeed();
    }

    /**
     * Checks that an exchange for which Pixelmon posts no event still takes the offered item, and that the Pokémon keeps its
     * item if the offered item is not on the cursor.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void anExchangeWithoutAnEventKeepsTheTotal(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        var held = new ItemStack(Items.EMERALD);
        pokemon.setHeldItem(held);
        player.inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 2));

        var changed = HeldItemChanges.exchange(player, pokemon, new ItemStack(Items.DIAMOND), null, PixelmonHeldItemGameTest::setWithoutEvent);

        helper.assertTrue(changed, "the held item did not change");
        PixelmonHeldItemGameTest.expect(helper, pokemon.getHeldItem(), new ItemStack(Items.DIAMOND), "held item");
        PixelmonHeldItemGameTest.expect(helper, player.inventoryMenu.getCarried(), new ItemStack(Items.DIAMOND), "cursor");
        helper.assertValueEqual(PixelmonHeldItemGameTest.count(player, Items.EMERALD), 1, "old held items in the inventory");

        changed = HeldItemChanges.exchange(player, pokemon, new ItemStack(Items.GOLD_INGOT), null, PixelmonHeldItemGameTest::setWithoutEvent);

        helper.assertFalse(changed, "the Pokémon got an item that the player does not have");
        PixelmonHeldItemGameTest.expect(helper, pokemon.getHeldItem(), new ItemStack(Items.DIAMOND), "held item after the refusal");
        PixelmonHeldItemGameTest.expect(helper, player.inventoryMenu.getCarried(), new ItemStack(Items.DIAMOND), "cursor after the refusal");
        helper.assertValueEqual(PixelmonHeldItemGameTest.count(player, Items.EMERALD), 1, "emeralds after the refusal");
        helper.succeed();
    }

    /**
     * Checks that the Atlantis event after a change fires if a listener of another mod throws after the change, and that a
     * swap whose first change throws changes nothing.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aListenerThatThrowsLosesNoEventAndNoItem(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var first = PixelmonFixture.give(player, "pikachu");
        var second = PixelmonFixture.give(player, "eevee");
        first.setHeldItem(new ItemStack(Items.EMERALD));
        second.setHeldItem(new ItemStack(Items.DIAMOND));
        var changes = new AtomicInteger();
        var fails = new AtomicBoolean(true);
        PixelmonFixture.listen(UEvent.POKEMON_HELD_ITEM_POST, payload -> payload.pokemon().uuid().equals(first.getUUID()), payload -> changes.incrementAndGet());
        Pixelmon.EVENT_BUS.addListener(EventPriority.LOWEST, HeldItemChangedEvent.Post.class, event -> {
            if (event.getPokemon() == first && fails.getAndSet(false)) {
                throw new IllegalStateException("The GameTest throws after the change");
            }
        });

        PixelmonHeldItemGameTest.assertThrows(helper, () -> HeldItemChanges.swap(player, first, second, Pokemon::setHeldItem));
        PixelmonHeldItemGameTest.expect(helper, first.getHeldItem(), new ItemStack(Items.EMERALD), "first held item");
        PixelmonHeldItemGameTest.expect(helper, second.getHeldItem(), new ItemStack(Items.DIAMOND), "second held item");
        helper.assertValueEqual(changes.get(), 0, "events of the swap");

        fails.set(true);
        player.inventoryMenu.setCarried(new ItemStack(Items.GOLD_INGOT));
        PixelmonHeldItemGameTest.assertThrows(helper, () -> HeldItemChanges.exchange(player, first, new ItemStack(Items.GOLD_INGOT), null, Pokemon::setHeldItem));
        PixelmonHeldItemGameTest.expect(helper, first.getHeldItem(), new ItemStack(Items.GOLD_INGOT), "held item after the exchange");
        PixelmonHeldItemGameTest.expect(helper, player.inventoryMenu.getCarried(), new ItemStack(Items.EMERALD), "cursor after the exchange");
        helper.assertValueEqual(changes.get(), 1, "events of the exchange");
        helper.succeed();
    }

    /**
     * Checks that an action throws the error of the test.
     *
     * @param helper the helper of the running test
     * @param action the action
     */
    private static void assertThrows(GameTestHelper helper, Runnable action) {
        try {
            action.run();
        } catch (IllegalStateException expected) {
            return;
        }

        helper.fail("the error of the listener is lost");
    }

    /**
     * Sets the held item as Pixelmon does on a thread on which it posts no event.
     *
     * @param pokemon the Pokémon
     * @param item the new held item
     * @return {@code true}
     */
    private static boolean setWithoutEvent(Pokemon pokemon, ItemStack item) {
        try {
            var field = Pokemon.class.getDeclaredField("heldItem");
            field.setAccessible(true);
            field.set(pokemon, item);
            return true;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Swaps the items of two Pokémon while a listener cancels the change of one of them, and checks that both keep
     * their items.
     *
     * @param helper the helper of the running test
     * @param cancelFirst {@code true} to cancel the change of the first Pokémon, {@code false} for the second
     */
    private static void cancelledSwap(GameTestHelper helper, boolean cancelFirst) {
        var player = PixelmonFixture.player(helper);
        var first = PixelmonFixture.give(player, "pikachu");
        var second = PixelmonFixture.give(player, "eevee");
        first.setHeldItem(new ItemStack(Items.EMERALD));
        second.setHeldItem(new ItemStack(Items.DIAMOND));
        PixelmonHeldItemGameTest.forbid(cancelFirst ? first : second);

        PixelmonFixture.receive(player, new SwapHeldItemPacket(first.getPosition(), first.getUUID(), second.getPosition(), second.getUUID()));

        PixelmonHeldItemGameTest.expect(helper, first.getHeldItem(), new ItemStack(Items.EMERALD), "first held item");
        PixelmonHeldItemGameTest.expect(helper, second.getHeldItem(), new ItemStack(Items.DIAMOND), "second held item");
        helper.succeed();
    }

    /**
     * Cancels each later change of the held item of a Pokémon.
     *
     * @param pokemon the Pokémon
     */
    private static void forbid(Pokemon pokemon) {
        PixelmonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon.getUUID()), payload -> payload.cancel());
    }

    /**
     * Clicks the Pokémon in the inventory screen with the stack on the cursor.
     *
     * @param player the player
     * @param pokemon the Pokémon in the party of the player
     */
    private static void offer(ServerPlayer player, Pokemon pokemon) {
        PixelmonFixture.receive(player, new SetHeldItemPacket(pokemon.getPosition(), pokemon.getUUID()));
    }

    /**
     * Checks the cursor, the held item and that nothing came into the inventory, then ends the test.
     *
     * @param helper the helper of the running test
     * @param player the player
     * @param pokemon the Pokémon
     * @param cursor the expected stack on the cursor
     * @param held the expected held item
     */
    private static void check(GameTestHelper helper, ServerPlayer player, Pokemon pokemon, ItemStack cursor, ItemStack held) {
        PixelmonHeldItemGameTest.expect(helper, player.inventoryMenu.getCarried(), cursor, "cursor");
        PixelmonHeldItemGameTest.expect(helper, pokemon.getHeldItem(), held, "held item");
        helper.assertTrue(held.isEmpty() || player.inventoryMenu.getCarried() != pokemon.getHeldItem(), "the cursor and the Pokémon share one stack");
        for (var item : Set.of(Items.DIAMOND, Items.EMERALD)) {
            helper.assertValueEqual(PixelmonHeldItemGameTest.count(player, item), 0, item + " in the inventory");
        }

        helper.succeed();
    }

    /**
     * Counts the items of a type in the main inventory and the hotbar.
     *
     * @param player the player
     * @param item the item
     * @return the number of items
     */
    private static int count(ServerPlayer player, Item item) {
        return player.getInventory().items.stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    /**
     * Checks that two stacks have the same item, components and count.
     *
     * @param helper the helper of the running test
     * @param actual the stack to check
     * @param expected the expected stack
     * @param name the name of the stack in the failure
     */
    private static void expect(GameTestHelper helper, ItemStack actual, ItemStack expected, String name) {
        helper.assertTrue(ItemStack.matches(actual, expected), name + ": expected " + expected + ", was " + actual);
    }
}

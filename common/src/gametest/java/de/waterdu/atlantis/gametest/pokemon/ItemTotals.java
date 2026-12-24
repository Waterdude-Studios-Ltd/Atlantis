package de.waterdu.atlantis.gametest.pokemon;

import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.HeldItemEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * One change of a held item while a listener does something with the player, for the GameTests of the Pokémon mods. It
 * checks the rule that the player and the Pokémon together own exactly the items that they had before, except for what the
 * listener gave or took, and that {@link UEvent#POKEMON_HELD_ITEM_POST} fires once for each change that stays.
 */
public final class ItemTotals {

    /**
     * The item that a listener gives a Pokémon with {@code setItem}.
     */
    public static final Item REPLACEMENT = Items.GOLD_INGOT;

    private static final Item FILLER = Items.DIRT;
    private static final int SEARCH_RANGE = 16;

    private static final List<String> FAILURES = new ArrayList<>();
    private static int scenarios;
    private static @Nullable ItemTotals current;
    private static boolean registered;

    private final GameTestHelper helper;
    private final ServerPlayer player;
    private final List<UPokemon<?>> pokemon;
    private final Result result;
    private final Action action;
    private final Phase phase;
    private final boolean second;
    private final Map<Item, Integer> before;
    private final Map<Item, Integer> taken = new HashMap<>();
    private final List<ItemStack> held;
    private final List<UPokemon<?>> posts = new ArrayList<>();
    private boolean acted;

    /**
     * Counts the items at the start and makes this the scenario that the listeners serve.
     *
     * @param helper the helper of the running test
     * @param player the player
     * @param pokemon the Pokémon that take part
     * @param result what the listener decides
     * @param action what the listener does besides
     * @param phase when the listener acts
     * @param second {@code true} if the listener acts and decides for the second Pokémon, not the first
     */
    public ItemTotals(GameTestHelper helper, ServerPlayer player, List<UPokemon<?>> pokemon, Result result, Action action, Phase phase, boolean second) {
        ItemTotals.register();
        this.helper = helper;
        this.player = player;
        this.pokemon = pokemon;
        this.result = result;
        this.action = action;
        this.phase = phase;
        this.second = second;
        this.before = this.count(false);
        this.held = new ArrayList<>(pokemon.stream().map(UPokemon::heldItem).toList());
        current = this;
    }

    /**
     * Registers the listeners of all scenarios once.
     */
    private static void register() {
        if (registered) {
            return;
        }

        registered = true;
        Mods.modLoader().event(UEvent.POKEMON_HELD_ITEM_PRE).listen(payload -> {
            if (current != null && current.isActor(payload)) {
                current.act(Phase.PRE);
                switch (current.result) {
                    case CANCEL -> payload.cancel();
                    case REPLACE -> payload.setItem(new ItemStack(REPLACEMENT, 3));
                    case NONE -> {}
                }
            }

            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.POKEMON_HELD_ITEM_POST).listen(payload -> {
            if (current != null && current.takesPart(payload.pokemon())) {
                current.posts.add(payload.pokemon());
                if (current.isActor(payload)) {
                    current.act(Phase.POST);
                }
            }

            return InteractionResult.PASS;
        });
    }

    /**
     * Lets a native listener of the Pokémon mod act.
     *
     * @param pokemon the Pokémon of the native event
     */
    public static void nativePost(UPokemon<?> pokemon) {
        if (current != null && current.actor().uuid().equals(pokemon.uuid())) {
            current.act(Phase.NATIVE_POST);
        }
    }

    /**
     * @return the Pokémon for which the listener acts
     */
    private UPokemon<?> actor() {
        return this.pokemon.get(this.second ? 1 : 0);
    }

    /**
     * Checks if an event is for the Pokémon for which the listener acts.
     *
     * @param payload the payload of the event
     * @return {@code true} if the listener acts
     */
    private boolean isActor(HeldItemEventPayload payload) {
        return this.actor().uuid().equals(payload.pokemon().uuid());
    }

    /**
     * Checks if a Pokémon belongs to this scenario.
     *
     * @param other the Pokémon
     * @return {@code true} if it takes part
     */
    private boolean takesPart(UPokemon<?> other) {
        return this.pokemon.stream().anyMatch(member -> member.uuid().equals(other.uuid()));
    }

    /**
     * Runs the action once, in its phase.
     *
     * @param now the phase of the event
     */
    private void act(Phase now) {
        if (now == this.phase && !this.acted) {
            this.acted = true;
            this.action.run.accept(this, this.player);
        }
    }

    /**
     * Records a stack that the listener takes.
     *
     * @param stack the stack
     */
    private void take(ItemStack stack) {
        if (!stack.isEmpty()) {
            this.taken.merge(stack.getItem(), stack.getCount(), Integer::sum);
        }
    }

    /**
     * Ends a test: it fails if one of its scenarios failed, with the number of failures and the first ones.
     *
     * @param helper the helper of the running test
     */
    public static void finish(GameTestHelper helper) {
        var failures = List.copyOf(FAILURES);
        var count = scenarios;
        FAILURES.clear();
        scenarios = 0;
        helper.assertTrue(failures.isEmpty(), failures.size() + " of " + count + " scenarios failed: " + failures.stream().limit(6).toList());
        helper.assertTrue(count > 0, "no scenario ran");
        helper.succeed();
    }

    /**
     * Checks the items and the events after the change, and remembers a failure for {@link #finish}.
     *
     * @param cursorOffered the item that the player offered, or an empty stack
     */
    public void check(ItemStack cursorOffered) {
        scenarios++;
        try {
            this.verify(cursorOffered);
        } catch (GameTestAssertException e) {
            FAILURES.add(e.getMessage());
        }
    }

    /**
     * Checks the items and the events after the change.
     *
     * @param cursorOffered the item that the player offered, or an empty stack
     */
    private void verify(ItemStack cursorOffered) {
        current = null;
        var name = this.result + ", " + this.action + " in " + this.phase + (this.second ? " of the second" : "") + ", offered " + cursorOffered + ", held " + this.held;
        var after = this.count(this.action == Action.KICK && this.acted);
        var replaced = after.getOrDefault(REPLACEMENT, 0);
        var used = cursorOffered.isEmpty() ? 0 : replaced + this.taken.getOrDefault(REPLACEMENT, 0);
        var expected = 0;
        var actual = 0;
        for (var item : this.before.keySet()) {
            var limit = this.before.get(item) - this.taken.getOrDefault(item, 0);
            var found = after.getOrDefault(item, 0);
            this.helper.assertTrue(found <= limit, name + ": " + found + " " + item + " from " + limit);
            expected += limit;
            actual += found;
        }

        this.helper.assertValueEqual(actual, expected - used, name + ": items");
        for (var item : after.keySet()) {
            this.helper.assertTrue(this.before.containsKey(item) || item == REPLACEMENT || item == FILLER, name + ": " + item + " came from nowhere");
        }

        if (this.action == Action.TAKE_HELD_ITEM && this.phase != Phase.PRE) {
            return;
        }

        for (var index = 0; index < this.pokemon.size(); index++) {
            var member = this.pokemon.get(index);
            if (member.heldItem().isEmpty() && this.held.get(index).isEmpty()) {
                continue;
            }

            var changed = !ItemStack.matches(member.heldItem(), this.held.get(index));
            var posted = this.posts.stream().filter(other -> other.uuid().equals(member.uuid())).count();
            this.helper.assertValueEqual(posted, changed ? 1L : 0L, name + ": events after the change of Pokémon " + index);
        }
    }

    /**
     * Counts the items of the player, of the Pokémon and on the ground, without the filler.
     *
     * @param saved {@code true} to read the inventory from the saved data, for a player who left
     * @return the number of each item
     */
    private Map<Item, Integer> count(boolean saved) {
        var stacks = new ArrayList<ItemStack>();
        if (saved) {
            stacks.addAll(ItemTotals.savedInventory(this.player));
        } else {
            var inventory = this.player.getInventory();
            for (var slot = 0; slot < inventory.getContainerSize(); slot++) {
                stacks.add(inventory.getItem(slot));
            }

            stacks.add(this.player.inventoryMenu.getCarried());
            if (this.player.containerMenu != this.player.inventoryMenu) {
                stacks.add(this.player.containerMenu.getCarried());
            }
        }

        this.pokemon.forEach(member -> stacks.add(member.heldItem()));
        this.drops().forEach(entity -> stacks.add(entity.getItem()));
        var count = new HashMap<Item, Integer>();
        for (var stack : stacks) {
            if (!stack.isEmpty() && !stack.is(FILLER)) {
                count.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }

        return count;
    }

    /**
     * Reads the inventory that the server saved for a player.
     *
     * @param player the player
     * @return the saved stacks
     */
    private static List<ItemStack> savedInventory(ServerPlayer player) {
        var file = player.server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(player.getStringUUID() + ".dat");
        try {
            var stacks = new ArrayList<ItemStack>();
            var list = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getList("Inventory", Tag.TAG_COMPOUND);
            for (var index = 0; index < list.size(); index++) {
                stacks.add(ItemStack.parseOptional(player.registryAccess(), list.getCompound(index)));
            }

            return stacks;
        } catch (IOException e) {
            throw new IllegalStateException("The player was not saved", e);
        }
    }

    /**
     * @return the item entities near the player
     */
    private List<ItemEntity> drops() {
        return this.helper.getLevel().getEntitiesOfClass(ItemEntity.class, this.player.getBoundingBox().inflate(SEARCH_RANGE), entity -> !entity.isRemoved());
    }

    /**
     * Removes what this scenario leaves in the world: the drops and the player.
     */
    public void cleanUp() {
        current = null;
        this.drops().forEach(ItemEntity::discard);
        if (!this.player.hasDisconnected()) {
            GameTestPlayers.logOut(this.player);
        }

        this.drops().forEach(ItemEntity::discard);
    }

    /**
     * What the listener decides about the change.
     */
    public enum Result {

        NONE,
        CANCEL,
        REPLACE,
    }

    /**
     * When the listener acts.
     */
    public enum Phase {

        PRE,
        POST,
        NATIVE_POST,
    }

    /**
     * What the listener does with the player.
     */
    public enum Action {

        NOTHING((totals, player) -> {}),
        CLOSE_MENU((totals, player) -> player.closeContainer()),
        OPEN_MENU((totals, player) -> player.openMenu(new SimpleMenuProvider((id, inventory, viewer) -> ChestMenu.threeRows(id, inventory, new SimpleContainer(27)), Component.literal("Chest")))),
        OPEN_PAGE((totals, player) -> AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().title("Empty").build()))),
        EMPTY_CURSOR((totals, player) -> {
            totals.take(player.inventoryMenu.getCarried());
            player.inventoryMenu.setCarried(ItemStack.EMPTY);
        }),
        REPLACE_CURSOR((totals, player) -> {
            totals.take(player.inventoryMenu.getCarried());
            player.inventoryMenu.setCarried(new ItemStack(FILLER, 3));
        }),
        EMPTY_HAND((totals, player) -> {
            totals.take(player.getMainHandItem());
            player.getInventory().setItem(player.getInventory().selected, ItemStack.EMPTY);
        }),
        SHRINK_HAND((totals, player) -> {
            totals.take(player.getMainHandItem());
            player.getMainHandItem().setCount(0);
        }),
        FILL_INVENTORY((totals, player) -> {
            for (var slot = 0; slot < player.getInventory().items.size(); slot++) {
                totals.take(player.getInventory().getItem(slot));
                player.getInventory().setItem(slot, new ItemStack(FILLER, 64));
            }
        }),
        TAKE_HELD_ITEM((totals, player) -> {
            var pokemon = totals.actor();
            totals.take(pokemon.heldItem());
            totals.held.set(totals.second ? 1 : 0, ItemStack.EMPTY);
            current = null;
            pokemon.setHeldItem(ItemStack.EMPTY);
            current = totals;
        }),
        REMOVE_POKEMON((totals, player) -> Mods.pokemon().party(PlayerReference.get(player)).remove(totals.actor())),
        KICK((totals, player) -> GameTestPlayers.logOut(player));

        private final BiConsumer<ItemTotals, ServerPlayer> run;

        /**
         * Creates an action.
         *
         * @param run does the action
         */
        Action(BiConsumer<ItemTotals, ServerPlayer> run) {
            this.run = run;
        }
    }
}

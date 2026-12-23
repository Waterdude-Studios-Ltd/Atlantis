package de.waterdu.atlantis.mod.impl.pixelmon;

import com.pixelmonmod.pixelmon.api.events.HeldItemChangedEvent;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.comm.EnumUpdateType;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;

/**
 * Moves the items of Pixelmon's held item packets. The rule is that the player and the Pokémon together own the same items
 * before and after a packet, except for what a listener gives or takes itself.
 *
 * <p>Pixelmon 9.4.2 moves the items before it asks its listeners, and ignores that a listener cancelled the change. Here,
 * nothing moves while the listeners run. After the last one, the change is cancelled if the offered item or the held item
 * is no longer where it was, for example because a listener closed the screen. Else the offered item leaves the cursor at
 * that moment. The old held item goes to the player as they are after the change. The Atlantis event after the change fires
 * last, when all items have their place.
 *
 * <p>One case is not safe: a listener of another mod that takes the offered item from the player itself, for its own use.
 * The change is refused then, because the offered item is no longer on the cursor, and the item that the listener took is
 * not given back. Pixelmon's event cannot tell that a listener used the item, and a guess could duplicate items.
 *
 * <p>The packets run on the server thread, one after the other, so there is one current change.
 */
@ApiStatus.Internal
public final class HeldItemChanges {

    private static @Nullable Change current;
    private static @Nullable ItemStack restored;

    private HeldItemChanges() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Listens to the event before a change: first to know which event belongs to the current change, and last to take the
     * offered item. An event of a restore is never cancelled.
     *
     * @param bus the Pixelmon event bus
     */
    public static void register(IEventBus bus) {
        bus.addListener(EventPriority.HIGHEST, true, HeldItemChangedEvent.Pre.class, event -> {
            if (current != null && current.event == null && event.getPokemon() == current.pokemon) {
                current.event = event;
            }
        });
        bus.addListener(EventPriority.LOWEST, true, HeldItemChangedEvent.Pre.class, event -> {
            if (current == null || event != current.event) {
                return;
            }

            if (restored != null) {
                event.setCanceled(false);
                event.setHeldItem(restored);
            } else if (!event.isCanceled()) {
                current.committed = current.pokemon.getHeldItem() == current.held && current.commit.getAsBoolean();
                event.setCanceled(!current.committed);
            }
        });
    }

    /**
     * Checks if a Pokémon gets its old item back now. The Atlantis listeners do not hear of it, because for them the
     * exchange did not occur.
     *
     * @return {@code true} while an item is put back
     */
    public static boolean isRestoring() {
        return restored != null;
    }

    /**
     * Holds the Atlantis event after a change back until all items have their place.
     *
     * @param pokemon the Pokémon of the event
     * @param emission fires the event
     * @return {@code false} if the event does not belong to the current change, so the caller fires it
     */
    public static boolean holdPost(Pokemon pokemon, Runnable emission) {
        if (current == null || current.pokemon != pokemon || !current.committed || current.post != null) {
            return false;
        }

        current.post = emission;
        return true;
    }

    /**
     * Exchanges the held item with the cursor of the inventory screen. In creative mode, only the client knows the cursor, so
     * no item of the player moves.
     *
     * @param player the player
     * @param pokemon the Pokémon
     * @param item the new held item with a count of 1, or an empty stack
     * @param predicted the cursor that the client shows already, or {@code null} if it is not known
     * @param setter changes the held item and gives {@code false} if it did not change
     * @return {@code true} if the held item changed
     */
    public static boolean exchange(ServerPlayer player, Pokemon pokemon, ItemStack item, @Nullable ItemStack predicted, BiPredicate<Pokemon, ItemStack> setter) {
        var creative = player.isCreative();
        var held = pokemon.getHeldItem();
        var offered = item.copy();
        var change = new Change(pokemon, held, () -> creative || HeldItemChanges.takeFromCursor(player, offered));
        var changed = change.run(item, setter, () -> {
            if (!creative) {
                HeldItemChanges.give(player, change.changed ? held : change.committed ? offered.copy() : ItemStack.EMPTY, true);
            }
        });

        if (!changed || predicted == null || !ItemStack.matches(player.inventoryMenu.getCarried(), predicted)) {
            HeldItemChanges.refresh(player, pokemon, !creative);
        }

        return changed;
    }

    /**
     * Moves the held item to the inventory.
     *
     * @param player the player
     * @param pokemon the Pokémon
     * @param setter changes the held item and gives {@code false} if it did not change
     * @return {@code true} if the held item changed
     */
    public static boolean withdraw(ServerPlayer player, Pokemon pokemon, BiPredicate<Pokemon, ItemStack> setter) {
        var held = pokemon.getHeldItem();
        var change = new Change(pokemon, held, () -> HeldItemChanges.isPresent(player));
        var changed = change.run(ItemStack.EMPTY, setter, () -> HeldItemChanges.give(player, change.changed ? held : ItemStack.EMPTY, false));
        if (!changed) {
            HeldItemChanges.refresh(player, pokemon, true);
        }

        return changed;
    }

    /**
     * Exchanges the held items of two Pokémon, or changes none of them. If a listener cancels the second change, the first
     * Pokémon gets its old item back. If a listener gave it another item meanwhile, the old item goes to the player.
     *
     * @param player the player
     * @param first the first Pokémon
     * @param second the second Pokémon
     * @param setter changes the held item and gives {@code false} if it did not change
     * @return {@code true} if both held items changed
     */
    public static boolean swap(ServerPlayer player, Pokemon first, Pokemon second, BiPredicate<Pokemon, ItemStack> setter) {
        var firstHeld = first.getHeldItem();
        var secondHeld = second.getHeldItem();
        var firstChange = new Change(first, firstHeld, () -> second.getHeldItem() == secondHeld);
        var secondChange = new Change(second, secondHeld, () -> true);
        try {
            if (firstChange.set(secondHeld, setter)) {
                secondChange.set(firstHeld, setter);
            }
        } finally {
            if (secondChange.changed) {
                firstChange.firePost();
                secondChange.firePost();
            } else {
                if (firstChange.changed) {
                    HeldItemChanges.takeBack(player, firstChange, setter);
                }

                HeldItemChanges.refresh(player, first, false);
                HeldItemChanges.refresh(player, second, false);
            }
        }

        return secondChange.changed;
    }

    /**
     * Undoes the first change of an exchange whose second change did not take place, because a listener canceled it or a
     * listener of another mod threw an error.
     *
     * @param player the player
     * @param change the first change
     * @param setter changes the held item
     */
    private static void takeBack(ServerPlayer player, Change change, BiPredicate<Pokemon, ItemStack> setter) {
        if (change.pokemon.getHeldItem() == change.placed) {
            HeldItemChanges.restore(change.pokemon, change.held, setter);
        } else {
            HeldItemChanges.give(player, change.held, false);
        }
    }

    /**
     * Gives a Pokémon the item back that it had before an exchange that did not complete. No listener can stop it.
     *
     * @param pokemon the Pokémon
     * @param item its old item
     * @param setter changes the held item
     */
    private static void restore(Pokemon pokemon, ItemStack item, BiPredicate<Pokemon, ItemStack> setter) {
        restored = item;
        try {
            new Change(pokemon, pokemon.getHeldItem(), () -> true).set(item, setter);
        } finally {
            restored = null;
        }
    }

    /**
     * Takes one offered item from the cursor as it is now.
     *
     * @param player the player
     * @param offered the item, or an empty stack if the player offers nothing
     * @return {@code false} if the cursor does not have the item now, or the player left or died
     */
    private static boolean takeFromCursor(ServerPlayer player, ItemStack offered) {
        if (!HeldItemChanges.isPresent(player)) {
            return false;
        }

        if (offered.isEmpty()) {
            return true;
        }

        var cursor = player.inventoryMenu.getCarried();
        if (cursor.isEmpty() || !ItemStack.isSameItemSameComponents(cursor, offered)) {
            return false;
        }

        player.inventoryMenu.setCarried(cursor.copyWithCount(cursor.getCount() - 1));
        return true;
    }

    /**
     * Gives a player an item: on the cursor if the inventory screen is the current menu and the cursor has room, else in the
     * inventory. What does not fit falls to the ground, as everything does for a player who left or died.
     *
     * @param player the player
     * @param item the item, or an empty stack
     * @param toCursor {@code true} to use the cursor first
     */
    private static void give(ServerPlayer player, ItemStack item, boolean toCursor) {
        if (item.isEmpty()) {
            return;
        }

        if (HeldItemChanges.isPresent(player)) {
            var cursor = player.inventoryMenu.getCarried();
            if (toCursor && player.containerMenu == player.inventoryMenu) {
                if (cursor.isEmpty()) {
                    player.inventoryMenu.setCarried(item);
                    return;
                }

                if (ItemStack.isSameItemSameComponents(cursor, item) && cursor.getCount() + item.getCount() <= cursor.getMaxStackSize()) {
                    cursor.grow(item.getCount());
                    return;
                }
            }

            player.getInventory().add(item);
        }

        if (!item.isEmpty()) {
            player.drop(item, false);
        }
    }

    /**
     * Checks if items that go to a player stay with them.
     *
     * @param player the player
     * @return {@code false} for a player who left, whose inventory is saved already, and for a dead player
     */
    private static boolean isPresent(ServerPlayer player) {
        return player.isAlive() && !player.hasDisconnected();
    }

    /**
     * Sends the held item of the Pokémon, and the inventory with the cursor, to the client again, which showed the change
     * already. If another menu is open, the inventory stays as that menu shows it.
     *
     * @param player the player
     * @param pokemon the Pokémon
     * @param inventory {@code true} to send the inventory
     */
    private static void refresh(ServerPlayer player, Pokemon pokemon, boolean inventory) {
        if (inventory && player.containerMenu == player.inventoryMenu) {
            player.inventoryMenu.sendAllDataToRemote();
        }

        pokemon.markDirty(EnumUpdateType.HeldItem);
    }

    /**
     * Checks if an inventory has room for a held item.
     *
     * @param inventory the inventory
     * @param item the item, with a count of 1
     * @return {@code true} if there is a free slot or a stack with room
     */
    public static boolean fits(Inventory inventory, ItemStack item) {
        return inventory.getFreeSlot() != Inventory.NOT_FOUND_INDEX || inventory.getSlotWithRemainingSpace(item) != Inventory.NOT_FOUND_INDEX;
    }

    /**
     * One change of the held item of one Pokémon.
     */
    private static final class Change {

        private final Pokemon pokemon;
        private final ItemStack held;
        private final BooleanSupplier commit;
        private HeldItemChangedEvent.@Nullable Pre event;
        private boolean committed;
        private boolean changed;
        private ItemStack placed = ItemStack.EMPTY;
        private @Nullable Runnable post;

        /**
         * Creates a change that did not start.
         *
         * @param pokemon the Pokémon
         * @param held the item that the Pokémon holds before the change. The change is canceled if a listener replaced it.
         * @param commit runs after the last listener; it takes the offered item, or gives {@code false} to cancel the change
         */
        private Change(Pokemon pokemon, ItemStack held, BooleanSupplier commit) {
            this.pokemon = pokemon;
            this.held = held;
            this.commit = commit;
        }

        /**
         * Changes the held item, moves the other items, and then fires the Atlantis event. The items move also if a listener
         * of another mod throws after the change. The event fires then only if the listener of Atlantis ran before that
         * one: Pixelmon's bus calls no more listeners after an error, so {@link #holdPost} got no event.
         *
         * @param item the new held item
         * @param setter changes the held item
         * @param settle moves the other items
         * @return {@code true} if the held item changed
         */
        private boolean run(ItemStack item, BiPredicate<Pokemon, ItemStack> setter, Runnable settle) {
            try {
                this.set(item, setter);
            } finally {
                settle.run();
                this.firePost();
            }

            return this.changed;
        }

        /**
         * Changes the held item. If a listener of another mod throws after the change, it still counts. If Pixelmon posted no
         * event, for example because it was called on another thread, the offered item is taken after the change. If it is
         * not there, the Pokémon gets its old item back.
         *
         * @param item the new held item
         * @param setter changes the held item
         * @return {@code true} if the held item changed
         */
        private boolean set(ItemStack item, BiPredicate<Pokemon, ItemStack> setter) {
            var outer = current;
            current = this;
            try {
                this.changed = setter.test(this.pokemon, item);
            } catch (RuntimeException e) {
                this.changed = this.committed && this.pokemon.getHeldItem() != this.held;
                throw e;
            } finally {
                current = outer;
                this.placed = this.pokemon.getHeldItem();
            }

            if (this.changed && !this.committed && restored == null) {
                this.committed = this.commit.getAsBoolean();
                if (!this.committed) {
                    HeldItemChanges.restore(this.pokemon, this.held, setter);
                    this.changed = false;
                }
            }

            return this.changed;
        }

        /**
         * Fires the Atlantis event after the change, if there is one.
         */
        private void firePost() {
            if (this.post != null) {
                this.post.run();
            }
        }
    }
}

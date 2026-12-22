package de.waterdu.atlantis.mod.impl.cobblemon.event;

import com.cobblemon.mod.common.api.events.pokemon.HeldItemEvent;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.common.collect.MapMaker;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Applies what the listeners of the held item event decided to Cobblemon's event. The rule is that the player and the
 * Pokémon together own the same items before and after a change, except for what a listener gives or takes itself.
 *
 * <p>Checked in Cobblemon 1.8.3: {@code Pokemon.swapHeldItem} shrinks the stack that the event has at its end, and returns
 * a copy of the held item from its start. For a cancelled event it returns the offered stack. Its callers then give that
 * stack to the player or drop it, although it never left the hand or the item entity. So the class remembers the start of
 * each change, and refuses it if the offered stack or the held item is no longer where it was after the listeners.
 */
final class CobblemonHeldItems {

    private static final double PICK_UP_RANGE = 16;
    private static final String OFFER_METHOD = "offerItem";
    private static final Map<HeldItemEvent.Pre, Offer> STARTED = new MapMaker().weakKeys().makeMap();
    private static final Map<Pokemon, Offer> CHANGED = new MapMaker().weakKeys().makeMap();
    private static final Map<Pokemon, Boolean> UNCHANGED = new MapMaker().weakKeys().makeMap();

    private CobblemonHeldItems() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Remembers the items before the listeners run.
     *
     * @param event the Cobblemon event
     */
    static void begin(HeldItemEvent.Pre event) {
        var owner = event.getPokemon().getOwnerPlayer();
        var offered = event.getReceiving();
        STARTED.put(event, new Offer(
                event, offered, !offered.isEmpty(), CobblemonHeldItems.isInPlace(event.getPokemon(), owner, offered),
                CobblemonHeldItems.isPresent(owner) ? owner : null, event.getPokemon().heldItem()
        ));
    }

    /**
     * Ends the event before a change, after all listeners. The change goes on if no listener cancelled it and all items are
     * still in their place.
     *
     * @param event the Cobblemon event
     * @param cancelled {@code true} if an Atlantis listener cancelled the change
     * @param item the item from the listeners, which can be the offered stack
     */
    static void end(HeldItemEvent.Pre event, boolean cancelled, ItemStack item) {
        var offer = STARTED.remove(event);
        UNCHANGED.remove(event.getPokemon());
        if (offer == null) {
            CobblemonHeldItems.begin(event);
            offer = STARTED.remove(event);
        }

        if (cancelled || !offer.isIntact()) {
            CobblemonHeldItems.refuse(offer);
            return;
        }

        CobblemonHeldItems.replace(event, item);
        CHANGED.put(event.getPokemon(), offer);
    }

    /**
     * Gives the Pokémon another item than the offered one. The offered stack is used up as Cobblemon would do it, and the
     * Pokémon gets a copy, so that the stack of the listener does not change.
     *
     * @param event the Cobblemon event
     * @param item the item from the listeners, which can be the offered stack
     */
    private static void replace(HeldItemEvent.Pre event, ItemStack item) {
        var offered = event.getReceiving();
        if (item == offered) {
            return;
        }

        if (event.getDecrement()) {
            offered.shrink(1);
            event.setDecrement(false);
        }

        event.setReceiving(item.copyWithCount(1));
    }

    /**
     * Stops the change. If the offered stack was in a place of its own, Cobblemon must not give it back. The event then goes
     * on, but the Pokémon gets the item that it has, and the caller gets nothing.
     *
     * @param offer the start of the change
     */
    private static void refuse(Offer offer) {
        var event = offer.event();
        var pokemon = event.getPokemon();
        if (!offer.inPlace() && (!offer.hadItem() || !ItemStack.matches(offer.stack(), offer.held()))) {
            event.cancel();
            return;
        }

        event.setReceiving(pokemon.heldItem());
        event.setDecrement(false);
        event.setReturning(ItemStack.EMPTY);
        UNCHANGED.put(pokemon, true);
    }

    /**
     * Checks if the event after a change belongs to a change that {@link #end} turned into nothing.
     *
     * @param event the Cobblemon event
     * @return {@code true} if the held item did not change
     */
    static boolean isUnchanged(HeldItemEvent.Post event) {
        return UNCHANGED.remove(event.getPokemon()) != null;
    }

    /**
     * Ends the event after a change. If the owner left or died in a listener, their inventory is saved or dropped already.
     * The old held item, which Cobblemon would add to it, then falls to the ground.
     *
     * @param event the Cobblemon event
     */
    static void finish(HeldItemEvent.Post event) {
        var offer = CHANGED.remove(event.getPokemon());
        if (offer == null || offer.owner() == null || CobblemonHeldItems.isPresent(offer.owner()) || !CobblemonHeldItems.isOfferedByPlayer()) {
            return;
        }

        var returned = offer.event().getReturning();
        offer.event().setReturning(ItemStack.EMPTY);
        if (!returned.isEmpty()) {
            offer.owner().drop(returned, false);
        }
    }

    /**
     * Checks if the current change is the click of a player on their Pokémon. Other callers do not give the old held item to
     * the owner.
     *
     * @return {@code true} if Cobblemon gives the old held item to the player next
     */
    private static boolean isOfferedByPlayer() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getMethodName().equals(OFFER_METHOD) && frame.getClassName().equals(PokemonEntity.class.getName())
        ));
    }

    /**
     * Checks if items that go to a player stay with them.
     *
     * @param player the player, or {@code null}
     * @return {@code false} for no player, for one who left, whose inventory is saved already, and for a dead one
     */
    private static boolean isPresent(@Nullable ServerPlayer player) {
        return player != null && player.isAlive() && !player.hasDisconnected();
    }

    /**
     * Checks if a stack is the object in a slot of the owner or in an item entity near the Pokémon.
     *
     * @param pokemon the Pokémon
     * @param owner the owner of the Pokémon, or {@code null}
     * @param stack the stack
     * @return {@code true} if a second place would get the stack when Cobblemon gives it back
     */
    private static boolean isInPlace(Pokemon pokemon, @Nullable ServerPlayer owner, ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }

        if (owner != null) {
            for (var slot = 0; slot < owner.getInventory().getContainerSize(); slot++) {
                if (owner.getInventory().getItem(slot) == stack) {
                    return true;
                }
            }
        }

        var entity = pokemon.getEntity();
        return entity != null && !entity.level().getEntitiesOfClass(
                ItemEntity.class, entity.getBoundingBox().inflate(PICK_UP_RANGE), item -> !item.isRemoved() && item.getItem() == stack
        ).isEmpty();
    }

    /**
     * The items before the listeners of a change ran.
     *
     * @param event the Cobblemon event
     * @param stack the offered stack
     * @param hadItem {@code true} if the offered stack was not empty
     * @param inPlace {@code true} if the offered stack was in the inventory of the owner or in an item entity
     * @param owner the owner of the Pokémon, or {@code null} if there is none who can get items
     * @param held a copy of the held item
     */
    private record Offer(HeldItemEvent.Pre event, ItemStack stack, boolean hadItem, boolean inPlace, @Nullable ServerPlayer owner, ItemStack held) {

        /**
         * Checks that no listener moved the items that the change uses, and that the owner is still there. The change does
         * not use the offered stack if a listener of another mod gives the Pokémon another stack and turned off that
         * Cobblemon takes an item. That listener then decides what happens to the offered stack.
         *
         * @return {@code true} if the change can go on
         */
        private boolean isIntact() {
            var pokemon = this.event.getPokemon();
            if (!ItemStack.matches(pokemon.heldItem(), this.held) || (this.owner != null && !CobblemonHeldItems.isPresent(this.owner))) {
                return false;
            }

            if (this.event.getReceiving() != this.stack && !this.event.getDecrement()) {
                return true;
            }

            return this.hadItem != this.stack.isEmpty() && (!this.inPlace || CobblemonHeldItems.isInPlace(pokemon, this.owner, this.stack));
        }
    }
}

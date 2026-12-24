package de.waterdu.atlantis.mod.impl.cobblemon.event;

import com.cobblemon.mod.common.api.events.pokemon.HeldItemEvent;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.common.collect.MapMaker;
import de.waterdu.atlantis.mod.impl.cobblemon.mixin.CobblemonMixinPlugin;
import de.waterdu.atlantis.mod.impl.cobblemon.mixin.HeldItemFrames;
import de.waterdu.atlantis.util.item.ItemUtils;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Applies what the listeners of the held item event decided to Cobblemon's event. The rule is that the player and the
 * Pokémon together own the same items before and after a change, except for what a listener gives or takes itself.
 *
 * <p>Checked in Cobblemon 1.8.3: {@code Pokemon.swapHeldItem} shrinks the stack that the event has at its end, and returns
 * a copy of the held item from its start. For a canceled event it returns the offered stack. Its callers then give that
 * stack to the player or drop it, although it never left the hand or the item entity. So the class remembers the start of
 * each change, and refuses it if the offered stack or the held item is no longer where it was after the listeners.
 *
 * <p>The mixins in {@code de.waterdu.atlantis.mixin.cobblemon} send the offer of a player and the pick-up of a Pokémon
 * through {@link #swap}. There, a refused change is a canceled event, and the caller stops, whoever canceled. For another
 * caller, or if the mixins are off because Cobblemon changed, a change that Atlantis refuses becomes a change to the item
 * that the Pokémon has, and the caller gets nothing back. The class cannot correct a cancel by another mod there.
 *
 * <p>An offer of a cosmetic item goes through {@link #swap} too. Atlantis has no event for it, so only other mods cancel
 * it, and without the mixin nothing corrects that.
 *
 * <p>These limits stay:
 * <ul>
 *   <li>A stack that is not in a slot of the owner or in an item entity near the Pokémon, such as the one on the cursor,
 *   takes the path of Cobblemon. A cancel gives it back or drops it.</li>
 *   <li>If the owner leaves or dies in a listener of a cosmetic item that nobody cancels, Cobblemon still gives the old
 *   cosmetic item to that player.</li>
 *   <li>With the mixins off, a cancel by an Atlantis listener is not a cancel for other mods: they get the event after the
 *   change, with the item that the Pokémon has, and the player gets the message and the sound of an offer.</li>
 *   <li>A Pokémon tries a refused pick-up again at each tick, with an event each time.</li>
 * </ul>
 */
@ApiStatus.Internal
public final class CobblemonHeldItems {

    private static final double PICK_UP_RANGE = 16;
    private static final String OFFER_METHOD = "offerItem";
    private static final Map<HeldItemEvent.Pre, Offer> STARTED = new MapMaker().weakKeys().makeMap();
    private static final Map<Pokemon, Applied> CHANGED = new MapMaker().weakKeys().makeMap();
    private static final Map<Pokemon, Boolean> UNCHANGED = new MapMaker().weakKeys().makeMap();
    private static final ThreadLocal<@Nullable Call> CALL = new ThreadLocal<>();

    private CobblemonHeldItems() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Changes a held or cosmetic item for a caller that stops when the change is refused. This is only for a stack that
     * stays in its place, or for no item. A stack without a place must come back to its owner, so for it the change runs as
     * in Cobblemon.
     *
     * <p>Cobblemon stops the event at the first listener that cancels it. If that is before {@link #track}, the event is not
     * known here, and the offered stack that comes back tells the cancel.
     *
     * <p>A listener can call this again while it runs. The outer call is then hidden, also for a stack without a place, so
     * that it does not take the inner event for its own.
     *
     * @param pokemon the Pokémon
     * @param stack the offered stack
     * @param change changes the item and returns the stack that Cobblemon gives back
     * @return the result of the change
     */
    public static Swap swap(Pokemon pokemon, ItemStack stack, Supplier<ItemStack> change) {
        var owner = pokemon.getOwnerPlayer();
        var stays = stack.isEmpty() || CobblemonHeldItems.isInPlace(pokemon, owner, stack);
        var call = stays ? new Call(pokemon, stack, CobblemonHeldItems.isInInventory(owner, stack) ? owner : null, pokemon.getEntity()) : null;
        var outer = CALL.get();
        CALL.set(call);
        try {
            var returned = change.get();
            if (call == null) {
                return new Swap(returned, false);
            }

            var refused = call.event == null ? returned == stack : call.event.isCanceled();
            if (refused) {
                CobblemonHeldItems.undo(call);
            }

            return new Swap(returned, refused);
        } finally {
            CALL.set(outer);
        }
    }

    /**
     * Takes back what {@link #end} did, if a listener of another mod canceled the event after it.
     *
     * @param call the refused call
     */
    private static void undo(Call call) {
        var change = CHANGED.get(call.pokemon);
        if (change != null && change.event().refersTo(call.event)) {
            CHANGED.remove(call.pokemon);
        }

        if (call.used != null) {
            call.used.grow(1);
            CobblemonHeldItems.returnUsed(call);
        }
    }

    /**
     * Gives the used item back by itself if a later listener took the offered stack out of its place, or put another stack
     * there when the last item was used. The item goes to the player who offered it, or to the ground.
     *
     * @param call the refused call, whose used stack has all its items again
     */
    private static void returnUsed(Call call) {
        if (call.used != call.stack || call.stack.isEmpty() || CobblemonHeldItems.isInPlace(call.pokemon, call.owner, call.stack)) {
            return;
        }

        var item = call.stack.copyWithCount(1);
        call.stack.shrink(1);

        if (CobblemonHeldItems.isPresent(call.owner)) {
            ItemUtils.giveOrDrop(call.owner, item);
        } else if (call.owner != null) {
            call.owner.drop(item, false);
        } else if (call.entity != null) {
            call.entity.spawnAtLocation(item);
        }
    }

    /**
     * Finds the call of {@link #swap} that an event belongs to. A listener can change the held item of another Pokémon, or
     * of the same one, while the event runs. Such a change has an event of its own.
     *
     * @param event the Cobblemon event
     * @return the call, or {@code null} if the caller does not stop at a refused change
     */
    private static @Nullable Call callOf(HeldItemEvent.Pre event) {
        var call = CALL.get();
        return call != null && call.event == event ? call : null;
    }

    /**
     * Remembers the event of the running call of {@link #swap}. A listener that ran before can have replaced the stack in
     * the event, or changed the same Pokémon with an event of its own, so the running methods tell which event it is.
     *
     * <p>Without a call, it checks that the change does not come from the code that a mixin changes. If it does, another
     * mod replaced that code, and the log tells it once.
     *
     * @param event the Cobblemon event
     */
    static void track(HeldItemEvent.Pre event) {
        var call = CALL.get();
        if (call == null) {
            var bypassed = StackWalker.getInstance().walk(HeldItemFrames::bypassedMixin);
            if (bypassed != null) {
                CobblemonMixinPlugin.warnBypassed(bypassed);
            }
        } else if (call.event == null && call.pokemon == event.getPokemon() && StackWalker.getInstance().walk(HeldItemFrames::isOutermostChange)) {
            call.event = event;
        }
    }

    /**
     * Remembers the items before the listeners run.
     *
     * @param event the Cobblemon event
     */
    static void begin(HeldItemEvent.Pre event) {
        var owner = event.getPokemon().getOwnerPlayer();
        var offered = event.getReceiving();
        CobblemonHeldItems.track(event);
        STARTED.put(event, new Offer(
                offered, !offered.isEmpty(), CobblemonHeldItems.isInPlace(event.getPokemon(), owner, offered),
                CobblemonHeldItems.isPresent(owner) ? owner : null, event.getPokemon().heldItem()
        ));
    }

    /**
     * Ends the event before a change, after all listeners. The change goes on if no listener canceled it and all items are
     * still in their place.
     *
     * @param event the Cobblemon event
     * @param canceled {@code true} if an Atlantis listener canceled the change
     * @param item the item from the listeners, which can be the offered stack
     */
    static void end(HeldItemEvent.Pre event, boolean canceled, ItemStack item) {
        var offer = STARTED.remove(event);
        UNCHANGED.remove(event.getPokemon());
        if (offer == null) {
            CobblemonHeldItems.begin(event);
            offer = STARTED.remove(event);
        }

        if (canceled || !offer.isIntact(event)) {
            CobblemonHeldItems.refuse(event, offer);
            return;
        }

        CobblemonHeldItems.replace(event, item);
        CHANGED.put(event.getPokemon(), new Applied(new WeakReference<>(event), new WeakReference<>(offer.owner())));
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
            var call = CobblemonHeldItems.callOf(event);
            if (call != null) {
                call.used = offered;
            }
        }

        event.setReceiving(item.copyWithCount(1));
    }

    /**
     * Stops the change. If the offered stack was in a place of its own, and the caller does not stop at a canceled event,
     * Cobblemon must not give the stack back. The event then goes on, but the Pokémon gets the item that it has, and the
     * caller gets nothing.
     *
     * @param event the Cobblemon event
     * @param offer the start of the change
     */
    private static void refuse(HeldItemEvent.Pre event, Offer offer) {
        var pokemon = event.getPokemon();
        if (CobblemonHeldItems.callOf(event) != null || (!offer.inPlace() && (!offer.hadItem() || !ItemStack.matches(offer.stack(), offer.held())))) {
            event.cancel();
            return;
        }

        event.setReceiving(pokemon.heldItem());
        event.setDecrement(false);
        event.setReturning(ItemStack.EMPTY);
        UNCHANGED.put(pokemon, true);
    }

    /**
     * Checks if the event after a change belongs to a change that {@link #end} let through. It does not if {@link #end}
     * turned the change into nothing, or for the copy of the client, for which Cobblemon 1.8.3 posts only the event after the
     * change.
     *
     * @param event the Cobblemon event
     * @return {@code true} if the held item changed on the server side
     */
    static boolean isChanged(HeldItemEvent.Post event) {
        return UNCHANGED.remove(event.getPokemon()) == null && CHANGED.containsKey(event.getPokemon());
    }

    /**
     * Ends the event after a change. If the owner left or died in a listener, their inventory is saved or dropped already.
     * The old held item, which Cobblemon would add to it, then falls to the ground.
     *
     * @param event the Cobblemon event
     */
    static void finish(HeldItemEvent.Post event) {
        var change = CHANGED.remove(event.getPokemon());
        if (change == null) {
            return;
        }

        var before = change.event().get();
        var owner = change.owner().get();
        if (before == null || owner == null || CobblemonHeldItems.isPresent(owner) || !CobblemonHeldItems.isOfferedByPlayer()) {
            return;
        }

        var returned = before.getReturning();
        before.setReturning(ItemStack.EMPTY);
        if (!returned.isEmpty()) {
            owner.drop(returned, false);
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

        if (CobblemonHeldItems.isInInventory(owner, stack)) {
            return true;
        }

        var entity = pokemon.getEntity();
        return entity != null && !entity.level().getEntitiesOfClass(
                ItemEntity.class, entity.getBoundingBox().inflate(PICK_UP_RANGE), item -> !item.isRemoved() && item.getItem() == stack
        ).isEmpty();
    }

    /**
     * Checks if a stack is the object in a slot of the owner.
     *
     * @param owner the owner of the Pokémon, or {@code null}
     * @param stack the stack
     * @return {@code true} if the inventory holds the stack
     */
    private static boolean isInInventory(@Nullable ServerPlayer owner, ItemStack stack) {
        if (owner == null || stack.isEmpty()) {
            return false;
        }

        for (var slot = 0; slot < owner.getInventory().getContainerSize(); slot++) {
            if (owner.getInventory().getItem(slot) == stack) {
                return true;
            }
        }

        return false;
    }

    /**
     * The items before the listeners of a change ran. It does not hold the event, which is its weak key: Cobblemon stops an
     * event that another mod cancels, so {@link #end} does not remove it.
     *
     * @param stack the offered stack
     * @param hadItem {@code true} if the offered stack was not empty
     * @param inPlace {@code true} if the offered stack was in the inventory of the owner or in an item entity
     * @param owner the owner of the Pokémon, or {@code null} if there is none who can get items
     * @param held a copy of the held item
     */
    private record Offer(ItemStack stack, boolean hadItem, boolean inPlace, @Nullable ServerPlayer owner, ItemStack held) {

        /**
         * Checks that no listener moved the items that the change uses, and that the owner is still there. The change does
         * not use the offered stack if a listener of another mod gives the Pokémon another stack and turned off that
         * Cobblemon takes an item. That listener then decides what happens to the offered stack.
         *
         * @param event the Cobblemon event
         * @return {@code true} if the change can go on
         */
        private boolean isIntact(HeldItemEvent.Pre event) {
            var pokemon = event.getPokemon();
            if (!ItemStack.matches(pokemon.heldItem(), this.held) || (this.owner != null && !CobblemonHeldItems.isPresent(this.owner))) {
                return false;
            }

            if (event.getReceiving() != this.stack && !event.getDecrement()) {
                return true;
            }

            return this.hadItem != this.stack.isEmpty() && (!this.inPlace || CobblemonHeldItems.isInPlace(pokemon, this.owner, this.stack));
        }
    }

    /**
     * A change that goes on. A listener of another mod can still cancel it, and then nothing removes the entry until the
     * next change. So the references are weak: the event and the level of the player hold the Pokémon, which is the weak
     * key. While the change runs, Cobblemon holds the event, and the caller holds the player.
     *
     * @param event the event before the change
     * @param owner the owner of the Pokémon at the start, or an empty reference if there was none who can get items
     */
    private record Applied(WeakReference<HeldItemEvent.Pre> event, WeakReference<@Nullable ServerPlayer> owner) {}

    /**
     * The result of {@link #swap}.
     *
     * @param returned the stack that Cobblemon gives back, which the caller ignores for a refused change
     * @param refused {@code true} if a listener canceled the change, so that all items are where they were
     */
    public record Swap(ItemStack returned, boolean refused) {}

    /**
     * A running call of {@link #swap}.
     */
    private static final class Call {

        private final Pokemon pokemon;
        private final ItemStack stack;
        private final @Nullable ServerPlayer owner;
        private final @Nullable PokemonEntity entity;
        private HeldItemEvent.@Nullable Pre event;
        private @Nullable ItemStack used;

        /**
         * Creates the call before the event exists.
         *
         * @param pokemon the Pokémon
         * @param stack the offered stack
         * @param owner the owner of the Pokémon if the stack is in their inventory, or {@code null}
         * @param entity the entity of the Pokémon, or {@code null}
         */
        private Call(Pokemon pokemon, ItemStack stack, @Nullable ServerPlayer owner, @Nullable PokemonEntity entity) {
            this.pokemon = pokemon;
            this.stack = stack;
            this.owner = owner;
            this.entity = entity;
        }
    }
}

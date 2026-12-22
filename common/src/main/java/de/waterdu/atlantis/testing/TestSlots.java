package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The slots of a party or a PC of the Pokémon mod of the tests. Each method locks the slots.
 */
final class TestSlots {

    private final @Nullable UPokemon<?>[] slots;

    /**
     * Creates empty slots.
     *
     * @param size the number of slots
     */
    TestSlots(int size) {
        this.slots = new UPokemon<?>[size];
    }

    /**
     * @return the number of slots
     */
    int size() {
        return this.slots.length;
    }

    /**
     * Gets the Pokémon in a slot.
     *
     * @param slot the slot
     * @return the Pokémon, or {@code null} if the slot is empty
     * @throws IndexOutOfBoundsException if the slot does not exist
     */
    synchronized @Nullable UPokemon<?> get(int slot) {
        return this.slots[Objects.checkIndex(slot, this.slots.length)];
    }

    /**
     * Puts a Pokémon in a slot. If another slot holds this object, that slot is emptied, as on a Pokémon mod.
     *
     * @param slot the slot
     * @param pokemon the Pokémon, or {@code null} to empty the slot
     * @return the Pokémon that was in the slot, or {@code null}
     * @throws IndexOutOfBoundsException if the slot does not exist
     */
    synchronized @Nullable UPokemon<?> set(int slot, @Nullable UPokemon<?> pokemon) {
        var index = Objects.checkIndex(slot, this.slots.length);
        var previous = this.slots[index];
        for (var i = 0; pokemon != null && i < this.slots.length; i++) {
            if (this.slots[i] == pokemon) {
                this.slots[i] = null;
            }
        }

        this.slots[index] = pokemon;
        return previous;
    }

    /**
     * Swaps the Pokémon of two slots.
     *
     * @param first the first slot
     * @param second the second slot
     * @throws IndexOutOfBoundsException if a slot does not exist
     */
    synchronized void swap(int first, int second) {
        var pokemon = this.set(first, this.get(second));
        this.set(second, pokemon);
    }

    /**
     * Puts the Pokémon in the first empty slot.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if a slot was empty
     */
    synchronized boolean add(UPokemon<?> pokemon) {
        for (var i = 0; i < this.slots.length; i++) {
            if (this.slots[i] == null) {
                this.slots[i] = pokemon;
                return true;
            }
        }
        return false;
    }

    /**
     * Empties the slot of the Pokémon.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if a slot held it
     */
    synchronized boolean remove(UPokemon<?> pokemon) {
        for (var i = 0; i < this.slots.length; i++) {
            if (TestSlots.same(this.slots[i], pokemon)) {
                this.slots[i] = null;
                return true;
            }
        }
        return false;
    }

    /**
     * Finds a Pokémon by its UUID.
     *
     * @param uuid the UUID of the Pokémon
     * @return the Pokémon, or {@code null} if no slot holds it
     */
    synchronized @Nullable UPokemon<?> find(UUID uuid) {
        for (var pokemon : this.slots) {
            if (pokemon != null && uuid.equals(pokemon.uuid())) {
                return pokemon;
            }
        }
        return null;
    }

    /**
     * @return the Pokémon of the slots, in the order of the slots, without the empty slots
     */
    synchronized List<UPokemon<?>> all() {
        var all = new ArrayList<UPokemon<?>>();
        for (var pokemon : this.slots) {
            if (pokemon != null) {
                all.add(pokemon);
            }
        }
        return all;
    }

    /**
     * @return {@code true} if a slot is empty
     */
    synchronized boolean hasSpace() {
        for (var pokemon : this.slots) {
            if (pokemon == null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Empties every slot, then puts the Pokémon in the first slots, in order.
     *
     * @param pokemon the Pokémon
     * @throws IllegalArgumentException if there are more Pokémon than slots
     */
    synchronized void fill(UPokemon<?>... pokemon) {
        if (pokemon.length > this.slots.length) {
            throw new IllegalArgumentException(pokemon.length + " Pokémon do not fit in " + this.slots.length + " slots");
        }

        Arrays.fill(this.slots, null);
        System.arraycopy(pokemon, 0, this.slots, 0, pokemon.length);
    }

    /**
     * Checks if two Pokémon are the same: the same object, or the same UUID.
     *
     * @param slot the Pokémon in a slot, or {@code null}
     * @param pokemon the other Pokémon
     * @return {@code true} if they are the same
     */
    private static boolean same(@Nullable UPokemon<?> slot, UPokemon<?> pokemon) {
        if (slot == null) {
            return false;
        }
        return slot == pokemon || slot.uuid() != null && slot.uuid().equals(pokemon.uuid());
    }
}

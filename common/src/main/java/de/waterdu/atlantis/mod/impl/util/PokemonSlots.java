package de.waterdu.atlantis.mod.impl.util;

import de.waterdu.atlantis.AtlantisLogger;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

/**
 * Changes the slots of a Pokémon storage whose mod does not take care of the Pokémon that leaves a slot.
 * <p>
 * The rule: a Pokémon points to a storage only while that storage holds it. The storage gives the owner, so a Pokémon that
 * leaves loses both at once, after its entity is recalled. There are two exceptions, in which the old owner stays:
 * <ul>
 *     <li>An evolution ran. It is ended, but its current step can be the code that called the change, and it still needs
 *     the owner. The owner goes in the next tick.</li>
 *     <li>The recall failed. The entity would be a wild copy that players can catch, so the owner stays for good.</li>
 * </ul>
 *
 * @param <P> the type of the Pokémon of the mod
 * @param <S> the type of the position of a slot
 */
@ApiStatus.Internal
public abstract class PokemonSlots<P, S> {

    /**
     * Gets the positions of all slots.
     *
     * @return the positions
     */
    protected abstract Iterable<S> positions();

    /**
     * Gets the Pokémon in a slot.
     *
     * @param position the position of the slot
     * @return the Pokémon, or {@code null} if the slot is empty or does not exist
     */
    protected abstract @Nullable P get(S position);

    /**
     * Writes a slot and sets the owner of the new Pokémon, without any care for the Pokémon that was in the slot.
     *
     * @param position the position of the slot
     * @param pokemon the Pokémon, or {@code null} to empty the slot
     */
    protected abstract void put(S position, @Nullable P pokemon);

    /**
     * Checks if two objects are the same Pokémon by their UUID.
     *
     * @param first the first Pokémon
     * @param second the second Pokémon
     * @return {@code true} if the UUIDs are equal
     */
    protected abstract boolean isSame(P first, P second);

    /**
     * Checks if this thread can use entities.
     *
     * @return {@code true} on the server thread, or if no server runs
     */
    protected abstract boolean isServerThread();

    /**
     * Runs a task on the server thread, after the code that runs there now.
     *
     * @param task the task
     */
    protected abstract void nextTick(Runnable task);

    /**
     * Removes the entity of a Pokémon from the world, if there is one. Runs on the server thread.
     *
     * @param pokemon the Pokémon
     */
    protected abstract void recall(P pokemon);

    /**
     * Checks if a Pokémon has an entity in the world. Runs on the server thread.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if there is an entity
     */
    protected abstract boolean hasEntity(P pokemon);

    /**
     * Stops each evolution of a Pokémon that uses its owner. Runs on the server thread, while the Pokémon has its owner.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if there was one
     */
    protected abstract boolean endEvolution(P pokemon);

    /**
     * Checks if the storage that a Pokémon belongs to still holds it.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if that storage holds the Pokémon
     */
    protected abstract boolean isStored(P pokemon);

    /**
     * Takes the storage, and with it the owner, from a Pokémon.
     *
     * @param pokemon the Pokémon
     */
    protected abstract void clearOwner(P pokemon);

    /**
     * Checks if a slot holds this Pokémon object.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if a slot holds it
     */
    public final boolean holds(P pokemon) {
        return this.findObject(pokemon) != null;
    }

    /**
     * Puts a Pokémon in a slot. If another slot of this storage holds it, that slot is emptied. Nothing changes if the
     * slot holds this Pokémon already.
     *
     * @param position the position of the slot
     * @param pokemon the Pokémon, or {@code null} to empty the slot
     * @return the Pokémon that was in the slot before, or {@code null}. On the server thread, it is recalled and
     *     loses its owner before this method returns, except as the class describes. On another thread, both happen on
     *     the server thread later.
     */
    public final @Nullable P set(S position, @Nullable P pokemon) {
        var old = this.get(position);
        if (old == pokemon) {
            return old;
        }

        var source = pokemon == null ? null : this.findObject(pokemon);
        var serverThread = this.isServerThread();
        var exit = old != null && serverThread ? this.withdraw(old) : null;

        this.put(position, pokemon);
        if (source != null) {
            this.put(source, null);
        }

        if (exit != null) {
            this.release(old, exit);
        } else if (old != null) {
            this.nextTick(() -> this.release(old, this.withdraw(old)));
        }

        return old;
    }

    /**
     * Takes the entity of a Pokémon out of the world and ends its evolution.
     *
     * @param pokemon the Pokémon, which has its owner
     * @return when the Pokémon can lose its owner
     */
    private Exit withdraw(P pokemon) {
        this.recall(pokemon);
        var evolved = this.endEvolution(pokemon);
        if (this.hasEntity(pokemon)) {
            return Exit.NEVER;
        }
        return evolved ? Exit.NEXT_TICK : Exit.NOW;
    }

    /**
     * Takes the owner from a Pokémon that left a slot, unless a storage holds it again.
     *
     * @param pokemon the Pokémon
     * @param exit when the Pokémon can lose its owner
     */
    private void release(P pokemon, Exit exit) {
        switch (exit) {
            case NOW -> {
                if (!this.holds(pokemon) && !this.isStored(pokemon)) {
                    this.clearOwner(pokemon);
                }
            }
            case NEXT_TICK -> this.nextTick(() -> this.release(pokemon, Exit.NOW));
            case NEVER -> AtlantisLogger.warn("The entity of {} is still in the world after the recall, so the Pokémon keeps its owner", pokemon);
        }
    }

    /**
     * Removes a Pokémon from its slot. Without a slot that holds this object, the slot of a Pokémon with the same UUID
     * is emptied.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if a slot held the Pokémon
     */
    public final boolean remove(P pokemon) {
        var position = this.findObject(pokemon);
        if (position == null) {
            position = this.findSame(pokemon);
        }

        if (position == null) {
            return false;
        }

        this.set(position, null);
        return true;
    }

    /**
     * Finds the slot that holds this Pokémon object.
     *
     * @param pokemon the Pokémon
     * @return the position, or {@code null} if no slot holds it
     */
    private @Nullable S findObject(P pokemon) {
        for (var position : this.positions()) {
            if (this.get(position) == pokemon) {
                return position;
            }
        }
        return null;
    }

    /**
     * Finds the slot that holds a Pokémon with the same UUID.
     *
     * @param pokemon the Pokémon
     * @return the position, or {@code null} if no slot holds one
     */
    private @Nullable S findSame(P pokemon) {
        for (var position : this.positions()) {
            var stored = this.get(position);
            if (stored != null && this.isSame(stored, pokemon)) {
                return position;
            }
        }
        return null;
    }

    /**
     * Lists when a Pokémon that leaves a slot can lose its owner.
     */
    private enum Exit {

        NOW,
        NEXT_TICK,
        NEVER,
    }
}

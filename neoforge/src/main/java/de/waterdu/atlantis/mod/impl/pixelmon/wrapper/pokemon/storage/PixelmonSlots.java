package de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.storage;

import com.pixelmonmod.pixelmon.api.events.PokemonRetrievedEvent;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.api.storage.PartyStorage;
import com.pixelmonmod.pixelmon.api.storage.PokemonStorage;
import com.pixelmonmod.pixelmon.api.storage.StoragePosition;
import com.pixelmonmod.pixelmon.battles.BattleRegistry;
import com.pixelmonmod.pixelmon.battles.controller.participants.PixelmonWrapper;
import com.pixelmonmod.pixelmon.entities.pixelmon.helpers.EvolutionQuery;
import com.pixelmonmod.pixelmon.entities.pixelmon.helpers.EvolutionQueryList;
import de.waterdu.atlantis.mod.impl.util.PokemonSlots;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.server.TickTask;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * Changes the slots of a Pixelmon party or PC. Pixelmon leaves the entity and the owner of a Pokémon as they are when it
 * leaves a slot.
 */
public final class PixelmonSlots extends PokemonSlots<Pokemon, StoragePosition> {

    private final PokemonStorage storage;

    /**
     * Creates the slots of a storage.
     *
     * @param storage the Pixelmon storage
     */
    PixelmonSlots(PokemonStorage storage) {
        this.storage = storage;
    }

    /**
     * @return the positions of all slots in the storage
     */
    @Override
    protected Iterable<StoragePosition> positions() {
        return List.of(this.storage.getAllPositions());
    }

    /**
     * Gets the Pokémon in a slot.
     *
     * @param position the position of the slot
     * @return the Pokémon, or {@code null} if the slot is empty or does not exist
     */
    @Override
    protected @Nullable Pokemon get(StoragePosition position) {
        return this.storage.get(position);
    }

    /**
     * Writes a slot. Pixelmon sets the storage of the new Pokémon.
     *
     * @param position the position of the slot
     * @param pokemon the Pokémon, or {@code null} to empty the slot
     */
    @Override
    protected void put(StoragePosition position, @Nullable Pokemon pokemon) {
        this.storage.set(position, pokemon);
    }

    /**
     * Compares the UUIDs of two Pokémon.
     *
     * @param first the first Pokémon
     * @param second the second Pokémon
     * @return {@code true} if the UUIDs are equal
     */
    @Override
    protected boolean isSame(Pokemon first, Pokemon second) {
        return first.getUUID().equals(second.getUUID());
    }

    /**
     * @return {@code true} on the server thread, or if no server runs
     */
    @Override
    protected boolean isServerThread() {
        var server = ServerUtils.server();
        return server == null || server.isSameThread();
    }

    /**
     * Queues a task for the server thread. It never runs at once, because Pixelmon code that still needs the owner, such
     * as a step of an evolution, can be what runs now. With tick {@code 0}, the task itself does not wait when the server
     * lags, but tasks of other mods that are in front of it in the queue can hold it back for a few ticks. Nothing depends
     * on the exact tick.
     *
     * @param task the task
     */
    @Override
    protected void nextTick(Runnable task) {
        var server = ServerUtils.server();
        if (server == null) {
            task.run();
        } else {
            server.tell(new TickTask(0, task));
        }
    }

    /**
     * Retrieves the entity of the Pokémon, and the entity of its copy in a battle, with the
     * {@link PokemonRetrievedEvent.Constants#FORCED} cause. The battle goes on without the entity.
     *
     * @param pokemon the Pokémon
     */
    @Override
    protected void recall(Pokemon pokemon) {
        var entity = pokemon.getEntity();
        if (entity != null) {
            entity.retrieve(PokemonRetrievedEvent.Constants.FORCED);
        }

        var fighter = PixelmonSlots.fighter(pokemon);
        var fighterEntity = fighter == null ? null : fighter.getEntity();
        if (fighterEntity != null) {
            fighterEntity.retrieve(PokemonRetrievedEvent.Constants.FORCED);
        }
    }

    /**
     * Checks if this Pokémon object has an entity, also one that is dying. An entity of another object with the same
     * UUID does not count, because it has its own owner.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if there is an entity
     */
    @Override
    protected boolean hasEntity(Pokemon pokemon) {
        var entity = pokemon.getEntity();
        return entity != null && entity.getPokemon() == pokemon;
    }

    /**
     * Stops the evolution queries of the Pokémon. A running query uses the storage and the owner of the Pokémon without
     * a check on each server tick. Unlike a decline, an abort also gives the player their air supply back.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if there was a query
     */
    @Override
    protected boolean endEvolution(Pokemon pokemon) {
        var queries = PixelmonSlots.evolutions(pokemon);
        for (var query : queries) {
            query.abort();
            EvolutionQueryList.queryList.remove(query);
        }
        return !queries.isEmpty();
    }

    /**
     * Finds the evolution queries for the UUID of a Pokémon. The query of a Mega Evolution in a battle works on the copy
     * in the battle, and the battle waits for its end, so it is left out.
     *
     * @param pokemon the Pokémon
     * @return a new list of the queries
     */
    private static List<EvolutionQuery> evolutions(Pokemon pokemon) {
        var fighter = PixelmonSlots.fighter(pokemon);
        synchronized (EvolutionQueryList.queryList) {
            return EvolutionQueryList.queryList.stream()
                    .filter(query -> query.pokemonUUID.equals(pokemon.getUUID()) && (fighter == null || fighter.evolution != query))
                    .toList();
        }
    }

    /**
     * Finds the copy of a Pokémon that fights in the battle of its owner.
     *
     * @param pokemon the Pokémon
     * @return the copy, or {@code null} if there is none
     */
    private static @Nullable PixelmonWrapper fighter(Pokemon pokemon) {
        var battle = BattleRegistry.getBattle(pokemon.getOwnerPlayer());
        if (battle == null || battle.battleEnded()) {
            return null;
        }

        for (var participant : battle.participants()) {
            if (participant.allPokemon == null) {
                continue;
            }

            for (var fighter : participant.allPokemon) {
                if (fighter != null && fighter.getOriginalPokemon() == pokemon) {
                    return fighter;
                }
            }
        }
        return null;
    }

    /**
     * See {@link #isHeld(Pokemon)}.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if the storage of the Pokémon holds it
     */
    @Override
    protected boolean isStored(Pokemon pokemon) {
        return PixelmonSlots.isHeld(pokemon);
    }

    /**
     * Checks if the storage that the Pokémon points to still holds it. For a party in temporary mode, this includes the
     * original party.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if that storage holds the Pokémon
     */
    public static boolean isHeld(Pokemon pokemon) {
        var owner = pokemon.getStorage();
        var position = pokemon.getPosition();
        if (owner == null || position == null) {
            return false;
        }

        if (owner.get(position) == pokemon) {
            return true;
        }
        return owner instanceof PartyStorage party && Arrays.stream(party.getOriginalParty()).anyMatch(other -> other == pokemon);
    }

    /**
     * Clears the storage of the Pokémon, from which Pixelmon gets the owner, and tells the clients if it was spawned again
     * after the recall.
     *
     * @param pokemon the Pokémon
     */
    @Override
    protected void clearOwner(Pokemon pokemon) {
        pokemon.setStorage(null, null);
        if (this.hasEntity(pokemon)) {
            pokemon.getEntity().setOwnerUUID(null);
        }
    }
}

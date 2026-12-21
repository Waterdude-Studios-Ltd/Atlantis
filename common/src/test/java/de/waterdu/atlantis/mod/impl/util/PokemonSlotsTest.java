package de.waterdu.atlantis.mod.impl.util;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link PokemonSlots} never leaves an entity without an owner, or a second copy of a Pokémon.
 */
class PokemonSlotsTest {

    /**
     * Checks that a removed Pokémon is recalled before its slot is emptied, and loses its owner last.
     */
    @Test
    void removeRecallsThenEmptiesThenClearsTheOwner() {
        var party = new Party();
        var pokemon = party.with(0, new Mon("a").sentOut());

        assertThat(party.remove(pokemon)).isTrue();

        assertThat(party.log).containsExactly("recall a", "put 0 null", "clear a");
        assertThat(party.tasks).isEmpty();
        assertThat(pokemon.owner).isNull();
        assertThat(pokemon.entity).isFalse();
        assertThat(party.remove(pokemon)).isFalse();
    }

    /**
     * Checks that a replaced Pokémon is recalled and loses its owner, and that the new one gets it.
     */
    @Test
    void setRecallsTheReplacedPokemon() {
        var party = new Party();
        var old = party.with(0, new Mon("a").sentOut());
        var next = new Mon("b");

        assertThat(party.set(0, next)).isSameAs(old);

        assertThat(old.entity).isFalse();
        assertThat(old.owner).isNull();
        assertThat(next.owner).isSameAs(party);
    }

    /**
     * Checks that a set of the same Pokémon object changes nothing, so that its entity stays.
     */
    @Test
    void setOfTheSamePokemonChangesNothing() {
        var party = new Party();
        var pokemon = party.with(0, new Mon("a").sentOut());

        assertThat(party.set(0, pokemon)).isSameAs(pokemon);

        assertThat(party.log).isEmpty();
        assertThat(pokemon.entity).isTrue();
        assertThat(pokemon.owner).isSameAs(party);
    }

    /**
     * Checks that a Pokémon whose entity stays keeps its owner, because a wild entity could be caught.
     */
    @Test
    void anEntityThatStaysKeepsItsOwner() {
        var party = new Party();
        var pokemon = party.with(0, new Mon("a").sentOut());
        pokemon.stuck = true;

        assertThat(party.remove(pokemon)).isTrue();
        party.runTasks();

        assertThat(party.slots[0]).isNull();
        assertThat(pokemon.entity).isTrue();
        assertThat(pokemon.owner).isSameAs(party);
    }

    /**
     * Checks that a call from another thread empties the slot at once, and leaves the entity and the owner to the
     * server thread.
     */
    @Test
    void anotherThreadLeavesTheEntityAndTheOwnerToTheServerThread() {
        var party = new Party();
        party.serverThread = false;
        var pokemon = party.with(0, new Mon("a").sentOut());

        assertThat(party.remove(pokemon)).isTrue();

        assertThat(party.slots[0]).isNull();
        assertThat(pokemon.entity).isTrue();
        assertThat(pokemon.owner).isSameAs(party);

        party.runTasks();
        assertThat(pokemon.entity).isFalse();
        assertThat(pokemon.owner).isNull();
    }

    /**
     * Checks that a Pokémon that another thread removed and stored again before the server thread ran keeps its owner.
     */
    @Test
    void aPokemonThatIsStoredAgainKeepsItsOwner() {
        var party = new Party();
        party.serverThread = false;
        var pokemon = party.with(0, new Mon("a").sentOut());

        party.remove(pokemon);
        party.set(3, pokemon);
        party.runTasks();

        assertThat(pokemon.entity).isFalse();
        assertThat(pokemon.owner).isSameAs(party);
        assertThat(party.count(pokemon)).isEqualTo(1);
    }

    /**
     * Checks that a Pokémon that was put in another storage first keeps the owner of that storage.
     */
    @Test
    void aPokemonThatMovedToAnotherStorageKeepsThatOwner() {
        var party = new Party();
        var pc = new Party();
        var pokemon = party.with(0, new Mon("a").sentOut());
        pc.set(5, pokemon);

        assertThat(party.remove(pokemon)).isTrue();
        party.runTasks();

        assertThat(pokemon.entity).isFalse();
        assertThat(pokemon.owner).isSameAs(pc);
        assertThat(pc.count(pokemon)).isEqualTo(1);
    }

    /**
     * Checks that a Pokémon of another slot moves, so that the storage never holds it twice.
     */
    @Test
    void setMovesAPokemonOfTheSameStorage() {
        var party = new Party();
        var a = party.with(0, new Mon("a"));
        var b = party.with(1, new Mon("b"));

        party.set(0, b);
        assertThat(party.slots).startsWith(b, null);
        party.set(1, a);
        party.runTasks();

        assertThat(party.slots).startsWith(b, a);
        assertThat(a.owner).isSameAs(party);
        assertThat(b.owner).isSameAs(party);
    }

    /**
     * Checks that a remove with a copy of a stored Pokémon takes out the stored one, and that a replacement with the same
     * UUID recalls the old entity before the new Pokémon is stored.
     */
    @Test
    void copiesWithTheSameUuidTakeOutTheStoredPokemon() {
        var party = new Party();
        var stored = party.with(2, new Mon("a").sentOut());

        party.set(2, new Mon("a"));
        party.runTasks();
        assertThat(party.log).containsExactly("recall a", "put 2 a", "clear a");
        assertThat(stored.owner).isNull();

        assertThat(party.remove(new Mon("a"))).isTrue();
        assertThat(party.slots[2]).isNull();
        assertThat(party.remove(new Mon("a"))).isFalse();
    }

    /**
     * Checks that a removal ends a running evolution while the Pokémon still has its owner, also without an entity, and
     * that the owner stays until the code that runs now is done. The evolution can be that code.
     */
    @Test
    void removeEndsTheEvolutionBeforeTheOwnerIsCleared() {
        for (var sentOut : List.of(true, false)) {
            var party = new Party();
            var pokemon = party.with(0, new Mon("a").evolving());
            pokemon.entity = sentOut;

            assertThat(party.remove(pokemon)).isTrue();

            assertThat(party.log).containsExactly("recall a", "end a", "put 0 null");
            pokemon.finishEvolutionStep();
            party.runTick();
            assertThat(pokemon.owner).isNull();
        }
    }

    /**
     * Checks that a Pokémon that moves to another slot of its storage keeps its evolution, its entity and its owner.
     */
    @Test
    void aMoveBetweenSlotsKeepsTheEvolution() {
        var party = new Party();
        var pokemon = party.with(0, new Mon("a").sentOut().evolving());

        party.set(4, pokemon);
        party.runTasks();

        assertThat(party.log).containsExactly("put 4 a", "put 0 null");
        assertThat(pokemon.evolving).isTrue();
        assertThat(pokemon.entity).isTrue();
        pokemon.finishEvolutionStep();
    }

    /**
     * Checks that a Pokémon that moved to another storage loses its evolution, which belongs to the old owner.
     */
    @Test
    void aMoveToAnotherStorageEndsTheEvolution() {
        for (var serverThread : List.of(true, false)) {
            var party = new Party();
            party.serverThread = serverThread;
            var pc = new Party();
            var pokemon = party.with(0, new Mon("a").evolving());
            pc.set(5, pokemon);

            party.remove(pokemon);
            party.runTasks();

            assertThat(pokemon.evolving).isFalse();
            assertThat(pokemon.owner).isSameAs(pc);
        }
    }

    /**
     * Checks that a Pokémon that is spawned right after its removal is a wild Pokémon, and that the entity stays. If the
     * removal ended an evolution, it is wild one tick later.
     */
    @Test
    void aPokemonThatIsSpawnedAfterItsRemovalIsWild() {
        for (var evolving : List.of(false, true)) {
            var party = new Party();
            var pokemon = party.with(0, new Mon("a").sentOut());
            pokemon.evolving = evolving;

            party.remove(pokemon);
            assertThat(pokemon.owner == null).isEqualTo(!evolving);
            pokemon.sentOut();
            party.runTasks();

            assertThat(pokemon.entity).isTrue();
            assertThat(pokemon.owner).isNull();
        }
    }

    /**
     * Checks that no storage holds a Pokémon that a listener removed or replaced with a copy that has the same UUID.
     * Pixelmon posts its events in the middle of its own work, for example before it starts an evolution, and the start
     * is refused for a Pokémon that no storage holds.
     */
    @Test
    void aPokemonThatLeftIsNotStored() {
        for (var copy : new Mon[]{null, new Mon("a")}) {
            var party = new Party();
            var pokemon = party.with(0, new Mon("a").sentOut());
            assertThat(party.isStored(pokemon)).isTrue();

            party.set(0, copy);

            assertThat(party.isStored(pokemon)).isFalse();
            assertThat(pokemon.owner).isNull();
            assertThat(copy == null || party.isStored(copy)).isTrue();
        }
    }

    /**
     * Checks that the end of an evolution never takes the owner of a copy with the same UUID that took the slot.
     */
    @Test
    void aCopyThatTakesTheSlotKeepsItsOwner() {
        var party = new Party();
        var old = party.with(0, new Mon("a").evolving());
        var copy = new Mon("a");

        party.set(0, copy);
        copy.evolving().sentOut();
        old.finishEvolutionStep();
        party.runTasks();

        assertThat(old.owner).isNull();
        assertThat(copy.owner).isSameAs(party);
        assertThat(copy.evolving).isTrue();
        assertThat(copy.entity).isTrue();
    }

    /**
     * Holds the state of a Pokémon that a storage changes.
     */
    private static final class Mon {

        private final String id;
        private @Nullable Party owner;
        private int slot;
        private boolean entity;
        private boolean stuck;
        private boolean evolving;

        /**
         * Creates a Pokémon without an owner and without an entity.
         *
         * @param id the identity, as a UUID is
         */
        private Mon(String id) {
            this.id = id;
        }

        /**
         * Gives the Pokémon an entity.
         *
         * @return this Pokémon
         */
        private Mon sentOut() {
            this.entity = true;
            return this;
        }

        /**
         * Starts an evolution of the Pokémon.
         *
         * @return this Pokémon
         */
        private Mon evolving() {
            this.evolving = true;
            return this;
        }

        /**
         * Does what a step of an evolution does on Pixelmon: it uses the owner without a check.
         */
        private void finishEvolutionStep() {
            assertThat(this.owner).as("owner during an evolution").isNotNull();
        }
    }

    /**
     * Is a storage with six slots that logs each step.
     */
    private static final class Party extends PokemonSlots<Mon, Integer> {

        private final Mon[] slots = new Mon[6];
        private final List<String> log = new ArrayList<>();
        private final Queue<Runnable> tasks = new ArrayDeque<>();
        private boolean serverThread = true;

        /**
         * Puts a Pokémon in a slot without a log entry.
         *
         * @param slot the slot
         * @param pokemon the Pokémon
         * @return the Pokémon
         */
        private Mon with(int slot, Mon pokemon) {
            this.put(slot, pokemon);
            this.log.clear();
            return pokemon;
        }

        /**
         * Runs the tasks that wait for the server thread, on it.
         */
        private void runTasks() {
            this.serverThread = true;
            while (!this.tasks.isEmpty()) {
                this.tasks.remove().run();
            }
        }

        /**
         * Runs the tasks that wait now, but not the ones that they add.
         */
        private void runTick() {
            this.serverThread = true;
            for (var count = this.tasks.size(); count > 0; count--) {
                this.tasks.remove().run();
            }
        }

        /**
         * Counts the slots that hold a Pokémon.
         *
         * @param pokemon the Pokémon
         * @return the number of slots
         */
        private long count(Mon pokemon) {
            return List.of(IntStream.range(0, 6).filter(slot -> this.slots[slot] == pokemon).boxed().toArray()).size();
        }

        /**
         * @return the slots 0 to 5
         */
        @Override
        protected Iterable<Integer> positions() {
            return List.of(0, 1, 2, 3, 4, 5);
        }

        /**
         * @param position the slot
         * @return the Pokémon in the slot
         */
        @Override
        protected @Nullable Mon get(Integer position) {
            return this.slots[position];
        }

        /**
         * Writes the slot and the owner, as a storage of Pixelmon does.
         *
         * @param position the slot
         * @param pokemon the Pokémon
         */
        @Override
        protected void put(Integer position, @Nullable Mon pokemon) {
            this.log.add("put " + position + " " + (pokemon == null ? null : pokemon.id));
            this.slots[position] = pokemon;
            if (pokemon != null) {
                pokemon.owner = this;
                pokemon.slot = position;
            }
        }

        /**
         * @param first the first Pokémon
         * @param second the second Pokémon
         * @return {@code true} if the identities are equal
         */
        @Override
        protected boolean isSame(Mon first, Mon second) {
            return first.id.equals(second.id);
        }

        /**
         * @return {@code true} if the test runs as the server thread
         */
        @Override
        protected boolean isServerThread() {
            return this.serverThread;
        }

        /**
         * Keeps the task for {@link #runTasks()}.
         *
         * @param task the task
         */
        @Override
        protected void nextTick(Runnable task) {
            this.tasks.add(task);
        }

        /**
         * Removes the entity, unless it is stuck.
         *
         * @param pokemon the Pokémon
         */
        @Override
        protected void recall(Mon pokemon) {
            assertThat(this.serverThread).isTrue();
            this.log.add("recall " + pokemon.id);
            pokemon.entity = pokemon.stuck;
        }

        /**
         * @param pokemon the Pokémon
         * @return {@code true} if it has an entity
         */
        @Override
        protected boolean hasEntity(Mon pokemon) {
            return pokemon.entity;
        }

        /**
         * Ends the evolution. The Pokémon must have its owner.
         *
         * @param pokemon the Pokémon
         * @return {@code true} if it evolved
         */
        @Override
        protected boolean endEvolution(Mon pokemon) {
            assertThat(this.serverThread).isTrue();
            if (!pokemon.evolving) {
                return false;
            }

            assertThat(pokemon.owner).isNotNull();
            this.log.add("end " + pokemon.id);
            pokemon.evolving = false;
            return true;
        }

        /**
         * @param pokemon the Pokémon
         * @return {@code true} if the slot that the Pokémon points to holds it
         */
        @Override
        protected boolean isStored(Mon pokemon) {
            return pokemon.owner != null && pokemon.owner.slots[pokemon.slot] == pokemon;
        }

        /**
         * Takes the owner from the Pokémon.
         *
         * @param pokemon the Pokémon
         */
        @Override
        protected void clearOwner(Mon pokemon) {
            this.log.add("clear " + pokemon.id);
            pokemon.owner = null;
        }
    }
}

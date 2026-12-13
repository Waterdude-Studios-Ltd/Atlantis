package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.mod.object.ModObjectKey;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.mod.wrapper.pokemon.storage.UParty;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The party of a player in the Pokémon mod of the tests. It holds the Pokémon that the test gives, and changes as a
 * party of a Pokémon mod does: {@link #add(UPokemon)} puts a Pokémon in the PC when the party is full.
 */
final class TestParty extends UParty<TestSlots, UPokemon<?>> {

    private static final ModObjectKey TYPE = new ModObjectKey("atlantis_test_pokemon", "party");

    private final UUID owner;
    private final TestPC pc;

    /**
     * Creates an empty party.
     *
     * @param owner the UUID of the player
     * @param pc the PC of the player, which gets a Pokémon when the party is full
     */
    TestParty(UUID owner, TestPC pc) {
        super(TYPE, new TestSlots(UParty.SIZE));
        this.owner = owner;
        this.pc = pc;
    }

    @Override
    public UUID owner() {
        return this.owner;
    }

    @Override
    public List<UPokemon<?>> all() {
        return this.dereference().all();
    }

    @Override
    public boolean hasSpace() {
        return this.dereference().hasSpace();
    }

    /**
     * Puts the Pokémon in the first empty slot of the party, or in the PC if the party is full.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if the party or the PC had an empty slot
     */
    @Override
    public boolean add(UPokemon<?> pokemon) {
        return this.dereference().add(pokemon) || this.pc.add(pokemon);
    }

    @Override
    public boolean remove(UPokemon<?> pokemon) {
        return this.dereference().remove(pokemon);
    }

    @Override
    public @Nullable UPokemon<?> find(UUID uuid) {
        return this.dereference().find(uuid);
    }

    @Override
    public @Nullable UPokemon<?> get(int slot) {
        return this.dereference().get(slot);
    }

    @Override
    public @Nullable UPokemon<?> set(int slot, @Nullable UPokemon<?> pokemon) {
        return this.dereference().set(slot, pokemon);
    }

    @Override
    public void swap(int slot1, int slot2) {
        this.dereference().swap(slot1, slot2);
    }

    /**
     * Heals each Pokémon of the party with {@link UPokemon#heal()}.
     */
    @Override
    public void heal() {
        this.all().forEach(UPokemon::heal);
    }

    /**
     * Does nothing, because no Pokémon of a test is sent out.
     */
    @Override
    public void retrieveAll() {}

    /**
     * Empties the party, then puts the Pokémon in the first slots, in order.
     *
     * @param pokemon the Pokémon, at most {@link UParty#SIZE}
     * @throws IllegalArgumentException if there are more Pokémon than slots
     */
    void fill(UPokemon<?>... pokemon) {
        this.dereference().fill(pokemon);
    }
}

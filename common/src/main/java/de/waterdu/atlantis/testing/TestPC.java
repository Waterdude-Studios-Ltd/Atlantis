package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.mod.object.ModObjectKey;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.mod.wrapper.pokemon.storage.UPC;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The PC of a player in the Pokémon mod of the tests: {@link #BOXES} boxes of {@link #BOX_SIZE} slots, as in the
 * Pokémon mods. It holds the Pokémon that the test gives.
 */
final class TestPC extends UPC<TestSlots, UPokemon<?>> {

    /**
     * The number of boxes.
     */
    static final int BOXES = 30;

    /**
     * The number of slots of each box.
     */
    static final int BOX_SIZE = 30;

    private static final ModObjectKey TYPE = new ModObjectKey("atlantis_test_pokemon", "pc");

    private final UUID owner;

    /**
     * Creates an empty PC.
     *
     * @param owner the UUID of the player
     */
    TestPC(UUID owner) {
        super(TYPE, new TestSlots(BOXES * BOX_SIZE));
        this.owner = owner;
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

    @Override
    public boolean add(UPokemon<?> pokemon) {
        return this.dereference().add(pokemon);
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
    public @Nullable UPokemon<?> get(int box, int slot) {
        return this.dereference().get(TestPC.index(box, slot));
    }

    @Override
    public @Nullable UPokemon<?> set(@Nullable UPokemon<?> pokemon, int box, int slot) {
        return this.dereference().set(TestPC.index(box, slot), pokemon);
    }

    @Override
    public int boxCount() {
        return BOXES;
    }

    @Override
    public int boxSize() {
        return BOX_SIZE;
    }

    /**
     * Empties the PC, then puts the Pokémon in the first slots of the first box, and on in the next boxes, in order.
     *
     * @param pokemon the Pokémon
     * @throws IllegalArgumentException if there are more Pokémon than slots
     */
    void fill(UPokemon<?>... pokemon) {
        this.dereference().fill(pokemon);
    }

    /**
     * Gets the index of a slot of a box in the slots of the PC.
     *
     * @param box the box, from 0
     * @param slot the slot in the box, from 0
     * @return the index
     * @throws IndexOutOfBoundsException if the box or the slot does not exist
     */
    private static int index(int box, int slot) {
        return Objects.checkIndex(box, BOXES) * BOX_SIZE + Objects.checkIndex(slot, BOX_SIZE);
    }
}

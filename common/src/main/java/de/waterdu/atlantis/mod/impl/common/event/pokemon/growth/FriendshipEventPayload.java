package de.waterdu.atlantis.mod.impl.common.event.pokemon.growth;

import de.waterdu.atlantis.mod.impl.common.event.pokemon.PokemonEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Holds the data of {@link UEvent#POKEMON_FRIENDSHIP_CHANGE}, which fires when the friendship of a Pokémon changes.
 * It fires only for a Pokémon in a storage or in the world, not for one that is only made, read or copied. On both
 * mods, a copy that fights in place of a Pokémon also counts, in a battle with cloned teams. On Pixelmon, a change in a battle
 * fires it at the end of the turn or of the battle, but a faint fires it at once, and the end of the turn can fire it again with
 * the old value. The value that a capture sets fires nothing there: use {@link UEvent#POKEMON_CAPTURE_SUCCESS}.
 */
public class FriendshipEventPayload extends PokemonEventPayload {

    private final int oldFriendship;
    private final int newFriendship;

    /**
     * Creates the payload for a friendship change.
     *
     * @param source the event of the Pokémon mod that this payload wraps
     * @param player the owner of the Pokémon, or {@code null} if there is none
     * @param pokemon the Pokémon whose friendship changes
     * @param oldFriendship the friendship before the change
     * @param newFriendship the friendship after the change
     */
    public FriendshipEventPayload(Object source, @Nullable ServerPlayer player, UPokemon<?> pokemon, int oldFriendship, int newFriendship) {
        super(source, player, pokemon);
        this.oldFriendship = oldFriendship;
        this.newFriendship = newFriendship;
    }

    /**
     * @return {@link UEvent#POKEMON_FRIENDSHIP_CHANGE}
     */
    @Override
    public Key<?> type() {
        return UEvent.POKEMON_FRIENDSHIP_CHANGE;
    }

    /**
     * @return the friendship before the change
     */
    public int oldFriendship() {
        return this.oldFriendship;
    }

    /**
     * @return the friendship after the change
     */
    public int newFriendship() {
        return this.newFriendship;
    }
}

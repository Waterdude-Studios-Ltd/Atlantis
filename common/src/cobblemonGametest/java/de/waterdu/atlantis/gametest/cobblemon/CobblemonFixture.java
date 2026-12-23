package de.waterdu.atlantis.gametest.cobblemon;

import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.api.storage.party.PlayerPartyStore;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.CobblemonPokemon;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;

import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Players and Pokémon for the GameTests of the Cobblemon integration.
 */
final class CobblemonFixture {

    /**
     * Prevents instantiation.
     */
    private CobblemonFixture() {}

    /**
     * Logs in a survival player.
     *
     * @param helper the helper of the running test
     * @return the player
     */
    static ServerPlayer player(GameTestHelper helper) {
        var connection = GameTestPlayers.connection();
        GameTestConnections.acceptAllPayloads(connection);
        return GameTestPlayers.survival(helper, connection);
    }

    /**
     * Gets the party of a player.
     *
     * @param player the player
     * @return the party
     */
    static PlayerPartyStore party(ServerPlayer player) {
        return PlayerExtensionsKt.party(player);
    }

    /**
     * Creates a Pokémon that no store holds.
     *
     * @param properties the Cobblemon properties of the Pokémon
     * @return the Pokémon
     */
    static Pokemon pokemon(String properties) {
        return PokemonProperties.Companion.parse(properties).create(null);
    }

    /**
     * Creates a Pokémon and puts it in the first free slot of the party.
     *
     * @param player the player
     * @param properties the Cobblemon properties of the Pokémon
     * @return the Pokémon
     */
    static Pokemon give(ServerPlayer player, String properties) {
        var pokemon = CobblemonFixture.pokemon(properties);
        CobblemonFixture.party(player).add(pokemon);
        return pokemon;
    }

    /**
     * Wraps a Pokémon.
     *
     * @param pokemon the Pokémon
     * @return the wrapped Pokémon
     */
    static CobblemonPokemon wrap(Pokemon pokemon) {
        return new CobblemonPokemon(pokemon);
    }

    /**
     * Sends a Pokémon out inside the test structure.
     *
     * @param helper the helper of the running test
     * @param pokemon the Pokémon
     * @return the entity
     */
    static PokemonEntity sendOut(GameTestHelper helper, Pokemon pokemon) {
        var entity = pokemon.sendOut(helper.getLevel(), helper.absoluteVec(new Vec3(2, 2, 2)), null, sent -> kotlin.Unit.INSTANCE);
        if (entity == null) {
            throw new IllegalStateException("The Pokémon was not sent out");
        }
        return entity;
    }

    /**
     * Listens to an event for the rest of the run. Listeners cannot be removed, so the filter must match only the
     * payloads of the running test.
     *
     * @param key the key of the event
     * @param filter selects the payloads of the running test
     * @param handler the handler
     * @param <P> the type of the payload
     */
    static <P extends EventPayload> void listen(Key<UEvent<P>> key, Predicate<P> filter, Consumer<P> handler) {
        Mods.modLoader().event(key).listen(payload -> {
            if (filter.test(payload)) {
                handler.accept(payload);
            }

            return InteractionResult.PASS;
        });
    }
}

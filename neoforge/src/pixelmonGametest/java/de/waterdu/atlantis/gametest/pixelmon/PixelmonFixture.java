package de.waterdu.atlantis.gametest.pixelmon;

import com.pixelmonmod.api.pokemon.PokemonSpecificationProxy;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.api.storage.PlayerPartyStorage;
import com.pixelmonmod.pixelmon.api.storage.StorageProxy;
import com.pixelmonmod.pixelmon.comm.data.PixelmonPacket;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.pokemon.PixelmonPokemon;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.neoforged.neoforge.network.handling.ServerPayloadContext;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Players, Pokémon and packets for the GameTests of the Pixelmon integration.
 */
final class PixelmonFixture {

    /**
     * Prevents instantiation.
     */
    private PixelmonFixture() {}

    /**
     * Logs in a survival player whose connection accepts the packets of Pixelmon.
     *
     * @param helper the helper of the running test
     * @return the player
     */
    static ServerPlayer player(GameTestHelper helper) {
        var connection = GameTestPlayers.connection();
        NetworkRegistry.configureMockConnection(connection);
        return GameTestPlayers.survival(helper, connection);
    }

    /**
     * Gets the party of a player.
     *
     * @param player the player
     * @return the party
     */
    static PlayerPartyStorage party(ServerPlayer player) {
        return StorageProxy.getPartyNow(player);
    }

    /**
     * Creates a Pokémon that no storage holds.
     *
     * @param spec the parts of the Pixelmon spec
     * @return the Pokémon
     */
    static Pokemon pokemon(String... spec) {
        return PokemonSpecificationProxy.create(spec).get().create();
    }

    /**
     * Creates a Pokémon and puts it in the first free slot of the party.
     *
     * @param player the player
     * @param spec the parts of the Pixelmon spec
     * @return the Pokémon
     */
    static Pokemon give(ServerPlayer player, String... spec) {
        var pokemon = PixelmonFixture.pokemon(spec);
        PixelmonFixture.party(player).add(pokemon);
        return pokemon;
    }

    /**
     * Wraps a Pokémon.
     *
     * @param pokemon the Pokémon
     * @return the wrapped Pokémon
     */
    static PixelmonPokemon wrap(Pokemon pokemon) {
        return new PixelmonPokemon(pokemon);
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

    /**
     * Handles a packet as if the client of the player sent it.
     *
     * @param player the player
     * @param packet the packet
     */
    static void receive(ServerPlayer player, PixelmonPacket packet) {
        packet.handle(new ServerPayloadContext(player.connection, packet.type().id()));
    }

    /**
     * Drains the packets that the server sent to the player since the last call, and gives the Pixelmon packets of a type.
     *
     * @param player the player
     * @param type the class of the packets
     * @param <T> the type of the packets
     * @return the packets, in the order they were sent
     */
    static <T> List<T> sent(ServerPlayer player, Class<T> type) {
        return SentPackets.drain(player.connection).stream()
                .filter(ClientboundCustomPayloadPacket.class::isInstance)
                .map(packet -> ((ClientboundCustomPayloadPacket) packet).payload())
                .filter(type::isInstance)
                .map(type::cast)
                .toList();
    }
}

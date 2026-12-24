package de.waterdu.atlantis.mod.impl.cobblemon.event;

import com.cobblemon.mod.common.entity.pokeball.EmptyPokeBallEntity;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.entity.CobblemonPokemonEntity;
import de.waterdu.atlantis.mod.impl.cobblemon.wrapper.pokemon.pokemon.properties.CobblemonPokeBall;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.ownership.CaptureEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;

import java.util.ArrayList;
import java.util.List;

/**
 * Follows each Poké Ball that hit a Pokémon until the result of the capture is certain, and then fires
 * {@link UEvent#POKEMON_CAPTURE_FAIL} for a failure. Cobblemon 1.8.3 has no event for a Pokémon that breaks out. It posts
 * the calculated result before the ball shakes, when a later listener can still change it. The future of the ball
 * completes at the break out, but never for a ball that is removed first, for example because the Pokémon died.
 */
final class CobblemonCaptures {

    private static final List<Capture> CAPTURES = new ArrayList<>();

    private CobblemonCaptures() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Listens to the server tick, to find the balls that were removed.
     */
    static void register() {
        Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> {
            for (var capture : List.copyOf(CAPTURES)) {
                if (capture.ball.isRemoved()) {
                    CobblemonCaptures.end(capture, capture.ball.getCaptureFuture().getNow(false));
                }
            }

            return InteractionResult.PASS;
        });
    }

    /**
     * Starts to follow a ball that hit a Pokémon.
     *
     * @param source the event of the hit
     * @param player the player who threw the ball
     * @param ball the ball
     * @param pokemon the Pokémon
     */
    static void follow(Object source, ServerPlayer player, EmptyPokeBallEntity ball, PokemonEntity pokemon) {
        var capture = new Capture(source, player, ball, pokemon);
        CAPTURES.add(capture);
        ball.getCaptureFuture().thenAccept(caught -> CobblemonCaptures.end(capture, caught));
    }

    /**
     * Stops to follow a ball, and fires the event if the capture failed. A capture that another listener cancelled at the
     * hit never started, and a player who left cannot get an event.
     *
     * @param capture the capture
     * @param caught {@code true} if the player has the Pokémon
     */
    private static void end(Capture capture, boolean caught) {
        var started = capture.ball.getCaptureState() != EmptyPokeBallEntity.CaptureState.NOT;
        if (!CAPTURES.remove(capture) || caught || !started || capture.player.hasDisconnected()) {
            return;
        }

        var entity = new CobblemonPokemonEntity(capture.pokemon);
        Mods.modLoader().event(UEvent.POKEMON_CAPTURE_FAIL).emit(new CaptureEventPayload.Fail(
                capture.source, capture.player, entity.pokemon(), new CobblemonPokeBall(capture.ball.getPokeBall()), entity
        ));
    }

    /**
     * A capture whose result is not certain yet.
     *
     * @param source the Cobblemon event of the hit
     * @param player the player who threw the ball
     * @param ball the ball
     * @param pokemon the Pokémon
     */
    private record Capture(Object source, ServerPlayer player, EmptyPokeBallEntity ball, PokemonEntity pokemon) {}
}

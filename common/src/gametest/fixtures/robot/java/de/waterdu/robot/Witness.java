package de.waterdu.robot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import net.minecraft.world.InteractionResult;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Plays an addon that listens to events: it refuses held items if a scenario asks for it, and remembers what it was told.
 */
final class Witness {

    private static final List<String> TOLD = new CopyOnWriteArrayList<>();
    private static final List<PageClick> CLICKS = new CopyOnWriteArrayList<>();
    static boolean refusesHeldItems;

    private Witness() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Registers the listeners, and those for Pokémon only with a Pokémon mod. A page asks its listeners on a pool thread.
     */
    static void listen() {
        Mods.modLoader().event(UEvent.PRESS_PAGE).listen(payload -> {
            var click = payload.click();
            var kind = switch (click.style()) {
                case NORMAL -> "click";
                case SHIFT -> "shift-click";
                case DRAG -> "drag";
                case THROW -> "drop key";
                case UNKNOWN -> "number key";
            };
            CLICKS.add(new PageClick(kind, Names.of(payload.button().display(payload.player())), click.time()));
            return InteractionResult.PASS;
        });
        if (!Mods.isDelegatePresent(PokemonDelegate.class)) {
            return;
        }

        Mods.modLoader().event(UEvent.POKEMON_HELD_ITEM_PRE).listen(payload -> {
            if (!refusesHeldItems || payload.player() == null) {
                return InteractionResult.PASS;
            }

            payload.cancel();
            var name = payload.pokemon().species().name();
            var message = payload.item().isEmpty() ? name + " must keep its item!" : name + " may not hold " + Names.of(payload.item()) + "!";
            MessageUtils.send(message, payload.player());
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.POKEMON_EVOLVE_POST).listen(payload -> {
            if (payload.player() != null) {
                TOLD.add("evolved into " + payload.pokemon().species().name());
            }
            return InteractionResult.PASS;
        });
    }

    /**
     * Forgets everything, and allows held items again.
     */
    static void reset() {
        TOLD.clear();
        CLICKS.clear();
        refusesHeldItems = false;
    }

    /**
     * @return what the addon was told since the last reset, the oldest first
     */
    static JsonArray told() {
        var told = new JsonArray();
        TOLD.forEach(told::add);
        return told;
    }

    /**
     * @return the clicks that pages took since the last reset, the oldest first
     */
    static JsonArray clicks() {
        var clicks = new JsonArray();
        for (var click : CLICKS) {
            var entry = new JsonObject();
            entry.addProperty("kind", click.kind());
            entry.addProperty("button", click.button());
            entry.addProperty("millis", click.millis());
            clicks.add(entry);
        }
        return clicks;
    }

    /**
     * A click that a page took. A page drops a click that comes while the last one still runs, and tells nobody.
     *
     * @param kind how the player clicked, such as {@code shift-click}
     * @param button the name of the item of the button
     * @param millis the time at which the server got it
     */
    private record PageClick(String kind, String button, long millis) {}
}

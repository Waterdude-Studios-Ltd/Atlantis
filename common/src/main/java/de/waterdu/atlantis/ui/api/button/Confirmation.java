package de.waterdu.atlantis.ui.api.button;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToLongFunction;

/**
 * Holds the state of a button that needs two clicks, for each player: the first click arms it for a time, and a second
 * click in that time confirms it. A click that follows the click before it too soon confirms nothing, so a double or a
 * triple click cannot confirm.
 */
final class Confirmation {

    /**
     * The time that an armed button waits for the second click, in milliseconds.
     */
    static final long WINDOW = 3000;

    private final long window;
    private final Map<UUID, Armed> armed = new HashMap<>();

    /**
     * Creates the state of a button that is not armed.
     *
     * @param window the time that the button stays armed, in milliseconds
     */
    Confirmation(long window) {
        this.window = window;
    }

    /**
     * Handles a click of a player: arms the button, or confirms it if it is armed. A confirmation disarms the button.
     *
     * @param player the UUID of the player
     * @param now the time of the click, in milliseconds
     * @param pause the shortest time between the click before and a click that confirms, in milliseconds
     * @param doubled {@code true} for the second click of a double click, which neither arms nor confirms
     * @return what the click did
     */
    synchronized Result click(UUID player, long now, long pause, boolean doubled) {
        var state = this.armed.get(player);
        if (state == null || now >= state.until()) {
            if (doubled) {
                return Result.IGNORED;
            }

            this.armed.put(player, new Armed(now + this.window, now));
            return Result.ARMED;
        }

        if (doubled || now - state.lastClick() < pause) {
            this.armed.put(player, new Armed(state.until(), now));
            return Result.IGNORED;
        }

        this.armed.remove(player);
        return Result.CONFIRMED;
    }

    /**
     * Checks if the button waits for the second click of a player.
     *
     * @param player the UUID of the player
     * @param now the current time, in milliseconds
     * @return {@code true} if the button is armed
     */
    synchronized boolean isArmed(UUID player, long now) {
        var state = this.armed.get(player);
        return state != null && now < state.until();
    }

    /**
     * Disarms the button for each player whose time ran out.
     *
     * @param now gives the current time for a player, in milliseconds
     * @return the UUIDs of the players whose time ran out now
     */
    synchronized Set<UUID> expire(ToLongFunction<UUID> now) {
        var expired = new HashSet<UUID>();
        this.armed.forEach((player, state) -> {
            if (now.applyAsLong(player) >= state.until()) {
                expired.add(player);
            }
        });
        this.armed.keySet().removeAll(expired);
        return expired;
    }

    /**
     * What a click did.
     */
    enum Result {
        /**
         * The click armed the button.
         */
        ARMED,
        /**
         * The click confirmed the armed button.
         */
        CONFIRMED,
        /**
         * The click came too soon after the click before it, or it is a part of a double click.
         */
        IGNORED
    }

    /**
     * The state of a button that is armed for a player.
     *
     * @param until the time when the button is no longer armed, in milliseconds
     * @param lastClick the time of the last click of the player, in milliseconds
     */
    private record Armed(long until, long lastClick) {}
}

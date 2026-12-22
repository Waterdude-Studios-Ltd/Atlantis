package de.waterdu.atlantis.mod.impl.common.battle;

import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The number of Pokémon that a player must select for a battle, and the check of a selection that a client sends.
 *
 * @param minimum the smallest team, which is the number of Pokémon that the format has on the field
 * @param maximum the largest team
 */
@ApiStatus.Internal
public record TeamSelectionRules(int minimum, int maximum) {

    /**
     * The number of slots in a party.
     */
    public static final int SLOTS = 6;

    /**
     * Gets the rules for the format and the team size of a battle.
     *
     * @param settings the battle settings
     * @return the rules
     */
    public static TeamSelectionRules of(BattleSettings settings) {
        var minimum = switch (settings.format()) {
            case SINGLES -> 1;
            case DOUBLES -> 2;
            case TRIPLES -> 3;
        };
        return new TeamSelectionRules(minimum, Math.min(settings.teamSize(), SLOTS));
    }

    /**
     * Checks if a player can make a valid selection. A player who cannot would be stuck in a selection screen that has no
     * way to close.
     *
     * @param disabled the slots that the player cannot select
     * @return {@code true} if there are enough slots
     */
    public boolean allows(boolean[] disabled) {
        var usable = 0;
        for (var slot : disabled) {
            usable += slot ? 0 : 1;
        }

        return this.minimum <= this.maximum && usable >= this.minimum;
    }

    /**
     * Reads a selection. A client sends the place in the team for each slot of the party, or {@code -1} for a slot that is
     * not selected.
     *
     * @param places the place of each slot
     * @param disabled the slots that the player cannot select
     * @return the slots in the order of the team, or {@code null} if the selection is not valid
     */
    public @Nullable List<Integer> order(int[] places, boolean[] disabled) {
        var order = new Integer[SLOTS];
        var size = 0;
        for (var slot = 0; slot < places.length; slot++) {
            var place = places[slot];
            if (place < 0) {
                continue;
            }

            if (slot >= disabled.length || disabled[slot] || place >= SLOTS || order[place] != null) {
                return null;
            }

            order[place] = slot;
            size++;
        }

        if (size < this.minimum || size > this.maximum) {
            return null;
        }

        var slots = new ArrayList<Integer>();
        for (var place = 0; place < size; place++) {
            if (order[place] == null) {
                return null;
            }

            slots.add(order[place]);
        }

        return slots;
    }
}

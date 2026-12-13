package de.waterdu.atlantis.mod.impl.common.battle;

import com.google.common.collect.MapMaker;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * Remembers the copies that a battle uses for a side that keeps its experience
 * ({@code BattleSettings#keepsExperience}). Each copy is a key by identity, and the map holds it weakly, so a copy of a
 * battle that did not start goes away with the copy.
 */
@ApiStatus.Internal
public final class BattleCopies {

    private static final Map<Object, Copy> COPIES = new MapMaker().weakKeys().makeMap();

    private static boolean transferring = false;

    private BattleCopies() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Remembers a copy of a Pokémon.
     *
     * @param copy the Pokémon of the mod that the battle uses
     * @param original the real Pokémon
     * @param experience the total experience of the copy when it was made
     */
    public static void track(Object copy, UPokemon<?> original, int experience) {
        COPIES.put(copy, new Copy(original, experience));
    }

    /**
     * Forgets a copy and gives what was remembered about it.
     *
     * @param copy the Pokémon of the mod that the battle uses
     * @return the copy, or {@code null} if the copy is not known
     */
    public static @Nullable Copy take(Object copy) {
        return COPIES.remove(copy);
    }

    /**
     * Forgets every copy.
     */
    public static void clear() {
        COPIES.clear();
    }

    /**
     * Runs the action that gives the experience of a copy to its real Pokémon. While it runs,
     * {@link #isTransferring()} is {@code true}, so the event bridges do not fire
     * {@code UEvent#POKEMON_EXPERIENCE_GAIN} a second time for experience that its listeners already changed on the
     * copy.
     *
     * @param action the action that gives the experience
     */
    public static void transfer(Runnable action) {
        var before = transferring;
        transferring = true;
        try {
            action.run();
        } finally {
            transferring = before;
        }
    }

    /**
     * @return {@code true} while {@link #transfer(Runnable)} runs its action
     */
    public static boolean isTransferring() {
        return transferring;
    }

    /**
     * Holds the real Pokémon of a copy and the experience of the copy when it was made.
     *
     * @param original the real Pokémon
     * @param experience the total experience of the copy when it was made
     */
    public record Copy(UPokemon<?> original, int experience) {

        /**
         * Gets the experience that the copy earned.
         *
         * @param experience the total experience of the copy now
         * @return the experience earned, never less than {@code 0}
         */
        public int gained(int experience) {
            return Math.max(0, experience - this.experience);
        }
    }
}

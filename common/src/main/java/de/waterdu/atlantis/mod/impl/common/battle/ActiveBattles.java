package de.waterdu.atlantis.mod.impl.common.battle;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Holds the battles that run now, from {@code POKEMON_BATTLE_START_POST} to {@code POKEMON_BATTLE_END}. The event
 * bridges of the Pokémon mods fill it. Cobblemon has no public list of its battles, so Atlantis keeps its own.
 */
@ApiStatus.Internal
public final class ActiveBattles {

    private static final Map<String, UBattle<?>> BATTLES = new ConcurrentHashMap<>();

    private ActiveBattles() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Adds a battle that started.
     *
     * @param battle the battle
     */
    public static void started(UBattle<?> battle) {
        BATTLES.put(battle.id(), battle);
    }

    /**
     * Removes a battle that ended.
     *
     * @param battle the battle
     */
    public static void ended(UBattle<?> battle) {
        BATTLES.remove(battle.id());
    }

    /**
     * @return a new list of the battles that run now
     */
    public static List<UBattle<?>> all() {
        var battles = new ArrayList<UBattle<?>>();
        for (var battle : BATTLES.values()) {
            if (!battle.hasEnded()) {
                battles.add(battle);
            }
        }
        return battles;
    }

    /**
     * Ends each battle that runs now and matches the filter, with no winner. The end event of each battle fires before
     * this method returns. A battle that fails to end is logged, and the others still end.
     *
     * @param filter the test for the battles to end
     * @param reason the reason that the end events give
     * @return the number of battles that ended
     */
    public static int end(Predicate<? super UBattle<?>> filter, BattleEndReason reason) {
        var ended = 0;
        for (var battle : ActiveBattles.all()) {
            if (!filter.test(battle)) {
                continue;
            }

            try {
                battle.end(reason);
                ended++;
            } catch (RuntimeException e) {
                AtlantisLogger.error("Failed to end the battle {}: {}", battle.id(), e.toString());
            } finally {
                BATTLES.remove(battle.id());
            }
        }
        return ended;
    }

    /**
     * Forgets every battle.
     */
    public static void clear() {
        BATTLES.clear();
    }
}

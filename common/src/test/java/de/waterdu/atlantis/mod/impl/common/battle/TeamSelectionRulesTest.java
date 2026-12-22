package de.waterdu.atlantis.mod.impl.common.battle;

import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleSettings;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleFormat;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link TeamSelectionRules}.
 */
class TeamSelectionRulesTest {

    private static final boolean[] ALL = new boolean[6];

    /**
     * Checks that the format gives the minimum and the team size the maximum, at most a full party.
     */
    @Test
    void theSettingsGiveTheRules() {
        assertEquals(new TeamSelectionRules(1, 6), TeamSelectionRules.of(BattleSettings.defaults()));
        assertEquals(new TeamSelectionRules(2, 4), TeamSelectionRules.of(BattleSettings.builder().format(UBattleFormat.DOUBLES).teamSize(4).build()));
        assertEquals(new TeamSelectionRules(3, 6), TeamSelectionRules.of(BattleSettings.builder().format(UBattleFormat.TRIPLES).teamSize(20).build()));
    }

    /**
     * Checks that a selection opens only if the player can confirm one.
     */
    @Test
    void aPlayerNeedsEnoughSlots() {
        var rules = new TeamSelectionRules(2, 3);
        assertTrue(rules.allows(ALL));
        assertTrue(rules.allows(new boolean[]{true, false, true, false, true, true}));
        assertFalse(rules.allows(new boolean[]{true, false, true, true, true, true}));
        assertFalse(new TeamSelectionRules(3, 2).allows(ALL));
    }

    /**
     * Checks that a selection gives the slots in the order of the team.
     */
    @Test
    void theOrderOfTheTeamIsKept() {
        var rules = new TeamSelectionRules(1, 3);
        assertEquals(List.of(4, 0, 2), rules.order(new int[]{1, -1, 2, -1, 0, -1}, ALL));
        assertEquals(List.of(5), rules.order(new int[]{-1, -1, -1, -1, -1, 0}, ALL));
    }

    /**
     * Checks that each selection that a normal client cannot send is refused.
     */
    @Test
    void invalidSelectionsAreRefused() {
        var rules = new TeamSelectionRules(2, 3);
        assertNull(rules.order(new int[]{0, -1, -1, -1, -1, -1}, ALL), "too few");
        assertNull(rules.order(new int[]{0, 1, 2, 3, -1, -1}, ALL), "too many");
        assertNull(rules.order(new int[]{0, 0, -1, -1, -1, -1}, ALL), "one place twice");
        assertNull(rules.order(new int[]{0, 2, -1, -1, -1, -1}, ALL), "a gap");
        assertNull(rules.order(new int[]{0, 99, -1, -1, -1, -1}, ALL), "a place outside the team");
        assertNull(rules.order(new int[]{0, 1, -1, -1, -1, -1}, new boolean[]{false, true, false, false, false, false}), "a disabled slot");
        assertNull(rules.order(new int[]{-1, -1, -1, -1, -1, -1, 0, 1}, ALL), "a slot outside the party");
        assertNull(rules.order(new int[0], ALL), "nothing");
    }
}

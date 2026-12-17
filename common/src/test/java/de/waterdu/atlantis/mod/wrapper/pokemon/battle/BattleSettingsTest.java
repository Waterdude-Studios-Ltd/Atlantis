package de.waterdu.atlantis.mod.wrapper.pokemon.battle;

import de.waterdu.atlantis.mod.impl.common.battle.BattleCopies;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the settings of each side of a battle in {@link BattleSettings}.
 */
class BattleSettingsTest {

    /**
     * Checks that no side clones its team or keeps experience by default.
     */
    @Test
    void defaultsCloneNoTeam() {
        var settings = BattleSettings.defaults();

        assertThat(settings.cloneTeams()).isFalse();
        assertThat(settings.cloneTeam(0)).isFalse();
        assertThat(settings.cloneTeam(1)).isFalse();
        assertThat(settings.keepsExperience(0)).isFalse();
        assertThat(settings.keepsExperience(1)).isFalse();
    }

    /**
     * Checks that {@code cloneTeams(true)} clones both sides, as before the sides had settings of their own.
     */
    @Test
    void cloneTeamsSetsBothSides() {
        var settings = BattleSettings.builder().cloneTeams(true).build();

        assertThat(settings.cloneTeam(0)).isTrue();
        assertThat(settings.cloneTeam(1)).isTrue();
        assertThat(settings.cloneTeams()).isTrue();
    }

    /**
     * Checks that each side has its own clone and experience setting, and that {@code cloneTeams()} is true only when
     * both sides clone.
     */
    @Test
    void sidesAreIndependent() {
        var settings = BattleSettings.builder()
                .cloneTeam(0, true)
                .keepExperience(1, true)
                .build();

        assertThat(settings.cloneTeam(0)).isTrue();
        assertThat(settings.cloneTeam(1)).isFalse();
        assertThat(settings.cloneTeams()).isFalse();
        assertThat(settings.keepsExperience(0)).isFalse();
        assertThat(settings.keepsExperience(1)).isTrue();
    }

    /**
     * Checks that {@code toBuilder} keeps the settings of each side.
     */
    @Test
    void toBuilderKeepsTheSides() {
        var settings = BattleSettings.builder()
                .cloneTeam(1, true)
                .keepExperience(1, true)
                .build()
                .toBuilder()
                .build();

        assertThat(settings.cloneTeam(0)).isFalse();
        assertThat(settings.cloneTeam(1)).isTrue();
        assertThat(settings.keepsExperience(1)).isTrue();
    }

    /**
     * Checks that a side other than 0 or 1 is refused.
     */
    @Test
    void refusesOtherSides() {
        assertThatThrownBy(() -> BattleSettings.builder().cloneTeam(2, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BattleSettings.defaults().keepsExperience(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that a copy gives only the experience it earned, and never less than none.
     */
    @Test
    void copyGivesTheExperienceItEarned() {
        var copy = new BattleCopies.Copy(null, 1000);

        assertThat(copy.gained(1250)).isEqualTo(250);
        assertThat(copy.gained(900)).isZero();
    }

    /**
     * Checks that a copy is known by identity and only once.
     */
    @Test
    void copiesAreTakenOnce() {
        var key = new Object();
        BattleCopies.track(key, null, 5);

        assertThat(BattleCopies.take(new Object())).isNull();
        assertThat(BattleCopies.take(key)).isNotNull();
        assertThat(BattleCopies.take(key)).isNull();
    }

    /**
     * Checks that {@code isTransferring} is true only while the transfer runs.
     */
    @Test
    void transferMarksItsAction() {
        var seen = new boolean[1];
        BattleCopies.transfer(() -> seen[0] = BattleCopies.isTransferring());

        assertThat(seen[0]).isTrue();
        assertThat(BattleCopies.isTransferring()).isFalse();
    }
}

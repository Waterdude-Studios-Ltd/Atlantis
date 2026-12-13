package de.waterdu.atlantis.mod.impl.common.battle;

import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link BattleEnds#resolve} works out the reason and the cause of the end of a battle.
 */
class BattleEndsTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    /**
     * Checks that an end that Atlantis asked for keeps its reason, also while the server stops.
     */
    @Test
    void expectedEndWins() {
        var expected = new BattleEnds.Ending(BattleEndReason.FORFEIT, PLAYER);

        assertThat(BattleEnds.resolve(expected, BattleEndReason.COMMAND, null, true, OTHER, null)).isEqualTo(expected);
    }

    /**
     * Checks that a disconnect while the server stops is a server stop: Pixelmon ends battles as {@code player_quit}
     * when the server removes the players.
     */
    @Test
    void disconnectWhileStoppingIsServerStop() {
        var ending = BattleEnds.resolve(null, BattleEndReason.DISCONNECT, null, true, PLAYER, null);

        assertThat(ending).isEqualTo(new BattleEnds.Ending(BattleEndReason.SERVER_STOP, null));
    }

    /**
     * Checks that a normal end while the server stops stays normal.
     */
    @Test
    void normalEndWhileStoppingStaysNormal() {
        var ending = BattleEnds.resolve(null, BattleEndReason.NORMAL, null, true, null, null);

        assertThat(ending.reason()).isEqualTo(BattleEndReason.NORMAL);
    }

    /**
     * Checks that a battle that Cobblemon stopped while a player leaves is a disconnect of that player.
     */
    @Test
    void stoppedWhileAPlayerLeavesIsDisconnect() {
        var ending = BattleEnds.resolve(null, BattleEndReason.COMMAND, null, false, PLAYER, null);

        assertThat(ending).isEqualTo(new BattleEnds.Ending(BattleEndReason.DISCONNECT, PLAYER));
    }

    /**
     * Checks that a battle that Cobblemon stopped while a participant has no health is a death of that participant.
     */
    @Test
    void stoppedWhileAPlayerDiesIsDeath() {
        var ending = BattleEnds.resolve(null, BattleEndReason.COMMAND, null, false, null, OTHER);

        assertThat(ending).isEqualTo(new BattleEnds.Ending(BattleEndReason.DEATH, OTHER));
    }

    /**
     * Checks that a stop with nobody leaving or dying stays a command.
     */
    @Test
    void stoppedWithNoCauseIsCommand() {
        var ending = BattleEnds.resolve(null, BattleEndReason.COMMAND, null, false, null, null);

        assertThat(ending).isEqualTo(new BattleEnds.Ending(BattleEndReason.COMMAND, null));
    }

    /**
     * Checks that a disconnect that the mod reports names the player who left.
     */
    @Test
    void reportedDisconnectNamesTheLeaver() {
        var ending = BattleEnds.resolve(null, BattleEndReason.DISCONNECT, null, false, PLAYER, null);

        assertThat(ending).isEqualTo(new BattleEnds.Ending(BattleEndReason.DISCONNECT, PLAYER));
    }

    /**
     * Checks that a forfeit keeps the cause that the mod names, also when a player leaves.
     */
    @Test
    void forfeitKeepsItsCause() {
        var ending = BattleEnds.resolve(null, BattleEndReason.FORFEIT, OTHER, false, PLAYER, null);

        assertThat(ending).isEqualTo(new BattleEnds.Ending(BattleEndReason.FORFEIT, OTHER));
    }

    /**
     * Checks that a command end keeps the source of the command as its cause, unless a player leaves.
     */
    @Test
    void commandEndNamesTheCommandSource() {
        assertThat(BattleEnds.resolve(null, BattleEndReason.COMMAND, PLAYER, false, null, null))
                .isEqualTo(new BattleEnds.Ending(BattleEndReason.COMMAND, PLAYER));
        assertThat(BattleEnds.resolve(null, BattleEndReason.COMMAND, PLAYER, false, OTHER, null))
                .isEqualTo(new BattleEnds.Ending(BattleEndReason.DISCONNECT, OTHER));
    }

    /**
     * Checks that the command source is known only while the command runs, and that a command inside another command
     * restores the outer source.
     */
    @Test
    void commandSourceIsKnownWhileTheCommandRuns() {
        assertThat(BattleEnds.commandSource()).isNull();

        var outer = BattleEnds.commandStarted(PLAYER);
        assertThat(outer).isNull();
        assertThat(BattleEnds.commandSource()).isEqualTo(PLAYER);

        var inner = BattleEnds.commandStarted(null);
        assertThat(inner).isEqualTo(PLAYER);
        assertThat(BattleEnds.commandSource()).isNull();

        BattleEnds.commandEnded(inner);
        assertThat(BattleEnds.commandSource()).isEqualTo(PLAYER);

        BattleEnds.commandEnded(outer);
        assertThat(BattleEnds.commandSource()).isNull();
    }

    /**
     * Checks which reasons are abnormal.
     */
    @Test
    void abnormalReasons() {
        assertThat(BattleEndReason.COMMAND.isAbnormal()).isTrue();
        assertThat(BattleEndReason.SERVER_STOP.isAbnormal()).isTrue();
        assertThat(BattleEndReason.ERROR.isAbnormal()).isTrue();
        assertThat(BattleEndReason.OTHER.isAbnormal()).isTrue();
        assertThat(BattleEndReason.DISCONNECT.isAbnormal()).isFalse();
        assertThat(BattleEndReason.FORFEIT.isAbnormal()).isFalse();
    }
}

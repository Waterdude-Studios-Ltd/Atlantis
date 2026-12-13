package de.waterdu.atlantis.mod.impl.common.battle;

import de.waterdu.atlantis.mod.object.ModObjectKey;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleParticipant;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the list of running battles in {@link ActiveBattles} and the end of a battle with a reason.
 */
@ExtendWith(AtlantisTestEnvironment.class)
class ActiveBattlesTest {

    private static final ModObjectKey KEY = new ModObjectKey("atlantis", "test_battle");

    /**
     * Forgets the battles of a test.
     */
    @AfterEach
    void clear() {
        ActiveBattles.clear();
    }

    /**
     * Checks that a battle is listed from its start to its end.
     */
    @Test
    void listsBattlesFromStartToEnd() {
        var battle = new TestBattle("1", new ArrayList<>());
        ActiveBattles.started(battle);

        assertThat(ActiveBattles.all()).containsExactly(battle);

        ActiveBattles.ended(battle);

        assertThat(ActiveBattles.all()).isEmpty();
    }

    /**
     * Checks that {@code end} ends only the matching battles, gives each the reason, and forgets the reason after the
     * end.
     */
    @Test
    void endsMatchingBattlesWithTheReason() {
        var reasons = new ArrayList<BattleEndReason>();
        var first = new TestBattle("1", reasons);
        var second = new TestBattle("2", reasons);
        ActiveBattles.started(first);
        ActiveBattles.started(second);

        var ended = ActiveBattles.end(battle -> battle.id().equals("2"), BattleEndReason.SERVER_STOP);

        assertThat(ended).isEqualTo(1);
        assertThat(reasons).containsExactly(BattleEndReason.SERVER_STOP);
        assertThat(first.hasEnded()).isFalse();
        assertThat(second.hasEnded()).isTrue();
        assertThat(ActiveBattles.all()).containsExactly(first);
    }

    /**
     * A battle that records the reason that its end event would give.
     */
    private static final class TestBattle extends UBattle<String> {

        private final List<BattleEndReason> reasons;
        private boolean ended = false;

        /**
         * Creates a battle.
         *
         * @param id the ID
         * @param reasons the list that gets the reason of the end
         */
        TestBattle(String id, List<BattleEndReason> reasons) {
            super(KEY, id);
            this.reasons = reasons;
        }

        @Override
        public String id() {
            return this.dereference();
        }

        @Override
        public List<? extends UBattleParticipant<?>> participants() {
            return List.of();
        }

        @Override
        public List<ServerPlayer> players() {
            return List.of();
        }

        @Override
        public boolean isPvP() {
            return false;
        }

        @Override
        public int turn() {
            return 0;
        }

        @Override
        public boolean hasEnded() {
            return this.ended;
        }

        /**
         * Ends the battle and records the reason, as an event bridge would read it.
         */
        @Override
        public void end() {
            this.ended = true;
            this.reasons.add(BattleEnds.ending(this, BattleEndReason.COMMAND, null).reason());
        }

        @Override
        public void forfeit(UBattleParticipant<?> loser) {
            this.end();
        }
    }
}

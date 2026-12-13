package de.waterdu.atlantis.mod.impl.common.event.pokemon;

import de.waterdu.atlantis.mod.impl.common.event.Cancellable;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleParticipant;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleResult;
import de.waterdu.atlantis.util.config.Key;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Base class of the payloads for Pokémon battle events.
 */
public abstract class BattleEventPayload extends PokemonModEventPayload {

    private final UBattle<?> battle;

    /**
     * Creates the payload for a battle event.
     *
     * @param source the event of the Pokémon mod that this payload wraps
     * @param battle the battle of the event
     */
    protected BattleEventPayload(Object source, UBattle<?> battle) {
        super(source);
        this.battle = battle;
    }

    /**
     * @return the battle of the event
     */
    public UBattle<?> battle() {
        return this.battle;
    }

    /**
     * Holds the data of {@link UEvent#POKEMON_BATTLE_START_PRE}, which fires before a battle starts.
     */
    public static class StartPre extends BattleEventPayload implements Cancellable {

        private boolean cancelled = false;

        /**
         * Creates the payload for a battle that is about to start.
         *
         * @param source the event of the Pokémon mod that this payload wraps
         * @param battle the battle that is about to start
         */
        public StartPre(Object source, UBattle<?> battle) {
            super(source, battle);
        }

        /**
         * @return {@link UEvent#POKEMON_BATTLE_START_PRE}
         */
        @Override
        public Key<?> type() {
            return UEvent.POKEMON_BATTLE_START_PRE;
        }

        /**
         * Cancels the event. The Pokémon mod then cancels its own event, and the battle does not start.
         */
        @Override
        public void cancel() {
            this.cancelled = true;
        }

        /**
         * @return {@code true} if the event is cancelled
         */
        @Override
        public boolean cancelled() {
            return this.cancelled;
        }
    }

    /**
     * Holds the data of {@link UEvent#POKEMON_BATTLE_START_POST}, which fires after a battle starts.
     */
    public static class StartPost extends BattleEventPayload {

        /**
         * Creates the payload for a battle that has started.
         *
         * @param source the event of the Pokémon mod that this payload wraps
         * @param battle the battle that has started
         */
        public StartPost(Object source, UBattle<?> battle) {
            super(source, battle);
        }

        /**
         * @return {@link UEvent#POKEMON_BATTLE_START_POST}
         */
        @Override
        public Key<?> type() {
            return UEvent.POKEMON_BATTLE_START_POST;
        }
    }

    /**
     * A battle has ended. Every participant has a result, and {@link #reason()} tells why the battle ended. For
     * {@link BattleEndReason#FORFEIT}, {@link BattleEndReason#FLEE}, {@link BattleEndReason#DISCONNECT} and
     * {@link BattleEndReason#DEATH}, {@link #cause()} names the side that caused the end. For
     * {@link BattleEndReason#COMMAND}, it names the player who ran the end battle command of the mod, if a player ran
     * it. Decide the outcome from the
     * reason first: when a battle does not end by its rules, the mods give draws, and Pixelmon can give results by
     * health if its config says so.
     */
    public static class End extends BattleEventPayload {

        private final Map<UBattleParticipant<?>, UBattleResult<?>> results;
        private final BattleEndReason reason;
        private final @Nullable UUID cause;

        /**
         * Creates the payload for a battle that has ended, with {@link BattleEndReason#OTHER} and no cause.
         *
         * @param source the event of the Pokémon mod that this payload wraps
         * @param battle the battle that has ended
         * @param results the result of each participant
         * @deprecated give the reason with
         *     {@link #End(Object, UBattle, Map, BattleEndReason, UUID)}
         */
        @Deprecated
        public End(Object source, UBattle<?> battle, Map<UBattleParticipant<?>, UBattleResult<?>> results) {
            this(source, battle, results, BattleEndReason.OTHER, null);
        }

        /**
         * Creates the payload for a battle that has ended.
         *
         * @param source the event of the Pokémon mod that this payload wraps
         * @param battle the battle that has ended
         * @param results the result of each participant
         * @param reason why the battle ended
         * @param cause the UUID of the player or entity that caused the end, or {@code null}
         */
        public End(Object source, UBattle<?> battle, Map<UBattleParticipant<?>, UBattleResult<?>> results, BattleEndReason reason, @Nullable UUID cause) {
            super(source, battle);
            this.results = results;
            this.reason = reason;
            this.cause = cause;
        }

        /**
         * @return why the battle ended
         */
        public BattleEndReason reason() {
            return this.reason;
        }

        /**
         * Gets the UUID of the participant that caused the end: the player or the entity that forfeited, fled, left or
         * died. Compare it with {@link UBattleParticipant#uuid()}. For {@link BattleEndReason#COMMAND}, it is the
         * player or the entity that ran the end battle command of the Pokémon mod ({@code /endbattle} on Pixelmon,
         * {@code /stopbattle} on Cobblemon), which can be a player who does not take part. It is {@code null} for an
         * end from the console or from code, such as {@code UBattle#end()}.
         *
         * @return the UUID, or {@code null} if no side caused the end or the mod does not tell which
         */
        public @Nullable UUID cause() {
            return this.cause;
        }

        /**
         * @return the participant that caused the end, or {@code null} if {@link #cause()} is {@code null} or names no
         *     participant
         */
        public @Nullable UBattleParticipant<?> causeParticipant() {
            return this.cause == null ? null : this.participant(this.cause);
        }

        /**
         * Checks if the participant caused the end.
         *
         * @param participant the participant
         * @return {@code true} if the UUID of the participant is {@link #cause()}
         */
        public boolean isCause(UBattleParticipant<?> participant) {
            return this.cause != null && this.cause.equals(participant.uuid());
        }

        /**
         * Checks if the end is abnormal. See {@link BattleEndReason#isAbnormal()}.
         *
         * @return {@code true} if no side caused the end and the results are not a real outcome
         */
        public boolean isAbnormal() {
            return this.reason.isAbnormal();
        }

        /**
         * Finds a participant by the UUID of its player or entity.
         *
         * @param uuid the UUID
         * @return the participant, or {@code null} if no participant has the UUID
         */
        public @Nullable UBattleParticipant<?> participant(UUID uuid) {
            for (var participant : this.results.keySet()) {
                if (uuid.equals(participant.uuid())) {
                    return participant;
                }
            }
            return null;
        }

        /**
         * Gets the result of a participant by the UUID of its player or entity.
         *
         * @param uuid the UUID
         * @return the result, or {@code null} if no participant has the UUID
         */
        public @Nullable UBattleResult<?> result(UUID uuid) {
            var participant = this.participant(uuid);
            return participant == null ? null : this.results.get(participant);
        }

        /**
         * @return {@link UEvent#POKEMON_BATTLE_END}
         */
        @Override
        public Key<?> type() {
            return UEvent.POKEMON_BATTLE_END;
        }

        /**
         * @return the result of each participant
         */
        public Map<UBattleParticipant<?>, UBattleResult<?>> results() {
            return this.results;
        }

        /**
         * Gets the participants whose result matches a test.
         *
         * @param result the test for the result of a participant
         * @return a new list of the matching participants
         */
        public List<UBattleParticipant<?>> participants(Predicate<UBattleResult<?>> result) {
            var participants = new ArrayList<UBattleParticipant<?>>();
            this.results.forEach((participant, value) -> {
                if (result.test(value)) {
                    participants.add(participant);
                }
            });
            return participants;
        }

        /**
         * @return a new list of the participants whose result is a victory
         */
        public List<UBattleParticipant<?>> winners() {
            return this.participants(UBattleResult::isVictory);
        }

        /**
         * @return a new list of the participants whose result is a defeat
         */
        public List<UBattleParticipant<?>> losers() {
            return this.participants(UBattleResult::isDefeat);
        }
    }
}

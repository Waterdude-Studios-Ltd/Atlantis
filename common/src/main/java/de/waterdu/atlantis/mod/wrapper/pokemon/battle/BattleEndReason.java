package de.waterdu.atlantis.mod.wrapper.pokemon.battle;

/**
 * Tells why a battle ended. {@code BattleEventPayload.End#reason()} gives it on Pixelmon and Cobblemon. For
 * {@link #FORFEIT}, {@link #FLEE}, {@link #DISCONNECT} and {@link #DEATH}, {@code BattleEventPayload.End#cause()} names
 * the side that caused the end, where the mod tells it. For {@link #COMMAND}, it names the player who ran the end
 * battle command of the mod.
 */
public enum BattleEndReason {

    /**
     * The battle ended by its rules: a side has no Pokémon that can fight.
     */
    NORMAL(false),
    /**
     * A player caught the wild Pokémon.
     */
    CAPTURE(false),
    /**
     * A side forfeited. That side loses.
     */
    FORFEIT(false),
    /**
     * A side fled.
     */
    FLEE(false),
    /**
     * A player left the server, or reconfigured, during the battle.
     */
    DISCONNECT(false),
    /**
     * A player or a trainer died during the battle.
     */
    DEATH(false),
    /**
     * A command, a mod or an addon ended the battle with no winner, for example with {@code UBattle#end()}. When the
     * end battle command of the mod ended it ({@code /endbattle} on Pixelmon, {@code /stopbattle} on Cobblemon),
     * {@code BattleEventPayload.End#cause()} is the UUID of the player or the entity that ran the command. That is not
     * always a participant: an operator can end the battle of another player.
     */
    COMMAND(true),
    /**
     * The server stops.
     */
    SERVER_STOP(true),
    /**
     * The battle failed with an error.
     */
    ERROR(true),
    /**
     * Another abnormal end, such as an entity that despawned or a player who went too far away.
     */
    OTHER(true);

    private final boolean abnormal;

    /**
     * Creates a reason.
     *
     * @param abnormal {@code true} if no side caused the end and the battle has no real result
     */
    BattleEndReason(boolean abnormal) {
        this.abnormal = abnormal;
    }

    /**
     * Checks if the end is abnormal: no side caused it, and the results are not a real outcome. Treat such a battle as
     * if it did not occur.
     *
     * @return {@code true} for {@link #COMMAND}, {@link #SERVER_STOP}, {@link #ERROR} and {@link #OTHER}
     */
    public boolean isAbnormal() {
        return this.abnormal;
    }
}

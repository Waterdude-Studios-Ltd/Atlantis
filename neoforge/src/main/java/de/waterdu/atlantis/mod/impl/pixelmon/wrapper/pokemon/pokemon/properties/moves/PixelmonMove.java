package de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.pokemon.properties.moves;

import com.pixelmonmod.pixelmon.Pixelmon;
import com.pixelmonmod.pixelmon.api.pokemon.stats.Moveset;
import com.pixelmonmod.pixelmon.battles.attacks.Attack;
import de.waterdu.atlantis.mod.object.ModObjectKey;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.moves.UMove;
import org.jspecify.annotations.Nullable;

/**
 * Wraps a Pixelmon move that a Pokémon knows.
 */
public class PixelmonMove extends UMove<Attack> {

    public static final ModObjectKey TYPE = new ModObjectKey(Pixelmon.MODID, "move");

    private final @Nullable Moveset moveset;

    /**
     * Creates a wrapper for a Pixelmon move that is in no moveset. Its changes are not sent to a player.
     *
     * @param move the move to wrap
     */
    public PixelmonMove(Attack move) {
        this(move, null);
    }

    /**
     * Creates a wrapper for a move of a moveset.
     *
     * @param move the move to wrap
     * @param moveset the moveset that sends the changes of the move to the player, or {@code null}
     */
    public PixelmonMove(Attack move, @Nullable Moveset moveset) {
        super(TYPE, move);
        this.moveset = moveset;
    }

    /**
     * Sends the moveset to the player that owns the Pokémon. Pixelmon does not do this for a change of the PP.
     */
    private void notifyPokemon() {
        if (this.moveset != null) {
            this.moveset.tryNotifyPokemon();
        }
    }

    /**
     * @return a new wrapper for the template of the move
     */
    @Override
    public PixelmonMoveTemplate template() {
        return new PixelmonMoveTemplate(this.dereference().getMove());
    }

    /**
     * @return the current PP of the move
     */
    @Override
    public int pp() {
        return this.dereference().getPP();
    }

    /**
     * Sets the current PP of the move, clamped between {@code 0} and {@link #maxPP()}.
     *
     * @param pp the new PP
     */
    @Override
    public void setPP(int pp) {
        this.dereference().setPP(Math.clamp(pp, 0, this.maxPP()));
        this.notifyPokemon();
    }

    /**
     * @return the maximum PP of the move
     */
    @Override
    public int maxPP() {
        return this.dereference().getMaxPP();
    }

    /**
     * @return the number of PP Ups applied to the move
     */
    @Override
    public int ppUps() {
        return this.dereference().getPPLevel();
    }

    /**
     * Sets the number of PP Ups applied to the move, clamped between {@code 0} and {@code 3}.
     *
     * @param ppUps the new number of PP Ups
     */
    @Override
    public void setPPUps(int ppUps) {
        this.dereference().setPPLevel(Math.clamp(ppUps, 0, 3));
        this.notifyPokemon();
    }
}

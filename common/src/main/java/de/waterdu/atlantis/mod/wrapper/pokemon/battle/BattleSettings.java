package de.waterdu.atlantis.mod.wrapper.pokemon.battle;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Rules for a battle started through {@code PokemonDelegate}. Settings that the mod does not support are ignored.
 * {@code PokemonDelegate#supports} reports which settings the mod supports.
 */
public final class BattleSettings {

    public static final int NONE = -1;

    private static final BattleSettings DEFAULTS = builder().build();

    private final int levelCap;
    private final boolean raiseToCap;
    private final boolean fullHeal;
    private final boolean teamPreview;
    private final int teamSelectTime;
    private final int turnTime;
    private final UBattleFormat format;
    private final int teamSize;
    private final List<String> clauses;
    private final boolean experience;
    private final boolean cloneFirstTeam;
    private final boolean cloneSecondTeam;
    private final boolean keepFirstExperience;
    private final boolean keepSecondExperience;
    private final @Nullable String gimmick;

    /**
     * Creates the settings from the values of the builder. The list of clauses is copied.
     *
     * @param builder the builder to copy the values from
     */
    private BattleSettings(Builder builder) {
        this.levelCap = builder.levelCap;
        this.raiseToCap = builder.raiseToCap;
        this.fullHeal = builder.fullHeal;
        this.teamPreview = builder.teamPreview;
        this.teamSelectTime = builder.teamSelectTime;
        this.turnTime = builder.turnTime;
        this.format = builder.format;
        this.teamSize = builder.teamSize;
        this.clauses = List.copyOf(builder.clauses);
        this.experience = builder.experience;
        this.cloneFirstTeam = builder.cloneFirstTeam;
        this.cloneSecondTeam = builder.cloneSecondTeam;
        this.keepFirstExperience = builder.keepFirstExperience;
        this.keepSecondExperience = builder.keepSecondExperience;
        this.gimmick = builder.gimmick;
    }

    /**
     * @return the settings that a new {@link Builder} builds
     */
    public static BattleSettings defaults() {
        return DEFAULTS;
    }

    /**
     * Creates a builder with the default values.
     *
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Creates a builder with the values of these settings.
     *
     * @return a new builder
     */
    public Builder toBuilder() {
        return new Builder()
                .levelCap(this.levelCap)
                .raiseToCap(this.raiseToCap)
                .fullHeal(this.fullHeal)
                .teamPreview(this.teamPreview)
                .teamSelectTime(this.teamSelectTime)
                .turnTime(this.turnTime)
                .format(this.format)
                .teamSize(this.teamSize)
                .clauses(this.clauses)
                .experience(this.experience)
                .cloneTeam(0, this.cloneFirstTeam)
                .cloneTeam(1, this.cloneSecondTeam)
                .keepExperience(0, this.keepFirstExperience)
                .keepExperience(1, this.keepSecondExperience)
                .gimmick(this.gimmick);
    }

    /**
     * The highest level a Pokémon fights at, or {@link #NONE}. Pokémon above it are lowered to it for the battle.
     */
    public int levelCap() {
        return this.levelCap;
    }

    /**
     * Checks if the battle has a level cap.
     *
     * @return {@code true} if the level cap is more than {@code 0}
     */
    public boolean hasLevelCap() {
        return this.levelCap > 0;
    }

    /**
     * Whether Pokémon below the level cap are raised to it for the battle.
     */
    public boolean raiseToCap() {
        return this.raiseToCap;
    }

    /**
     * Checks if the Pokémon that fight get full health, full PP and no status before the battle. On a side that battles with
     * copies ({@link #cloneTeam(int)}), only the copies are healed. On the other side, the real Pokémon are healed, and this
     * is permanent: after the battle, they have the damage, the status and the used PP of that battle. There is no second
     * heal at the end. Pokémon that do not fight, because of {@link #teamSize()} or a selection, are not healed. If a
     * listener cancels the start, the real Pokémon are healed already. Both mods do the same.
     *
     * <p>On Pixelmon, a battle with a full heal also gives the held items of the players back at its end, whatever Pixelmon's
     * config says, and restores the Terastal energy of the players.
     *
     * @return {@code true} if the Pokémon are fully healed for the battle
     */
    public boolean fullHeal() {
        return this.fullHeal;
    }

    /**
     * Checks if the players see the teams of the other side before the battle. This also applies to the team selection
     * screen. It only decides what the screens show: on Pixelmon, the client gets the other team with the selection in both
     * cases, so do not use it to keep a team secret.
     *
     * @return {@code true} to show the teams
     */
    public boolean teamPreview() {
        return this.teamPreview;
    }

    /**
     * Seconds that the players have to select their team in the mod's team selection screen, or {@link #NONE} to skip
     * the screen. The selection ends after this time in server ticks: if a player did not confirm, the battle does not
     * start. Pixelmon gets the time in its {@code TEAM_SELECT} battle context, but its client may show no timer, so a
     * selection that ends after less than 10 seconds logs a warning. Each player selects at least as many Pokémon as the
     * {@link #format()} has on the field, and at most {@link #teamSize()}. A fainted Pokémon can be selected only with
     * {@link #fullHeal()}. All other settings apply to the selected Pokémon as without a selection.
     *
     * @return the time in seconds, or {@link #NONE}
     */
    public int teamSelectTime() {
        return this.teamSelectTime;
    }

    /**
     * Seconds per turn, or {@link #NONE} for no limit.
     */
    public int turnTime() {
        return this.turnTime;
    }

    /**
     * @return the format of the battle
     */
    public UBattleFormat format() {
        return this.format;
    }

    /**
     * The maximum number of Pokémon that each side brings. Larger teams are reduced to this number.
     */
    public int teamSize() {
        return this.teamSize;
    }

    /**
     * Clause ids from {@code PokemonDelegate#battleClauses()}. Clauses that are enforced in battle apply to the battle.
     * Check team clauses with {@link UBattleClause#validate} before the battle starts.
     */
    public List<String> clauses() {
        return this.clauses;
    }

    /**
     * @return whether the Pokémon gain experience from the battle
     */
    public boolean experience() {
        return this.experience;
    }

    /**
     * Checks if the battle uses copies of the teams of both sides. See {@link #cloneTeam(int)}.
     *
     * @return {@code true} if both sides battle with copies
     */
    public boolean cloneTeams() {
        return this.cloneFirstTeam && this.cloneSecondTeam;
    }

    /**
     * Checks if a side battles with copies of its team. Then the battle does not change the real Pokémon of that side:
     * not their health, PP, status, held items, level or experience. Side {@code 0} is the first player of
     * {@code startPlayerBattle} or the player of {@code startTrainerBattle}. Side {@code 1} is the second player. A
     * trainer always battles with copies.
     *
     * @param side the side, {@code 0} or {@code 1}
     * @return {@code true} if the side battles with copies
     * @throws IllegalArgumentException if the side is not {@code 0} or {@code 1}
     */
    public boolean cloneTeam(int side) {
        return BattleSettings.checkSide(side) == 0 ? this.cloneFirstTeam : this.cloneSecondTeam;
    }

    /**
     * Checks if the real Pokémon of a side get the experience that their copies earn in the battle. This applies only
     * when the side battles with copies ({@link #cloneTeam(int)}) and the battle gives experience
     * ({@link #experience()}). When the battle ends, each real Pokémon gains the experience of its copy, with the
     * level-ups, moves and evolutions that the mod gives for experience. Nothing else of the copy goes back: health,
     * PP, status, held items and EVs stay as they were. The mod decides what the copy earns, so its rules for
     * experience in player battles apply. With a level cap, Pixelmon gives no experience in the battle, and Cobblemon
     * gives none when Pokémon are raised to the cap.
     *
     * @param side the side, {@code 0} or {@code 1}
     * @return {@code true} if the real Pokémon of the side get the experience of their copies
     * @throws IllegalArgumentException if the side is not {@code 0} or {@code 1}
     */
    public boolean keepsExperience(int side) {
        return BattleSettings.checkSide(side) == 0 ? this.keepFirstExperience : this.keepSecondExperience;
    }

    /**
     * Checks that the side is {@code 0} or {@code 1}.
     *
     * @param side the side
     * @return the side
     * @throws IllegalArgumentException if the side is not {@code 0} or {@code 1}
     */
    private static int checkSide(int side) {
        if (side != 0 && side != 1) {
            throw new IllegalArgumentException("A battle side is 0 or 1, not " + side);
        }

        return side;
    }

    /**
     * One of {@code PokemonDelegate#battleGimmicks()}, or null for the mod's default.
     */
    public @Nullable String gimmick() {
        return this.gimmick;
    }

    /**
     * Builds {@link BattleSettings}. Get one with {@link BattleSettings#builder()} or {@link BattleSettings#toBuilder()}.
     */
    public static final class Builder {

        private int levelCap = NONE;
        private boolean raiseToCap = false;
        private boolean fullHeal = false;
        private boolean teamPreview = false;
        private int teamSelectTime = NONE;
        private int turnTime = NONE;
        private UBattleFormat format = UBattleFormat.SINGLES;
        private int teamSize = 6;
        private List<String> clauses = List.of();
        private boolean experience = true;
        private boolean cloneFirstTeam = false;
        private boolean cloneSecondTeam = false;
        private boolean keepFirstExperience = false;
        private boolean keepSecondExperience = false;
        private @Nullable String gimmick = null;

        /**
         * Creates a builder with the default values.
         */
        private Builder() {}

        /**
         * Sets the level cap.
         *
         * @param levelCap the highest level a Pokémon fights at, or {@link #NONE}
         * @return this builder
         */
        public Builder levelCap(int levelCap) {
            this.levelCap = levelCap;
            return this;
        }

        /**
         * Sets whether Pokémon below the level cap are raised to it.
         *
         * @param raiseToCap {@code true} to raise Pokémon to the level cap
         * @return this builder
         */
        public Builder raiseToCap(boolean raiseToCap) {
            this.raiseToCap = raiseToCap;
            return this;
        }

        /**
         * Sets whether the Pokémon are fully healed for the battle.
         *
         * @param fullHeal {@code true} to fully heal the Pokémon
         * @return this builder
         */
        public Builder fullHeal(boolean fullHeal) {
            this.fullHeal = fullHeal;
            return this;
        }

        /**
         * Sets whether the players see the teams of the other side before the battle.
         *
         * @param teamPreview {@code true} to show the teams
         * @return this builder
         */
        public Builder teamPreview(boolean teamPreview) {
            this.teamPreview = teamPreview;
            return this;
        }

        /**
         * Sets the time to select a team.
         *
         * @param teamSelectTime the time in seconds, or {@link #NONE} to skip the team selection screen
         * @return this builder
         */
        public Builder teamSelectTime(int teamSelectTime) {
            this.teamSelectTime = teamSelectTime;
            return this;
        }

        /**
         * Sets the time per turn.
         *
         * @param turnTime the time in seconds, or {@link #NONE} for no limit
         * @return this builder
         */
        public Builder turnTime(int turnTime) {
            this.turnTime = turnTime;
            return this;
        }

        /**
         * Sets the format of the battle.
         *
         * @param format the format
         * @return this builder
         */
        public Builder format(UBattleFormat format) {
            this.format = format;
            return this;
        }

        /**
         * Sets the maximum number of Pokémon that each side brings.
         *
         * @param teamSize the maximum number of Pokémon
         * @return this builder
         */
        public Builder teamSize(int teamSize) {
            this.teamSize = teamSize;
            return this;
        }

        /**
         * Sets the clauses of the battle.
         *
         * @param clauses the clause ids
         * @return this builder
         */
        public Builder clauses(List<String> clauses) {
            this.clauses = clauses;
            return this;
        }

        /**
         * Sets whether the Pokémon gain experience from the battle.
         *
         * @param experience {@code true} to give experience
         * @return this builder
         */
        public Builder experience(boolean experience) {
            this.experience = experience;
            return this;
        }

        /**
         * Sets whether both sides battle with copies of their teams.
         *
         * @param cloneTeams {@code true} to use copies of the teams
         * @return this builder
         */
        public Builder cloneTeams(boolean cloneTeams) {
            this.cloneFirstTeam = cloneTeams;
            this.cloneSecondTeam = cloneTeams;
            return this;
        }

        /**
         * Sets whether a side battles with copies of its team. See {@link BattleSettings#cloneTeam(int)}.
         *
         * @param side the side, {@code 0} or {@code 1}
         * @param cloneTeam {@code true} to use copies of the team of the side
         * @return this builder
         * @throws IllegalArgumentException if the side is not {@code 0} or {@code 1}
         */
        public Builder cloneTeam(int side, boolean cloneTeam) {
            if (BattleSettings.checkSide(side) == 0) {
                this.cloneFirstTeam = cloneTeam;
            } else {
                this.cloneSecondTeam = cloneTeam;
            }
            return this;
        }

        /**
         * Sets whether the real Pokémon of a side get the experience that their copies earn. See
         * {@link BattleSettings#keepsExperience(int)}.
         *
         * @param side the side, {@code 0} or {@code 1}
         * @param keepExperience {@code true} to give the experience of the copies to the real Pokémon
         * @return this builder
         * @throws IllegalArgumentException if the side is not {@code 0} or {@code 1}
         */
        public Builder keepExperience(int side, boolean keepExperience) {
            if (BattleSettings.checkSide(side) == 0) {
                this.keepFirstExperience = keepExperience;
            } else {
                this.keepSecondExperience = keepExperience;
            }
            return this;
        }

        /**
         * Sets the battle gimmick.
         *
         * @param gimmick one of {@code PokemonDelegate#battleGimmicks()}, or {@code null} for the mod's default
         * @return this builder
         */
        public Builder gimmick(@Nullable String gimmick) {
            this.gimmick = gimmick;
            return this;
        }

        /**
         * Creates the settings from the values of this builder.
         *
         * @return the new settings
         */
        public BattleSettings build() {
            return new BattleSettings(this);
        }
    }
}

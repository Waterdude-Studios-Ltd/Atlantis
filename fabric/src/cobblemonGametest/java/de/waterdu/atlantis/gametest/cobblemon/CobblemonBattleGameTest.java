package de.waterdu.atlantis.gametest.cobblemon;

import com.cobblemon.mod.common.api.pokemon.status.Statuses;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonObject;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleSettings;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Tests the heal settings of player battles. They must mean the same as on Pixelmon.
 */
public final class CobblemonBattleGameTest {

    private static final int WEAK_HEALTH = 7;

    /**
     * Prevents instantiation.
     */
    private CobblemonBattleGameTest() {}

    /**
     * Checks that {@code fullHeal} with {@code cloneTeams} heals the copies that fight and never changes the real
     * Pokémon.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void fullHealWithCopiesHealsOnlyTheCopies(GameTestHelper helper) {
        var players = CobblemonBattleGameTest.weakPlayers(helper);
        var before = CobblemonBattleGameTest.snapshot(players);
        var battle = CobblemonBattleGameTest.start(helper, players, BattleSettings.builder().cloneTeams(true).fullHeal(true).build());

        players.forEach(player -> CobblemonBattleGameTest.assertHealthy(helper, CobblemonBattleGameTest.fighters(player)));
        helper.assertValueEqual(CobblemonBattleGameTest.snapshot(players), before, "real teams in the battle");
        battle.end(BattleEndReason.OTHER);
        helper.assertValueEqual(CobblemonBattleGameTest.snapshot(players), before, "real teams after the battle");
        helper.succeed();
    }

    /**
     * Checks that {@code fullHeal} without copies heals the real teams for good, also when a level cap makes Cobblemon or
     * Atlantis fight with copies.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void fullHealWithRealTeamsHealsThemForGood(GameTestHelper helper) {
        for (var settings : List.of(
                BattleSettings.builder().fullHeal(true).build(),
                BattleSettings.builder().fullHeal(true).levelCap(20).build(),
                BattleSettings.builder().fullHeal(true).levelCap(50).raiseToCap(true).build()
        )) {
            var players = CobblemonBattleGameTest.weakPlayers(helper);
            var battle = CobblemonBattleGameTest.start(helper, players, settings);
            players.forEach(player -> CobblemonBattleGameTest.assertHealthy(helper, CobblemonBattleGameTest.fighters(player)));
            battle.end(BattleEndReason.OTHER);
            players.forEach(player -> CobblemonBattleGameTest.assertHealthy(helper, CobblemonBattleGameTest.team(player)));
        }

        helper.succeed();
    }

    /**
     * Checks that only the Pokémon that fight are healed, not the rest of the party.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void fullHealLeavesThePokemonThatDoNotFight(GameTestHelper helper) {
        var players = CobblemonBattleGameTest.weakPlayers(helper);
        var battle = CobblemonBattleGameTest.start(helper, players, BattleSettings.builder().teamSize(1).fullHeal(true).build());
        battle.end(BattleEndReason.OTHER);

        var team = CobblemonBattleGameTest.team(players.getFirst());
        CobblemonBattleGameTest.assertHealthy(helper, List.of(team.get(0)));
        helper.assertValueEqual(team.get(1).getCurrentHealth(), WEAK_HEALTH, "health of the Pokémon that did not fight");
        helper.succeed();
    }

    /**
     * Logs in two players with two damaged Pokémon each, without PP and with poison.
     *
     * @param helper the helper of the running test
     * @return the players
     */
    private static List<ServerPlayer> weakPlayers(GameTestHelper helper) {
        var players = List.of(CobblemonFixture.player(helper), CobblemonFixture.player(helper));
        for (var player : players) {
            for (var species : List.of("pikachu", "eevee")) {
                var pokemon = CobblemonFixture.give(player, species + " level=30");
                pokemon.setCurrentHealth(WEAK_HEALTH);
                pokemon.applyStatus(Statuses.POISON);
                pokemon.getMoveSet().forEach(move -> move.setCurrentPp(0));
            }
        }

        return players;
    }

    /**
     * Starts a battle between two players.
     *
     * @param helper the helper of the running test
     * @param players the two players
     * @param settings the settings of the battle
     * @return the battle
     */
    private static UBattle<?> start(GameTestHelper helper, List<ServerPlayer> players, BattleSettings settings) {
        var battle = Mods.pokemon().startPlayerBattle(players.get(0), null, players.get(1), null, settings).join();
        helper.assertTrue(battle != null, "the battle did not start");
        return battle;
    }

    /**
     * Gets the Pokémon of a player that fight.
     *
     * @param player the player
     * @return the Pokémon that the battle changes
     */
    private static List<Pokemon> fighters(ServerPlayer player) {
        var battle = Objects.requireNonNull(BattleRegistry.getBattleByParticipatingPlayer(player));
        return Objects.requireNonNull(battle.getActor(player)).getPokemonList().stream().map(fighter -> fighter.getEffectedPokemon()).toList();
    }

    /**
     * Gets the real Pokémon in the party of a player.
     *
     * @param player the player
     * @return the Pokémon
     */
    private static List<Pokemon> team(ServerPlayer player) {
        var team = new ArrayList<Pokemon>();
        CobblemonFixture.party(player).forEach(team::add);
        return team;
    }

    /**
     * Saves the real Pokémon of the players, to compare them later.
     *
     * @param players the players
     * @return the JSON of each Pokémon
     */
    private static List<JsonObject> snapshot(List<ServerPlayer> players) {
        return players.stream()
                .flatMap(player -> CobblemonBattleGameTest.team(player).stream().map(pokemon -> pokemon.saveToJSON(player.registryAccess(), new JsonObject())))
                .toList();
    }

    /**
     * Checks that each Pokémon has full health, full PP and no status.
     *
     * @param helper the helper of the running test
     * @param team the Pokémon
     */
    private static void assertHealthy(GameTestHelper helper, List<Pokemon> team) {
        helper.assertFalse(team.isEmpty(), "there is no Pokémon to check");
        for (var pokemon : team) {
            var name = pokemon.getSpecies().getName();
            helper.assertValueEqual(pokemon.getCurrentHealth(), pokemon.getMaxHealth(), "health of " + name);
            helper.assertTrue(pokemon.getStatus() == null, name + " has a status");
            for (var move : pokemon.getMoveSet()) {
                helper.assertValueEqual(move.getCurrentPp(), move.getMaxPp(), "PP of " + name);
            }
        }
    }
}

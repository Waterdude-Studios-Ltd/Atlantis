package de.waterdu.atlantis.gametest.pixelmon;

import com.pixelmonmod.pixelmon.Pixelmon;
import com.pixelmonmod.pixelmon.api.config.BattleConfig;
import com.pixelmonmod.pixelmon.api.config.PixelmonConfigProxy;
import com.pixelmonmod.pixelmon.api.enums.ExperienceGainType;
import com.pixelmonmod.pixelmon.api.events.battles.BattleStartedEvent;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.battles.BattleRegistry;
import com.pixelmonmod.pixelmon.battles.controller.participants.PixelmonWrapper;
import com.pixelmonmod.pixelmon.battles.status.NoStatus;
import com.pixelmonmod.pixelmon.battles.status.Poison;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.CancelTeamSelectPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.ConfirmTeamSelectPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.RejectTeamSelectPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.ShowTeamSelectPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.UnconfirmTeamSelectPacket;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestLog;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleSettings;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattleFormat;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests the settings of player battles, with and without the team selection screen.
 */
public final class PixelmonBattleGameTest {

    private static final int SHORT_SELECT_TIME = 2;
    private static final int WEAK_HEALTH = 7;

    /**
     * Prevents instantiation.
     */
    private PixelmonBattleGameTest() {}

    /**
     * Checks that {@code fullHeal} with {@code cloneTeams} heals the copies that fight, and that the real Pokémon stay
     * exactly as they were, during and after the battle.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void fullHealWithCopiesHealsOnlyTheCopies(GameTestHelper helper) {
        var match = new Match(helper);
        match.weaken();
        var before = match.snapshot();
        var battle = match.start(BattleSettings.builder().cloneTeams(true).fullHeal(true).build());

        helper.runAfterDelay(20, () -> {
            PixelmonBattleGameTest.assertHealthy(helper, match.fighters(match.first));
            PixelmonBattleGameTest.assertHealthy(helper, match.fighters(match.second));
            helper.assertValueEqual(match.snapshot(), before, "real teams in the battle");

            battle.end(BattleEndReason.OTHER);
            helper.assertValueEqual(match.snapshot(), before, "real teams after the battle");
            helper.succeed();
        });
    }

    /**
     * Checks that {@code fullHeal} without copies heals the real Pokémon before they fight, and that they stay healed
     * after a battle without damage.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void fullHealWithRealTeamsHealsThemForGood(GameTestHelper helper) {
        var match = new Match(helper);
        match.weaken();
        var battle = match.start(BattleSettings.builder().fullHeal(true).build());

        helper.runAfterDelay(20, () -> {
            PixelmonBattleGameTest.assertHealthy(helper, match.fighters(match.first));
            PixelmonBattleGameTest.assertHealthy(helper, match.fighters(match.second));

            battle.end(BattleEndReason.OTHER);
            PixelmonBattleGameTest.assertHealthy(helper, PixelmonFixture.party(match.first).getTeam());
            PixelmonBattleGameTest.assertHealthy(helper, PixelmonFixture.party(match.second).getTeam());
            helper.succeed();
        });
    }

    /**
     * Checks a side with copies against a side without: only the real Pokémon of the side without copies are healed.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void fullHealFollowsTheCopiesOfEachSide(GameTestHelper helper) {
        var match = new Match(helper);
        match.weaken();
        var before = PixelmonBattleGameTest.snapshot(match.first);
        var battle = match.start(BattleSettings.builder().cloneTeam(0, true).fullHeal(true).build());

        helper.runAfterDelay(20, () -> {
            PixelmonBattleGameTest.assertHealthy(helper, match.fighters(match.first));
            PixelmonBattleGameTest.assertHealthy(helper, match.fighters(match.second));
            battle.end(BattleEndReason.OTHER);

            helper.assertValueEqual(PixelmonBattleGameTest.snapshot(match.first), before, "real team of the side with copies");
            PixelmonBattleGameTest.assertHealthy(helper, PixelmonFixture.party(match.second).getTeam());
            helper.succeed();
        });
    }

    /**
     * Checks that only the Pokémon that fight are healed, not the rest of the party.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void fullHealLeavesThePokemonThatDoNotFight(GameTestHelper helper) {
        var match = new Match(helper);
        match.weaken();
        var battle = match.start(BattleSettings.builder().teamSize(1).fullHeal(true).build());

        helper.runAfterDelay(20, () -> {
            battle.end(BattleEndReason.OTHER);
            var party = PixelmonFixture.party(match.first);
            PixelmonBattleGameTest.assertHealthy(helper, List.of(party.get(0)));
            helper.assertValueEqual(party.get(1).getHealth(), WEAK_HEALTH, "health of the Pokémon that did not fight");
            helper.succeed();
        });
    }

    /**
     * Checks that a team selection with {@code cloneTeams}, {@code teamSize} and {@code format} starts a doubles battle
     * with copies of the two selected Pokémon, in the selected order, and never changes the real ones.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void teamSelectionKeepsTheSettings(GameTestHelper helper) {
        var match = new Match(helper);
        match.weaken();
        PixelmonFixture.party(match.first).getTeam().forEach(pokemon -> pokemon.setHeldItem(new ItemStack(Items.EMERALD)));
        var before = match.snapshot();
        var starts = new AtomicInteger();
        PixelmonFixture.listen(UEvent.POKEMON_BATTLE_START_PRE, payload -> payload.battle().contains(match.first), payload -> starts.incrementAndGet());
        var future = match.request(BattleSettings.builder().teamSelectTime(60).cloneTeams(true).fullHeal(true).teamSize(2).format(UBattleFormat.DOUBLES).build());
        helper.assertFalse(future.isDone(), "the battle started without a selection");
        var packet = match.screen(match.first);
        helper.assertValueEqual(packet.minPokemon, 2, "minimum of the selection");
        helper.assertValueEqual(packet.maxPokemon, 2, "maximum of the selection");

        match.confirm(match.first, 1, -1, 0);
        helper.assertFalse(future.isDone(), "the battle started after one selection");
        match.confirm(match.second, 0, 1, -1);
        helper.assertTrue(future.isDone(), "the battle did not start after both selections");
        var battle = future.join();
        helper.assertTrue(battle != null, "the battle was refused");
        helper.assertValueEqual(starts.get(), 1, "start events");

        helper.runAfterDelay(20, () -> {
            for (var player : List.of(match.first, match.second)) {
                var participant = BattleRegistry.getBattle(player).getParticipantForEntity(player);
                helper.assertValueEqual(participant.allPokemon.length, 2, "Pokémon of a side");
                helper.assertValueEqual(participant.controlledPokemon.size(), 2, "active Pokémon of a side");
                for (var fighter : participant.allPokemon) {
                    helper.assertTrue(PixelmonFixture.party(player).getTeam().stream().noneMatch(real -> real == fighter.getOriginalPokemon()), "a real Pokémon fights");
                }
                PixelmonBattleGameTest.assertHealthy(helper, match.fighters(player));
            }
            helper.assertValueEqual(match.fighters(match.first).stream().map(fighter -> fighter.getSpecies().getName()).toList(), List.of("Eevee", "Pikachu"), "selected Pokémon");
            for (var fighter : match.fighters(match.first)) {
                PixelmonBattleGameTest.wearOut(fighter);
            }
            helper.assertValueEqual(match.snapshot(), before, "real teams in the battle");

            battle.end(BattleEndReason.OTHER);
            helper.assertValueEqual(match.snapshot(), before, "real teams after the battle");
            helper.succeed();
        });
    }

    /**
     * Checks that a team selection without copies uses the real Pokémon, and that a fainted Pokémon can be selected
     * only when {@code fullHeal} heals it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void teamSelectionWithRealTeamsHealsTheSelectedPokemon(GameTestHelper helper) {
        var match = new Match(helper);
        PixelmonFixture.party(match.first).get(1).setHealth(0, false);

        match.request(BattleSettings.builder().teamSelectTime(60).build());
        helper.assertTrue(match.screen(match.first).disabled[1], "a fainted Pokémon can be selected");
        match.confirm(match.first, -1, 0, -1);
        helper.assertValueEqual(PixelmonFixture.sent(match.first, RejectTeamSelectPacket.class).size(), 1, "refused selections");
        GameTestPlayers.logOut(match.second);

        var next = new Match(helper);
        PixelmonFixture.party(next.first).get(1).setHealth(0, false);
        var future = next.request(BattleSettings.builder().teamSelectTime(60).fullHeal(true).build());
        helper.assertFalse(next.screen(next.first).disabled[1], "a Pokémon that will be healed cannot be selected");
        next.confirm(next.first, -1, 0, -1);
        next.confirm(next.second, 0, -1, -1);
        var battle = future.join();
        helper.assertTrue(battle != null, "the battle was refused");

        helper.runAfterDelay(20, () -> {
            var original = BattleRegistry.getBattle(next.first).getParticipantForEntity(next.first).allPokemon[0].getOriginalPokemon();
            helper.assertTrue(original == PixelmonFixture.party(next.first).get(1), "the battle uses a copy");
            PixelmonBattleGameTest.assertHealthy(helper, next.fighters(next.first));
            battle.end(BattleEndReason.OTHER);
            PixelmonBattleGameTest.assertHealthy(helper, List.of(PixelmonFixture.party(next.first).get(1)));
            helper.succeed();
        });
    }

    /**
     * Checks that a player who takes a confirmed selection back must confirm again.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSelectionCanBeTakenBack(GameTestHelper helper) {
        var match = new Match(helper);
        var future = match.request(BattleSettings.builder().teamSelectTime(60).cloneTeams(true).build());
        match.confirm(match.first, 0, -1, -1);
        PixelmonFixture.receive(match.first, new UnconfirmTeamSelectPacket(match.screen(match.first).teamSelectId, PixelmonBattleGameTest.slots(0, -1, -1)));
        match.confirm(match.second, 0, -1, -1);
        helper.assertFalse(future.isDone(), "the battle started with a selection that was taken back");

        match.confirm(match.first, -1, -1, 0);
        var battle = future.join();
        helper.assertTrue(battle != null, "the battle was refused");
        battle.end(BattleEndReason.OTHER);
        helper.succeed();
    }

    /**
     * Checks that the start future completes with {@code null}, and the screens close, when a player is in another
     * battle at the end of the selection.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSelectionOfABusyPlayerCompletes(GameTestHelper helper) {
        var match = new Match(helper);
        var other = PixelmonFixture.player(helper);
        PixelmonFixture.give(other, "eevee", "lvl:20");
        var future = match.request(BattleSettings.builder().teamSelectTime(60).build());
        match.confirm(match.first, 0, -1, -1);
        var running = Mods.pokemon().startPlayerBattle(match.second, other).join();
        helper.assertTrue(running != null, "the other battle did not start");
        PixelmonFixture.sent(match.first, CancelTeamSelectPacket.class);

        match.confirm(match.second, 0, -1, -1);

        helper.assertTrue(future.isDone(), "the start future is incomplete");
        helper.assertTrue(future.join() == null, "a second battle started");
        helper.assertValueEqual(PixelmonFixture.sent(match.first, CancelTeamSelectPacket.class).size(), 1, "closed screens");
        running.end(BattleEndReason.OTHER);
        helper.succeed();
    }

    /**
     * Checks that the start future completes with {@code null} when a listener refuses the battle after the selection.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRefusedStartAfterASelectionCompletes(GameTestHelper helper) {
        var match = new Match(helper);
        PixelmonFixture.listen(UEvent.POKEMON_BATTLE_START_PRE, payload -> payload.battle().contains(match.first), payload -> payload.cancel());
        var future = match.request(BattleSettings.builder().teamSelectTime(60).cloneTeams(true).build());
        match.confirm(match.first, 0, -1, -1);
        match.confirm(match.second, 0, -1, -1);

        helper.assertTrue(future.isDone(), "the start future is incomplete");
        helper.assertTrue(future.join() == null, "the refused battle started");
        helper.succeed();
    }

    /**
     * Checks that the start future completes with {@code null} at once when a player has fewer Pokémon than the format
     * needs, because the player could never confirm a selection and cannot close the screen.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSelectionThatNobodyCanConfirmDoesNotOpen(GameTestHelper helper) {
        var first = PixelmonFixture.player(helper);
        var second = PixelmonFixture.player(helper);
        PixelmonFixture.give(first, "pikachu", "lvl:20");
        PixelmonFixture.give(second, "eevee", "lvl:20");
        PixelmonFixture.give(second, "snorlax", "lvl:20");
        PixelmonFixture.sent(second, ShowTeamSelectPacket.class);

        var future = Mods.pokemon().startPlayerBattle(first, null, second, null, BattleSettings.builder().teamSelectTime(60).format(UBattleFormat.DOUBLES).build());

        helper.assertTrue(future.isDone() && future.join() == null, "a selection opened that the first player cannot confirm");
        helper.assertTrue(PixelmonFixture.sent(second, ShowTeamSelectPacket.class).isEmpty(), "the second player got a selection screen");
        helper.succeed();
    }

    /**
     * Checks that the start future completes with {@code null} when a player leaves during the selection.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aLogoutDuringTheSelectionCompletes(GameTestHelper helper) {
        var match = new Match(helper);
        var future = match.request(BattleSettings.builder().teamSelectTime(60).build());
        PixelmonFixture.sent(match.first, CancelTeamSelectPacket.class);
        GameTestPlayers.logOut(match.second);

        helper.assertTrue(future.isDone(), "the start future is incomplete");
        helper.assertTrue(future.join() == null, "a battle started");
        helper.assertValueEqual(PixelmonFixture.sent(match.first, CancelTeamSelectPacket.class).size(), 1, "closed screens");
        helper.succeed();
    }

    /**
     * Checks that the selection hides the team of the other side unless the settings turn the team preview on.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theSelectionShowsTheOtherTeamOnlyWithTeamPreview(GameTestHelper helper) {
        for (var preview : new boolean[]{true, false}) {
            var match = new Match(helper);
            match.request(BattleSettings.builder().teamSelectTime(60).teamPreview(preview).build());
            helper.assertValueEqual(match.screen(match.first).showOpponentTeam, preview, "team of the other side");
            GameTestPlayers.logOut(match.second);
        }

        helper.succeed();
    }

    /**
     * Checks that a native Pixelmon listener that cancels the start also completes the future without a selection.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aNativeRefusalCompletes(GameTestHelper helper) {
        var match = new Match(helper);
        Pixelmon.EVENT_BUS.addListener(BattleStartedEvent.Pre.class, event -> {
            if (event.getBattleController().getPlayers().stream().anyMatch(player -> player.player == match.first)) {
                event.setCanceled(true);
            }
        });
        helper.assertTrue(match.request(BattleSettings.defaults()).join() == null, "the refused battle started");
        helper.succeed();
    }

    /**
     * Checks that a selection ends after the time in the settings when a player does not confirm, with one warning about the
     * short time. The warning comes once for each time in a process, so no other test can let a selection of
     * {@value #SHORT_SELECT_TIME} seconds run out.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 200)
    public static void aSelectionEndsAfterItsTime(GameTestHelper helper) {
        var match = new Match(helper);
        var log = new GameTestLog();
        GameTestWaits.atTheEnd(helper, log::close);
        var future = match.request(BattleSettings.builder().teamSelectTime(SHORT_SELECT_TIME).build());
        match.confirm(match.first, 0, -1, -1);
        helper.runAfterDelay(30, () -> helper.assertFalse(future.isDone(), "the selection ended too early"));

        helper.runAfterDelay(60, () -> {
            helper.assertTrue(future.isDone(), "the start future is incomplete");
            helper.assertTrue(future.join() == null, "a battle started");
            for (var player : List.of(match.first, match.second)) {
                helper.assertValueEqual(PixelmonFixture.sent(player, CancelTeamSelectPacket.class).size(), 1, "closed screens");
            }

            match.confirm(match.second, 0, -1, -1);
            helper.assertTrue(BattleRegistry.getBattle(match.second) == null, "a late confirmation started a battle");
            helper.assertValueEqual(log.count("ended without a battle after " + SHORT_SELECT_TIME + " seconds"), 1L, "warnings about the short time");
            helper.succeed();
        });
    }

    /**
     * Checks that the start future completes with {@code null}, and the screen of the other player closes, when Pixelmon
     * fails while the screens open.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aFailureAtTheOpeningCompletes(GameTestHelper helper) {
        var match = new Match(helper);
        SentPackets.breakConnection(match.second.connection);

        var future = match.request(BattleSettings.builder().teamSelectTime(60).build());

        helper.assertTrue(future.isDone() && future.join() == null, "the start future is incomplete");
        helper.assertFalse(match.screens.get(match.first).isEmpty(), "the first player got no screen");
        helper.assertTrue(match.closedAtOpening, "the screen of the first player stays open");
        helper.succeed();
    }

    /**
     * Checks that the start future completes with {@code null} when Pixelmon fails at the start of the battle.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aFailureAtTheStartCompletes(GameTestHelper helper) {
        var match = new Match(helper);
        Pixelmon.EVENT_BUS.addListener(BattleStartedEvent.Pre.class, event -> {
            if (event.getBattleController().getPlayers().stream().anyMatch(player -> player.player == match.first)) {
                throw new NoSuchMethodError("Broken for a test");
            }
        });
        var future = match.request(BattleSettings.builder().teamSelectTime(60).build());
        match.confirm(match.first, 0, -1, -1);
        match.confirm(match.second, 0, -1, -1);

        helper.assertTrue(future.isDone() && future.join() == null, "the start future is incomplete");
        helper.assertValueEqual(PixelmonFixture.sent(match.first, CancelTeamSelectPacket.class).size(), 1, "closed screens");
        helper.succeed();
    }

    /**
     * Checks that a real team loses no item in a {@code fullHeal} battle on a server that does not return held items, and
     * that both players have their Terastal energy again.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400, batch = "pixelmon_held_items_are_lost")
    public static void fullHealReturnsItemsAndTerastalEnergy(GameTestHelper helper) {
        var match = new Match(helper);
        PixelmonBattleGameTest.returnHeldItems(false);
        for (var player : List.of(match.first, match.second)) {
            PixelmonFixture.party(player).getTeam().forEach(pokemon -> pokemon.setHeldItem(new ItemStack(Items.EMERALD)));
            PixelmonFixture.party(player).useTerastalEnergy();
        }
        var battle = match.start(BattleSettings.builder().fullHeal(true).build());
        for (var player : List.of(match.first, match.second)) {
            helper.assertTrue(PixelmonFixture.party(player).hasTerastalEnergy(), "a player has no Terastal energy");
        }

        helper.runAfterDelay(20, () -> {
            PixelmonBattleGameTest.returnHeldItems(true);
            match.fighters(match.first).forEach(PixelmonWrapper::removeHeldItem);
            battle.end(BattleEndReason.OTHER);
            for (var pokemon : PixelmonFixture.party(match.first).getTeam()) {
                helper.assertTrue(pokemon.getHeldItem().is(Items.EMERALD), pokemon.getSpecies().getName() + " lost its item");
            }

            helper.succeed();
        });
    }

    /**
     * Sets if Pixelmon gives held items back after a player battle.
     *
     * @param value {@code true} to give them back
     */
    private static void returnHeldItems(boolean value) {
        try {
            var field = BattleConfig.class.getDeclaredField("returnHeldItems");
            field.setAccessible(true);
            field.setBoolean(PixelmonConfigProxy.getBattle(), value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Makes the slots of a selection as the client sends them: the place of each party slot in the team, or {@code -1}.
     *
     * @param places the places of the first party slots
     * @return the six places
     */
    private static IntArrayList slots(int... places) {
        var slots = new IntArrayList(new int[]{-1, -1, -1, -1, -1, -1});
        for (var slot = 0; slot < places.length; slot++) {
            slots.set(slot, places[slot]);
        }

        return slots;
    }

    /**
     * Saves each Pokémon in the party of a player, to compare it later.
     *
     * @param player the player
     * @return the tags of the Pokémon
     */
    private static List<CompoundTag> snapshot(ServerPlayer player) {
        return Arrays.stream(PixelmonFixture.party(player).getAll())
                .map(pokemon -> pokemon == null ? new CompoundTag() : pokemon.writeToNBT(new CompoundTag(), player.registryAccess()))
                .toList();
    }

    /**
     * Changes everything of a battle Pokémon that a battle can change: health, status, PP, held item, experience and
     * friendship.
     *
     * @param fighter the battle Pokémon
     */
    private static void wearOut(PixelmonWrapper fighter) {
        fighter.setHealth(1);
        fighter.setStatus(new Poison());
        fighter.getMoveset().forEach(move -> move.setPP(0));
        fighter.removeHeldItem();
        fighter.setFriendship(1);
        fighter.getPokemonLevelContainer().awardEXP(fighter.bc, fighter, 5000, ExperienceGainType.BATTLE);
    }

    /**
     * Checks that each Pokémon has full health, full PP and no status.
     *
     * @param helper the helper of the running test
     * @param team the Pokémon
     */
    private static void assertHealthy(GameTestHelper helper, List<? extends Pokemon> team) {
        helper.assertFalse(team.isEmpty(), "there is no Pokémon to check");
        for (var pokemon : team) {
            helper.assertValueEqual(pokemon.getHealth(), pokemon.getMaxHealth(), "health of " + pokemon.getSpecies().getName());
            helper.assertTrue(pokemon.getStatus() == NoStatus.noStatus, pokemon.getSpecies().getName() + " has a status");
            for (var move : pokemon.getMoveset()) {
                helper.assertValueEqual(move.getPP(), move.getMaxPP(), "PP of " + pokemon.getSpecies().getName());
            }
        }
    }

    /**
     * Two players with three Pokémon each.
     */
    private static final class Match {

        private final ServerPlayer first;
        private final ServerPlayer second;
        private final Map<ServerPlayer, List<ShowTeamSelectPacket>> screens = new HashMap<>();
        private boolean closedAtOpening;

        /**
         * Logs the players in and gives them their Pokémon.
         *
         * @param helper the helper of the running test
         */
        private Match(GameTestHelper helper) {
            this.first = PixelmonFixture.player(helper);
            this.second = PixelmonFixture.player(helper);
            for (var player : List.of(this.first, this.second)) {
                PixelmonFixture.give(player, "pikachu", "lvl:30");
                PixelmonFixture.give(player, "snorlax", "lvl:30");
                PixelmonFixture.give(player, "eevee", "lvl:30");
            }
        }

        /**
         * Damages and poisons each Pokémon and takes all its PP.
         */
        private void weaken() {
            for (var player : List.of(this.first, this.second)) {
                for (var pokemon : PixelmonFixture.party(player).getTeam()) {
                    pokemon.setHealth(WEAK_HEALTH);
                    pokemon.setStatus(new Poison());
                    pokemon.getMoveset().forEach(move -> move.setPP(0));
                }
            }
        }

        /**
         * Asks for a battle with the parties of the players.
         *
         * @param settings the settings of the battle
         * @return the start future
         */
        private CompletableFuture<@Nullable UBattle<?>> request(BattleSettings settings) {
            CompletableFuture<@Nullable UBattle<?>> future;
            try {
                future = Mods.pokemon().startPlayerBattle(this.first, null, this.second, null, settings);
            } catch (LinkageError e) {
                throw new IllegalStateException("A failure of Pixelmon reached the caller", e);
            }

            for (var player : List.of(this.first, this.second)) {
                var packets = PixelmonFixture.sent(player, CustomPacketPayload.class);
                this.closedAtOpening |= packets.stream().anyMatch(CancelTeamSelectPacket.class::isInstance);
                this.screens.put(player, packets.stream().filter(ShowTeamSelectPacket.class::isInstance).map(ShowTeamSelectPacket.class::cast).toList());
            }

            return future;
        }

        /**
         * Starts a battle that needs no selection.
         *
         * @param settings the settings of the battle
         * @return the battle
         */
        private UBattle<?> start(BattleSettings settings) {
            var battle = this.request(settings).getNow(null);
            if (battle == null) {
                throw new IllegalStateException("The battle did not start");
            }
            return battle;
        }

        /**
         * Gets the packet that opened the team selection screen of a player.
         *
         * @param player the player
         * @return the packet
         */
        private ShowTeamSelectPacket screen(ServerPlayer player) {
            var packets = this.screens.get(player);
            if (packets.size() != 1) {
                throw new IllegalStateException("The player got " + packets.size() + " selection screens");
            }
            return packets.getFirst();
        }

        /**
         * Confirms a selection as the client of the player does.
         *
         * @param player the player
         * @param places the place of each party slot in the team, or {@code -1}
         */
        private void confirm(ServerPlayer player, int... places) {
            try {
                PixelmonFixture.receive(player, new ConfirmTeamSelectPacket(this.screen(player).teamSelectId, PixelmonBattleGameTest.slots(places)));
            } catch (LinkageError e) {
                throw new IllegalStateException("A failure of Pixelmon reached the packet", e);
            }
        }

        /**
         * Gets the Pokémon of a player that fight.
         *
         * @param player the player
         * @return the battle Pokémon, in the order of the team
         */
        private List<PixelmonWrapper> fighters(ServerPlayer player) {
            return List.of(BattleRegistry.getBattle(player).getParticipantForEntity(player).allPokemon);
        }

        /**
         * Saves the Pokémon of both players, to compare them later.
         *
         * @return the tags of the Pokémon
         */
        private List<List<CompoundTag>> snapshot() {
            return List.of(PixelmonBattleGameTest.snapshot(this.first), PixelmonBattleGameTest.snapshot(this.second));
        }
    }
}

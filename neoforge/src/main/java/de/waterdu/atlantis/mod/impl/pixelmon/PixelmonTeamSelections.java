package de.waterdu.atlantis.mod.impl.pixelmon;

import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.api.pokemon.PokemonBase;
import com.pixelmonmod.pixelmon.api.storage.StorageProxy;
import com.pixelmonmod.pixelmon.api.util.helpers.NetworkHelper;
import com.pixelmonmod.pixelmon.battles.api.rules.BattleRuleSet;
import com.pixelmonmod.pixelmon.battles.api.rules.teamselection.TeamSelection;
import com.pixelmonmod.pixelmon.battles.api.rules.teamselection.TeamSelectionRegistry;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.CancelTeamSelectPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.RejectTeamSelectPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.ShowTeamSelectPacket;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.battle.TeamSelectionRules;
import de.waterdu.atlantis.mod.impl.pixelmon.wrapper.pokemon.pokemon.PixelmonPokemon;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleSettings;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lets two players select their teams in Pixelmon's selection screen, and gives the selected Pokémon to Atlantis' own
 * battle start. Pixelmon 9.4.2 starts a battle of its own at the end of a selection: with the real Pokémon, up to 6 of
 * them, as a singles battle, and with a start consumer that throws if the battle is refused. So the battle settings
 * did not apply, and the start future could stay incomplete.
 *
 * <p>The start future completes with {@code null} when the time of the selection is over, when a player of it logs out,
 * when the server stops, when Pixelmon fails, and when the battle cannot start after the selection. The selection screens
 * that are still open close then.
 */
final class PixelmonTeamSelections {

    private static final long TICKS_PER_SECOND = 20;
    private static final Component SELECT_TEAM = Component.translatable("gui.battlerules.selectteam");
    private static final List<Selection> OPEN = new CopyOnWriteArrayList<>();
    private static final int SHORT_SELECTION_SECONDS = 10;
    private static final Set<Integer> WARNED_TIMES = ConcurrentHashMap.newKeySet();

    private PixelmonTeamSelections() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Listens for logouts and for the stop of the server, and counts the time of the open selections in server ticks.
     */
    static void register() {
        Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> {
            OPEN.forEach(Selection::tick);
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            if (payload.player() instanceof ServerPlayer player) {
                OPEN.stream().filter(selection -> selection.hasPlayer(player)).forEach(selection -> selection.stop(player));
            }

            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.SERVER_STOPPING).listen(payload -> {
            OPEN.forEach(selection -> selection.stop(null));
            return InteractionResult.PASS;
        });
    }

    /**
     * Opens the selection screens of two players. If one of them has too few Pokémon for the format, no screen opens,
     * because that player could never confirm.
     *
     * @param first the first player
     * @param second the second player
     * @param settings the battle settings
     * @param start starts the battle with the selected teams of the first and the second player
     * @return the battle, or {@code null} if the battle did not start
     */
    static CompletableFuture<@Nullable UBattle<?>> open(ServerPlayer first, ServerPlayer second, BattleSettings settings, Start start) {
        Selection selection;
        try {
            selection = new Selection(List.of(new Side(first, settings), new Side(second, settings)), settings, start);
        } catch (RuntimeException | LinkageError e) {
            AtlantisLogger.error("Failed to make the Pixelmon team selection", e);
            return CompletableFuture.completedFuture(null);
        }

        var server = ServerUtils.server();
        if (server == null || server.isSameThread()) {
            selection.open();
        } else {
            server.execute(selection::open);
        }

        return selection.future;
    }

    /**
     * Starts a battle after a selection.
     */
    @FunctionalInterface
    interface Start {

        /**
         * Starts the battle between the players with the teams that they selected.
         *
         * @param first the first player
         * @param firstTeam the team of the first player
         * @param second the second player
         * @param secondTeam the team of the second player
         * @return the battle, or {@code null} if the battle did not start
         */
        CompletableFuture<@Nullable UBattle<?>> start(ServerPlayer first, List<PixelmonPokemon> firstTeam, ServerPlayer second, List<PixelmonPokemon> secondTeam);
    }

    /**
     * A team selection of two players that Atlantis handles. Pixelmon only finds it by its ID and passes on what the
     * clients send. It gets no participants, so that it sends no screens and starts no battle by itself.
     */
    private static final class Selection extends TeamSelection {

        private final List<Side> sides;
        private final TeamSelectionRules limits;
        private final boolean preview;
        private final Start start;
        private final int seconds;
        private long ticksLeft;
        private final CompletableFuture<@Nullable UBattle<?>> future = new CompletableFuture<>();

        /**
         * Creates a selection that is not open yet.
         *
         * @param sides the two players
         * @param settings the battle settings
         * @param start starts the battle with the selected teams
         */
        private Selection(List<Side> sides, BattleSettings settings, Start start) {
            super(settings.teamPreview(), false, BattleRuleSet.getAG(ServerUtils.registryAccess()), null, null);
            this.sides = sides;
            this.limits = TeamSelectionRules.of(settings);
            this.preview = settings.teamPreview();
            this.start = start;
            this.seconds = settings.teamSelectTime();
            this.ticksLeft = this.seconds * TICKS_PER_SECOND;
        }

        /**
         * Counts one server tick, and stops the selection when its time is over. A time that is too short to select a team
         * gives one warning for each value, because Pixelmon's screen shows no timer.
         */
        private void tick() {
            if (--this.ticksLeft > 0) {
                return;
            }

            if (this.seconds < SHORT_SELECTION_SECONDS && WARNED_TIMES.add(this.seconds)) {
                AtlantisLogger.warn("A Pixelmon team selection ended without a battle after {}, the teamSelectTime of its battle settings. Players see no timer, so give them more time", TextUtils.count(this.seconds, "second", "seconds"));
            }

            this.stop(null);
        }

        /**
         * Opens the selection. If Pixelmon fails, logs an error and stops it.
         */
        private void open() {
            try {
                this.show();
            } catch (RuntimeException | LinkageError e) {
                AtlantisLogger.error("Failed to open the Pixelmon team selection", e);
                this.stop(null);
            }
        }

        /**
         * Registers the selection and sends the screens. If a player cannot make a valid selection, completes the future
         * with {@code null}. An older open selection of a player stops first.
         */
        private void show() {
            if (!this.sides.stream().allMatch(side -> this.limits.allows(side.disabled()))) {
                this.future.complete(null);
                return;
            }

            for (var side : this.sides) {
                OPEN.stream().filter(other -> other.side(side.uuid) != null).forEach(other -> other.stop(null));
            }

            OPEN.add(this);
            TeamSelectionRegistry.addTeamSelection(this);
            for (var side : this.sides) {
                var other = this.sides.get(side == this.sides.getFirst() ? 1 : 0);
                var team = new ArrayList<PokemonBase>(Arrays.stream(other.party()).filter(Objects::nonNull).toList());
                NetworkHelper.sendPacket(new ShowTeamSelectPacket(
                        this.uniqueId, this.limits.minimum(), this.limits.maximum(), side.disabled(), team, other.uuid, this.preview, false
                ), side.player());
            }
        }

        /**
         * Checks if a player takes part in the selection.
         *
         * @param player the player
         * @return {@code true} if the player selects a team
         */
        @Override
        public boolean hasPlayer(ServerPlayer player) {
            return this.side(player.getUUID()) != null;
        }

        /**
         * Finds the side of a player.
         *
         * @param player the UUID of the player
         * @return the side, or {@code null} if the player does not take part
         */
        private @Nullable Side side(UUID player) {
            for (var side : this.sides) {
                if (side.uuid.equals(player)) {
                    return side;
                }
            }

            return null;
        }

        /**
         * Stops the selection when a client closes the screen, which a normal client cannot do.
         */
        @Override
        public void handleCancel() {
            this.stop(null);
        }

        /**
         * Takes the selection back that a player confirmed.
         *
         * @param player the player
         * @param selection the place of each slot in the team, or {@code -1}
         */
        @Override
        public void unregisterTeamSelect(ServerPlayer player, IntList selection) {
            var side = this.side(player.getUUID());
            if (side != null) {
                side.selected = null;
            }
        }

        /**
         * Confirms the selection of a player. The second confirmation starts the battle, if the Pokémon that the players
         * selected are still in their slots and can still fight.
         *
         * @param player the player
         * @param selection the place of each slot in the team, or {@code -1}
         */
        @Override
        public void registerTeamSelect(ServerPlayer player, IntList selection) {
            var side = this.side(player.getUUID());
            if (side == null || !OPEN.contains(this)) {
                return;
            }

            side.select(this.limits.order(selection.toIntArray(), side.disabled()));
            for (var other : this.sides) {
                if (other.selected != null && !other.isCurrent()) {
                    other.select(null);
                }
            }

            if (this.sides.stream().allMatch(other -> other.selected != null)) {
                this.startBattle();
            }
        }

        /**
         * Starts the battle with the selected teams, and closes the screens if it does not start.
         */
        private void startBattle() {
            CompletableFuture<@Nullable UBattle<?>> battle;
            try {
                this.close();
                var first = this.sides.get(0);
                var second = this.sides.get(1);
                battle = this.start.start(first.player(), first.team(), second.player(), second.team());
            } catch (RuntimeException | LinkageError e) {
                AtlantisLogger.error("Failed to start a Pixelmon battle after the team selection", e);
                battle = CompletableFuture.completedFuture(null);
            }

            battle.whenComplete((started, error) -> {
                if (started == null) {
                    this.closeScreens(null);
                }

                this.future.complete(started);
            });
        }

        /**
         * Ends the selection without a battle.
         *
         * @param leaving the player who logs out and needs no packet, or {@code null}
         */
        private void stop(@Nullable ServerPlayer leaving) {
            try {
                this.close();
            } catch (RuntimeException | LinkageError e) {
                AtlantisLogger.error("Failed to end the Pixelmon team selection", e);
            } finally {
                this.closeScreens(leaving);
                this.future.complete(null);
            }
        }

        /**
         * Takes the selection out of the lists, so that later packets of the clients do not find it. Pixelmon removes the
         * first selection that has the player, which can be an older one of its own.
         */
        private void close() {
            OPEN.remove(this);
            while (TeamSelectionRegistry.getTeamSelection(this.uniqueId) == this) {
                TeamSelectionRegistry.removeSelection(this.sides.getFirst().player());
            }
        }

        /**
         * Closes the selection screen of each player. A failure for one player does not stop the others.
         *
         * @param leaving the player who logs out and needs no packet, or {@code null}
         */
        private void closeScreens(@Nullable ServerPlayer leaving) {
            for (var side : this.sides) {
                if (leaving == null || !side.uuid.equals(leaving.getUUID())) {
                    try {
                        NetworkHelper.sendPacket(new CancelTeamSelectPacket(), side.player());
                    } catch (RuntimeException | LinkageError e) {
                        AtlantisLogger.error("Failed to close the Pixelmon team selection of {}: {}", side.uuid, e.toString());
                    }
                }
            }
        }
    }

    /**
     * One player of a selection.
     */
    private static final class Side {

        private final UUID uuid;
        private final boolean healed;
        private ServerPlayer player;
        private @Nullable List<Chosen> selected;

        /**
         * Creates a side without a selection.
         *
         * @param player the player
         * @param settings the battle settings
         */
        private Side(ServerPlayer player, BattleSettings settings) {
            this.uuid = player.getUUID();
            this.player = player;
            this.healed = settings.fullHeal();
        }

        /**
         * Gets the player object of now, because a respawn during the selection makes a new one.
         *
         * @return the player, or the last known object if the player is not online
         */
        private ServerPlayer player() {
            var server = ServerUtils.server();
            var online = server == null ? null : server.getPlayerList().getPlayer(this.uuid);
            this.player = online == null ? this.player : online;
            return this.player;
        }

        /**
         * @return the Pokémon in each slot of the party of the player, or {@code null} for an empty slot
         */
        private @Nullable Pokemon[] party() {
            return StorageProxy.getPartyNow(this.uuid).getAll();
        }

        /**
         * Finds the slots that the player cannot select: empty slots, eggs, and fainted Pokémon that the battle does not heal
         * first.
         *
         * @return {@code true} for each slot that is off
         */
        private boolean[] disabled() {
            var party = this.party();
            var disabled = new boolean[TeamSelectionRules.SLOTS];
            for (var slot = 0; slot < disabled.length; slot++) {
                var pokemon = slot < party.length ? party[slot] : null;
                disabled[slot] = pokemon == null || pokemon.isEgg() || pokemon.isFainted() && !this.healed;
            }

            return disabled;
        }

        /**
         * Keeps a selection, or tells the client that it is not valid.
         *
         * @param slots the slots in the order of the team, or {@code null} if the selection is not valid
         */
        private void select(@Nullable List<Integer> slots) {
            if (slots == null) {
                this.selected = null;
                NetworkHelper.sendPacket(new RejectTeamSelectPacket(List.of(SELECT_TEAM)), this.player());
                return;
            }

            var party = this.party();
            this.selected = slots.stream().map(slot -> new Chosen(slot, party[slot].getUUID())).toList();
        }

        /**
         * Checks that each selected Pokémon is still in its slot and can still be selected.
         *
         * @return {@code true} if the selection is still valid
         */
        private boolean isCurrent() {
            var party = this.party();
            var disabled = this.disabled();
            return this.selected != null && this.selected.stream().allMatch(chosen ->
                    !disabled[chosen.slot()] && party[chosen.slot()].getUUID().equals(chosen.pokemon())
            );
        }

        /**
         * @return the selected Pokémon of the party, in the order of the team
         */
        private List<PixelmonPokemon> team() {
            var party = this.party();
            return Objects.requireNonNull(this.selected).stream().map(chosen -> new PixelmonPokemon(party[chosen.slot()])).toList();
        }
    }

    /**
     * A selected Pokémon.
     *
     * @param slot its slot in the party
     * @param pokemon its UUID
     */
    private record Chosen(int slot, UUID pokemon) {}
}

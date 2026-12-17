package de.waterdu.atlantis.mod.impl.pixelmon;

import com.pixelmonmod.pixelmon.Pixelmon;
import com.pixelmonmod.pixelmon.api.events.battles.BattleStartedEvent;
import com.pixelmonmod.pixelmon.api.util.helpers.NetworkHelper;
import com.pixelmonmod.pixelmon.battles.api.rules.teamselection.TeamSelectionRegistry;
import com.pixelmonmod.pixelmon.battles.controller.BattleController;
import com.pixelmonmod.pixelmon.comm.packetHandlers.battles.rules.selection.CancelTeamSelectPacket;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.neoforged.bus.api.EventPriority;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * Completes the start future of a Pixelmon battle that waits for team selection when the selection stops. Checked in
 * the bytecode of Pixelmon 9.4.2: with team selection, {@code BattleBuilder.startBattle} completes its future only from
 * the battle start consumer of the selection. At a logout, {@code PixelmonPlayerTracker.onPlayerLogout} only removes the
 * selection from {@code TeamSelectionRegistry}, a cancelled selection ({@code TeamSelection.cancelBattle} or
 * {@code handleCancel}) calls only its cancel consumer, nothing ends a selection when the server stops, and a start that
 * {@code BattleStartedEvent.Pre} refuses after the selection gives {@code null} to {@code BattleBuilder.setupController},
 * which throws. So without this class the future stays incomplete.
 *
 * <p>This class completes the future with {@code null} when the selection is cancelled, when a player of the selection
 * logs out, when the server stops, and when a listener cancels {@code BattleStartedEvent.Pre} for the two players. At a
 * logout and at a refused start, it also removes the selection and closes the selection screens that Pixelmon leaves
 * open.
 */
final class PixelmonTeamSelections {

    private static final List<Pending> PENDING = new CopyOnWriteArrayList<>();

    private PixelmonTeamSelections() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Listens for logouts, for the stop of the server, and for a cancelled {@code BattleStartedEvent.Pre}.
     */
    static void register() {
        Pixelmon.EVENT_BUS.addListener(EventPriority.LOWEST, true, BattleStartedEvent.Pre.class, event -> {
            if (event.isCanceled()) {
                PixelmonTeamSelections.refused(event.getBattleController());
            }
        });
        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            if (payload.player() instanceof ServerPlayer player) {
                TeamSelectionRegistry.removeSelection(player);
                PixelmonTeamSelections.stop(pending -> pending.players().contains(player.getUUID()), player.getUUID());
            }
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.SERVER_STOPPING).listen(payload -> {
            PixelmonTeamSelections.stop(pending -> true, null);
            return InteractionResult.PASS;
        });
    }

    /**
     * Starts to keep a battle start that waits for team selection.
     *
     * @param players the UUIDs of the players who select their teams
     * @return the pending start. Give its {@link Pending#cancel()} to the selection as its cancel consumer, and give
     *     the start future of Pixelmon to {@link Pending#follow(CompletableFuture)}.
     */
    static Pending pending(Set<UUID> players) {
        var pending = new Pending(Set.copyOf(players), new CompletableFuture<>());
        PENDING.add(pending);
        return pending;
    }

    /**
     * Stops the pending start of the players of a battle that a listener refused after their team selection. Pixelmon
     * 9.4.2 then gives {@code null} to the start consumer of the selection, which throws before it removes the
     * selection, so the future would stay incomplete and the screens open.
     *
     * @param battle the battle that does not start
     */
    private static void refused(BattleController battle) {
        var players = new HashSet<UUID>();
        for (var participant : battle.participants()) {
            if (participant.getEntity() instanceof ServerPlayer player) {
                players.add(player.getUUID());
            }
        }

        for (var pending : PENDING) {
            if (pending.players().equals(players)) {
                pending.cancel();
                PixelmonTeamSelections.closeScreens(pending, null);
            }
        }
    }

    /**
     * Completes the futures of the matching pending starts with {@code null}.
     *
     * @param filter selects the pending starts to stop
     * @param leaving the UUID of the player who logs out, whose screen is not closed, or {@code null}
     */
    private static void stop(Predicate<Pending> filter, @Nullable UUID leaving) {
        for (var pending : PENDING) {
            if (!filter.test(pending)) {
                continue;
            }

            pending.cancel();
            if (leaving != null) {
                PixelmonTeamSelections.closeScreens(pending, leaving);
            }
        }
    }

    /**
     * Removes the selection and closes the selection screen of each player of a pending start who is online, except
     * the player who logs out.
     *
     * @param pending the pending start
     * @param leaving the UUID of the player who logs out, or {@code null}
     */
    private static void closeScreens(Pending pending, @Nullable UUID leaving) {
        var server = ServerUtils.server();
        if (server == null) {
            return;
        }

        for (var uuid : pending.players()) {
            var player = uuid.equals(leaving) ? null : server.getPlayerList().getPlayer(uuid);
            if (player != null) {
                TeamSelectionRegistry.removeSelection(player);
                NetworkHelper.sendPacket(new CancelTeamSelectPacket(), player);
            }
        }
    }

    /**
     * A battle start that waits for team selection.
     *
     * @param players the UUIDs of the players who select their teams
     * @param future the future that the start gives back
     */
    record Pending(Set<UUID> players, CompletableFuture<@Nullable UBattle<?>> future) {

        /**
         * Completes the future when Pixelmon starts the battle. If the future is already complete with {@code null}
         * because the selection stopped, a battle that starts after all ends at once with
         * {@link BattleEndReason#OTHER}, because the caller no longer waits for it.
         *
         * @param start the start future of Pixelmon, wrapped
         * @return the future to give back to the caller
         */
        CompletableFuture<@Nullable UBattle<?>> follow(CompletableFuture<@Nullable UBattle<?>> start) {
            start.thenAccept(battle -> {
                PENDING.remove(this);
                if (!this.future.complete(battle) && battle != null) {
                    battle.end(BattleEndReason.OTHER);
                }
            });
            return this.future;
        }

        /**
         * Completes the future with {@code null}, unless it is already complete.
         */
        void cancel() {
            PENDING.remove(this);
            this.future.complete(null);
        }
    }
}

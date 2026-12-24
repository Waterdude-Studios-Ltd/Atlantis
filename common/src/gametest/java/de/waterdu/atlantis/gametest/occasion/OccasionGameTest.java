package de.waterdu.atlantis.gametest.occasion;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.occasion.Moment;
import de.waterdu.atlantis.occasion.Occasion;
import de.waterdu.atlantis.occasion.OccasionManager;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.level.LocalPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Occasions and their moments on a live server. The server ticks occasions, and occasions live in a global manager.
 * Thus, each test builds its own occasions.
 */
public final class OccasionGameTest {

    private static final String BATCH = "atlantis_occasions";

    private static final int TIMEOUT = 1_000_000;

    /**
     * Prevents instantiation.
     */
    private OccasionGameTest() {}

    /**
     * Checks that building an occasion starts its first moment once, does not start the second moment and registers
     * the occasion with the manager.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void buildingStartsTheFirstMomentOnce(GameTestHelper helper) {
        var firstStarts = new AtomicInteger();
        var secondStarts = new AtomicInteger();

        var occasion = Occasion.builder()
                .newMoment().onStart(__ -> firstStarts.incrementAndGet()).build()
                .newMoment().onStart(__ -> secondStarts.incrementAndGet()).build()
                .build();

        helper.assertValueEqual(firstStarts.get(), 1, "starts of the first moment");
        helper.assertValueEqual(secondStarts.get(), 0, "starts of the second moment");
        helper.assertValueEqual(occasion.momentCount(), 2, "moments");
        helper.assertTrue(OccasionManager.getFor(occasion.uuid()) == occasion, "occasion not registered");
        helper.succeed();
    }

    /**
     * Checks that inserting a moment before other moments changes the ordinals of the later moments to match their
     * positions.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void insertingAMomentUpdatesTheOrdinalsOfLaterMoments(GameTestHelper helper) {
        var occasion = Occasion.builder()
                .newMoment().build()
                .newMoment().build()
                .newMoment().build(1)
                .build();

        for (var i = 0; i < occasion.momentCount(); i++) {
            var moment = occasion.moment(i);
            helper.assertValueEqual(occasion.momentOrdinal(moment), i, "ordinal of the moment at " + i);
        }

        occasion.complete();
        helper.succeed();
    }

    /**
     * Checks that the manager tracks added members, that a player is added only once, and that a removed member moves
     * to the recovery position.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void membersAreTrackedByTheManager(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var reference = PlayerReference.get(player);
        var recovery = position(helper, new BlockPos(1, 2, 1));
        var occasion = Occasion.builder().recoveryPosition(recovery).newMoment().build().build();

        helper.assertValueEqual(occasion.addMembers(player), 1, "added members");
        helper.assertValueEqual(occasion.addMembers(player), 0, "added the same member twice");

        helper.assertTrue(occasion.isMember(player), "not a member");
        helper.assertTrue(OccasionManager.getFor(reference) == occasion, "the manager doesn't know the member's occasion");
        helper.assertTrue(OccasionManager.isIn(reference), "isIn");

        helper.assertTrue(occasion.removeMember(player), "removeMember");
        helper.assertTrue(OccasionManager.getFor(reference) == null, "the manager still has the member's occasion");
        helper.assertFalse(OccasionManager.isIn(reference), "isIn after removal");
        assertAt(helper, player, recovery);
        helper.succeed();
    }

    /**
     * Checks that a member of a queue stays where they are when they are removed, when the queue ends, and when its
     * {@code onComplete} puts them into a match, and that the end of the match still brings them back.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aQueueMovesNobody(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var home = position(helper, new BlockPos(2, 2, 2));
        var arena = position(helper, new BlockPos(3, 2, 3));
        var recovery = position(helper, new BlockPos(1, 2, 1));
        home.teleport(player);
        var queue = Occasion.builder().newMoment().build().build();
        queue.addMembers(player);
        queue.removeMember(player);
        assertAt(helper, player, home);

        queue.addMembers(player);
        queue.complete();
        assertAt(helper, player, home);

        var match = Occasion.builder().recoveryPosition(recovery).newMoment().startPosition(arena).build().build();
        var next = Occasion.builder().onComplete(__ -> {
            match.addMembers(player);
            match.teleportAllToStart();
        }).newMoment().build().build();
        next.addMembers(player);
        next.complete();
        assertAt(helper, player, arena);
        helper.assertTrue(match.isMember(player), "the match has no member");

        match.complete();
        assertAt(helper, player, recovery);
        helper.succeed();
    }

    /**
     * Checks that a player of a match in a tournament goes back to the lobby of the tournament when the match ends, and to the
     * recovery position when the tournament ends.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMatchEndsInTheLobbyOfItsTournament(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var lobby = position(helper, new BlockPos(2, 2, 2));
        var arena = position(helper, new BlockPos(3, 2, 3));
        var recovery = position(helper, new BlockPos(1, 2, 1));
        var tournament = Occasion.builder().recoveryPosition(recovery).newMoment().startPosition(lobby).build().build();
        tournament.addMembers(player);
        tournament.teleportAllToStart();
        var match = Occasion.builder().recoveryPosition(recovery).newMoment().startPosition(arena).build().build();
        match.addMembers(player);
        match.teleportAllToStart();
        assertAt(helper, player, arena);

        match.complete();
        assertAt(helper, player, lobby);

        tournament.complete();
        assertAt(helper, player, recovery);
        helper.succeed();
    }

    /**
     * Checks that a player stays in the match where they stand when a sign-up with a recovery position ends, also if they are in a
     * tournament with a start position too. Several players make the random order of the occasions show a fault.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aSignUpThatEndsKeepsThePlayerInTheirMatch(GameTestHelper helper) {
        var lobby = position(helper, new BlockPos(2, 2, 2));
        var arena = position(helper, new BlockPos(3, 2, 3));
        var recovery = position(helper, new BlockPos(1, 2, 1));
        for (var i = 0; i < 10; i++) {
            var player = GameTestPlayers.mock(helper);
            var tournament = Occasion.builder().newMoment().startPosition(lobby).build().build();
            var match = Occasion.builder().newMoment().startPosition(arena).build().newMoment().build().build();
            for (var occasion : List.of(tournament, match)) {
                occasion.addMembers(player);
                occasion.teleportAllToStart();
            }

            match.incrementMoment();
            var signUp = Occasion.builder().recoveryPosition(recovery).newMoment().build().build();
            signUp.addMembers(player);
            signUp.complete();
            assertAt(helper, player, arena);
            match.complete();
            tournament.complete();
        }

        helper.succeed();
    }

    /**
     * Checks that an {@code onEnd} can start its own moment again, for example for the next round, and that each round starts and
     * ends once.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMomentCanRepeatItself(GameTestHelper helper) {
        var calls = new ArrayList<String>();
        var occasion = Occasion.builder()
                .onComplete(__ -> calls.add("complete"))
                .newMoment().onStart(__ -> calls.add("start")).onEnd(moment -> {
                    calls.add("end");
                    if (calls.size() < 4) {
                        moment.occasion().gotoMoment(0);
                    }
                }).build()
                .build();

        helper.assertFalse(occasion.incrementMoment(), "the occasion completed after the first round");
        helper.assertValueEqual(calls, List.of("start", "end", "start"), "calls after the first round");
        helper.assertTrue(occasion.incrementMoment(), "the occasion goes on after the last round");
        helper.assertValueEqual(calls, List.of("start", "end", "start", "end", "complete"), "calls after the last round");
        helper.succeed();
    }

    /**
     * Checks that members who wait in a moment without a start position stay where they are when the match is called off, and that
     * members whose addon teleported them itself leave the arena, also from a later moment without a start position.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void onlyAMomentThatRanMovesItsMembers(GameTestHelper helper) {
        var home = position(helper, new BlockPos(2, 2, 2));
        var arena = position(helper, new BlockPos(3, 2, 3));
        for (var completes : List.of(true, false)) {
            var player = GameTestPlayers.mock(helper);
            home.teleport(player);
            var calledOff = Occasion.builder().newMoment().build().newMoment().startPosition(arena).build().build();
            calledOff.addMembers(player);
            OccasionGameTest.end(calledOff, player, completes);
            assertAt(helper, player, home);

            var match = Occasion.builder().newMoment().startPosition(arena).build().newMoment().build().build();
            match.addMembers(player);
            arena.teleport(player);
            match.incrementMoment();
            OccasionGameTest.end(match, player, completes);
            var spawn = ServerUtils.spawnPoint().position().getBlockPos();
            helper.assertTrue(player.blockPosition().equals(spawn), "the player is at " + player.blockPosition() + ", not at the spawn " + spawn);
        }

        helper.succeed();
    }

    /**
     * Takes the only member out of an occasion.
     *
     * @param occasion the occasion
     * @param player the member
     * @param completes {@code true} to complete the occasion, {@code false} to remove the member
     */
    private static void end(Occasion occasion, ServerPlayer player, boolean completes) {
        if (completes) {
            occasion.complete();
        } else {
            occasion.removeMember(player);
        }
    }

    /**
     * Checks that every member leaves the arena when the callbacks at the end of an occasion throw.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void membersLeaveWhenTheCallbacksOfTheEndThrow(GameTestHelper helper) {
        var players = List.of(GameTestPlayers.mock(helper), GameTestPlayers.mock(helper));
        var recovery = position(helper, new BlockPos(1, 2, 1));
        var removed = new AtomicInteger();
        var occasion = Occasion.builder()
                .recoveryPosition(recovery)
                .onComplete(__ -> OccasionGameTest.fail("onComplete"))
                .onPlayerRemoved((player, __) -> {
                    removed.incrementAndGet();
                    OccasionGameTest.fail("onPlayerRemoved");
                })
                .newMoment().build()
                .build();
        players.forEach(occasion::addMembers);

        try {
            occasion.complete();
            helper.fail("the exception of onComplete is lost");
        } catch (IllegalStateException e) {
            helper.assertValueEqual(e.getMessage(), "onComplete", "first exception");
        }

        helper.assertValueEqual(removed.get(), 2, "calls of onPlayerRemoved");
        helper.assertValueEqual(countMembers(occasion), 0, "members");
        for (var player : players) {
            helper.assertTrue(OccasionManager.getFor(PlayerReference.get(player)) == null, "the manager still has a member");
            assertAt(helper, player, recovery);
        }

        helper.succeed();
    }

    /**
     * Checks that the callbacks of the end can complete the occasion again, such as an {@code onPlayerRemoved} that ends a match
     * with too few players, and that the occasion completes once then.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void theCallbacksOfTheEndCanCompleteTheOccasion(GameTestHelper helper) {
        var completions = new AtomicInteger();
        var removals = new AtomicInteger();
        var ends = new AtomicInteger();
        for (var increments : List.of(true, false)) {
            var players = List.of(GameTestPlayers.mock(helper), GameTestPlayers.mock(helper));
            var occasion = Occasion.builder()
                    .recoveryPosition(position(helper, new BlockPos(1, 2, 1)))
                    .onComplete(__ -> completions.incrementAndGet())
                    .onPlayerRemoved((player, match) -> {
                        removals.incrementAndGet();
                        if (match.memberCount() < 2) {
                            match.complete();
                        }
                    })
                    .newMoment().onEnd(moment -> {
                        ends.incrementAndGet();
                        moment.occasion().complete();
                    }).build()
                    .build();
            players.forEach(occasion::addMembers);

            if (increments) {
                helper.assertTrue(occasion.incrementMoment(), "the occasion goes on");
            } else {
                occasion.removeMember(players.getFirst());
            }

            occasion.complete();
            helper.assertTrue(occasion.incrementMoment(), "a completed occasion goes on");
            helper.assertTrue(occasion.completed(), "the occasion is not completed");
            helper.assertValueEqual(countMembers(occasion), 0, "members");
        }

        helper.assertValueEqual(ends.get(), 2, "calls of onEnd");
        helper.assertValueEqual(completions.get(), 2, "calls of onComplete");
        helper.assertValueEqual(removals.get(), 4, "calls of onPlayerRemoved");
        helper.succeed();
    }

    /**
     * Checks that an occasion that throws at each tick does not stop the other occasions, whose order is random.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anOccasionThatThrowsDoesNotStopTheOthers(GameTestHelper helper) {
        var throwing = new AtomicBoolean(true);
        var failing = Occasion.builder().onTick((__, ___) -> {
            if (throwing.get()) {
                OccasionGameTest.fail("onTick");
            }
        }).newMoment().build().build();
        var others = Stream.generate(() -> Occasion.builder().newMoment().build().build()).limit(20).toList();
        GameTestWaits.atTheEnd(helper, () -> {
            throwing.set(false);
            failing.complete();
            others.forEach(Occasion::complete);
        });

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(failing.currentTick() >= 5, "the failing occasion does not tick"))
                .thenExecute(() -> {
                    for (var occasion : others) {
                        helper.assertTrue(occasion.currentTick() >= 4, "an occasion stopped at tick " + occasion.currentTick());
                    }
                })
                .thenSucceed();
    }

    /**
     * Checks that the default timeout keeps a member whose client is reconfigured for the dimension type of an arena, and
     * removes them when their connection does not come back.
     *
     * @param helper the GameTest helper
     * @throws ReflectiveOperationException if the connections of the reconfigurations cannot be read
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aReconfiguredMemberStays(GameTestHelper helper) throws ReflectiveOperationException {
        var player = GameTestPlayers.mock(helper);
        var connections = OccasionGameTest.switchedConnections();
        var occasion = Occasion.builder().recoveryPosition(position(helper, new BlockPos(1, 2, 1))).newMoment().build().build();
        occasion.addMembers(player);
        connections.put(player.getUUID(), new Connection(PacketFlow.SERVERBOUND));
        GameTestWaits.atTheEnd(helper, () -> {
            connections.remove(player.getUUID());
            occasion.complete();
        });
        occasion.handleEvent(new PlayerEventPayload.LogOut(player));
        var start = occasion.currentTick();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(occasion.currentTick() >= start + 5, "the occasion does not tick"))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> {
                    helper.assertTrue(occasion.isMember(player), "the reconfigured member was removed");
                    connections.remove(player.getUUID());
                })
                .thenWaitUntil(() -> helper.assertFalse(occasion.isMember(player), "the member that does not come back stays"))
                .thenSucceed();
    }

    /**
     * Gets the connections that a reconfiguration took out of the world.
     *
     * @return the live map, by the UUID of the player
     * @throws ReflectiveOperationException if the field is missing
     */
    @SuppressWarnings("unchecked")
    private static Map<UUID, Connection> switchedConnections() throws ReflectiveOperationException {
        var field = RuntimeDimensionTypes.class.getDeclaredField("SWITCHED");
        field.setAccessible(true);
        return (Map<UUID, Connection>) field.get(null);
    }

    /**
     * Checks that the context of an addon does not keep an occasion that ended.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void theContextOfTheAddonForgetsAnOccasionThatEnded(GameTestHelper helper) {
        var addonId = "occasion_forget_" + UUID.randomUUID().toString().replace('-', '_');
        var occasion = AddonOwnership.runAs(addonId, () -> Occasion.builder().newMoment().build().build());
        helper.assertValueEqual(AddonContext.of(addonId).size(), 1, "undo actions while the occasion runs");

        occasion.complete();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertValueEqual(AddonContext.of(addonId).size(), 0, "undo actions after the end"))
                .thenSucceed();
    }

    /**
     * Throws the exception of a callback that fails.
     *
     * @param message the message of the exception
     */
    private static void fail(String message) {
        throw new IllegalStateException(message);
    }

    /**
     * Checks that the server ticks the occasion and its current moment until the moment exceeds its duration, and that
     * each tick calls the {@code onTick} handlers.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void theServerTicksTheOccasionAndItsMoment(GameTestHelper helper) {
        var occasionTicks = new AtomicInteger();
        var momentTicks = new AtomicInteger();
        var occasion = Occasion.builder()
                .onTick((tick, __) -> occasionTicks.incrementAndGet())
                .newMoment().duration(5).onTick((tick, __) -> momentTicks.incrementAndGet()).build()
                .build();
        var moment = occasion.currentMoment();

        helper.assertFalse(moment.exceededDuration(), "exceeded its duration before ticking");
        helper.succeedWhen(() -> {
            helper.assertTrue(moment.exceededDuration(), "moment did not exceed its duration of 5 ticks");
            helper.assertTrue(occasion.currentTick() >= 5, "occasion ticked " + occasion.currentTick() + " times");
            helper.assertValueEqual(occasionTicks.get(), (int) occasion.currentTick(), "occasion onTick calls");
            helper.assertValueEqual(momentTicks.get(), (int) moment.currentTick(), "moment onTick calls");
        });
    }

    /**
     * Checks that incrementing past the last moment ends it, completes the occasion, removes its members and
     * unregisters it.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void incrementingPastTheLastMomentCompletesTheOccasion(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var ends = new AtomicInteger();
        var completions = new AtomicInteger();
        var occasion = Occasion.builder()
                .recoveryPosition(position(helper, new BlockPos(1, 2, 1)))
                .onComplete(__ -> completions.incrementAndGet())
                .newMoment().onEnd(__ -> ends.incrementAndGet()).build()
                .build();
        occasion.addMembers(player);

        helper.assertTrue(occasion.incrementMoment(), "incrementMoment did not complete the occasion");

        helper.assertTrue(occasion.completed(), "not completed");
        helper.assertValueEqual(ends.get(), 1, "onEnd calls");
        helper.assertValueEqual(completions.get(), 1, "onComplete calls");
        helper.assertValueEqual(occasion.memberCount(), 0, "members after completion");
        helper.assertFalse(OccasionManager.isIn(PlayerReference.get(player)), "player is still in the occasion");
        helper.succeedWhen(() -> helper.assertTrue(OccasionManager.getFor(occasion.uuid()) == null, "completed occasion still registered"));
    }

    /**
     * Checks that completing a repeating occasion resets it to its first moment without members, keeps it registered
     * and lets players join it again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aRepeatingOccasionResetsAndCanBeRejoined(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var occasion = Occasion.builder()
                .repeats()
                .recoveryPosition(position(helper, new BlockPos(1, 2, 1)))
                .newMoment().build()
                .newMoment().build()
                .build();
        occasion.addMembers(player);
        occasion.incrementMoment();

        occasion.complete();

        helper.assertValueEqual(occasion.currentMomentOrdinal(), 0, "moment after a reset");
        helper.assertValueEqual(occasion.memberCount(), 0, "members after a reset");
        helper.assertValueEqual(countMembers(occasion), 0, "members iterated after a reset");

        helper.assertValueEqual(occasion.addMembers(player), 1, "rejoining");
        helper.assertValueEqual(countMembers(occasion), 1, "members iterated after rejoining");
        helper.startSequence()
                .thenIdle(3)
                .thenExecute(() -> helper.assertTrue(OccasionManager.getFor(occasion.uuid()) != null, "repeating occasion was dropped"))
                .thenExecute(occasion::removeAllMembers)
                .thenSucceed();
    }

    /**
     * Checks that a repeating occasion starts its first moment again after it completes, both through
     * {@code incrementMoment} and through {@code complete}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aRepeatingOccasionStartsItsFirstMomentAgain(GameTestHelper helper) {
        var starts = new AtomicInteger();
        var occasion = Occasion.builder()
                .repeats()
                .newMoment().onStart(__ -> starts.incrementAndGet()).build()
                .build();

        helper.assertValueEqual(starts.get(), 1, "starts after building");
        helper.assertTrue(occasion.incrementMoment(), "incrementMoment did not complete the occasion");
        helper.assertValueEqual(starts.get(), 2, "starts after incrementMoment completed the occasion");
        occasion.complete();
        helper.assertValueEqual(starts.get(), 3, "starts after complete");
        helper.assertValueEqual(occasion.currentMomentOrdinal(), 0, "moment after the restart");
        helper.succeed();
    }

    /**
     * Checks that members see the shared and individual boss bars of a moment, and that removed members do not.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void bossBarsShowToMembers(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var occasion = Occasion.builder()
                .recoveryPosition(position(helper, new BlockPos(1, 2, 1)))
                .newMoment().build()
                .build();
        occasion.addMembers(player);
        var moment = occasion.currentMoment();
        var shared = new AtomicReference<ServerBossEvent>();
        var individual = new AtomicReference<ServerBossEvent>();

        moment.updateBossBar(shared::set);
        moment.updateIndividualBossBar(PlayerReference.get(player), individual::set);

        helper.assertTrue(shared.get().getPlayers().contains(player), "member doesn't see the shared boss bar");
        helper.assertTrue(individual.get().getPlayers().contains(player), "member doesn't see their own boss bar");

        occasion.removeMember(player);

        helper.assertFalse(shared.get().getPlayers().contains(player), "removed member still sees the shared boss bar");
        helper.assertFalse(individual.get().getPlayers().contains(player), "removed member still sees their own boss bar");
        helper.succeed();
    }

    /**
     * Checks that a member who logs out is removed after the timeout and moves to the recovery position when they log
     * back in.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMemberWhoLogsOutIsRecoveredWhenTheyLogBackIn(GameTestHelper helper) {
        var profile = new GameProfile(UUID.randomUUID(), "test-mock-player");
        var player = GameTestPlayers.mock(helper, profile);
        var recovery = position(helper, new BlockPos(1, 2, 1));
        var occasion = Occasion.builder()
                .recoveryPosition(recovery)
                .newMoment().timeout(0).build()
                .build();
        occasion.addMembers(player);
        position(helper, new BlockPos(3, 2, 3)).teleport(player);
        var rejoined = new AtomicReference<ServerPlayer>();

        GameTestPlayers.logOut(player);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertValueEqual(occasion.memberCount(), 0, "offline member not removed"))
                .thenExecute(() -> rejoined.set(GameTestPlayers.mock(helper, profile)))
                .thenExecute(() -> assertAt(helper, rejoined.get(), recovery))
                .thenExecute(() -> GameTestPlayers.logOut(rejoined.get()))
                .thenSucceed();
    }

    /**
     * Checks that a member who logs out during a moment with a long timeout is removed by the timeout of the next
     * moment.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void theTimeoutOfTheNextMomentRemovesAMemberWhoLoggedOutBefore(GameTestHelper helper) {
        var profile = new GameProfile(UUID.randomUUID(), "test-mock-player");
        var player = GameTestPlayers.mock(helper, profile);
        var recovery = position(helper, new BlockPos(1, 2, 1));
        var occasion = Occasion.builder()
                .recoveryPosition(recovery)
                .newMoment().timeout(3_600_000L).build()
                .newMoment().timeout(0).build()
                .build();
        occasion.addMembers(player);
        var rejoined = new AtomicReference<ServerPlayer>();

        GameTestPlayers.logOut(player);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> helper.assertValueEqual(occasion.memberCount(), 1, "removed during the long timeout"))
                .thenExecute(occasion::incrementMoment)
                .thenWaitUntil(() -> helper.assertValueEqual(occasion.memberCount(), 0, "offline member not removed by the next moment"))
                .thenExecute(() -> rejoined.set(GameTestPlayers.mock(helper, profile)))
                .thenExecute(() -> GameTestPlayers.logOut(rejoined.get()))
                .thenExecute(occasion::complete)
                .thenSucceed();
    }

    /**
     * Checks that a member who is removed while online moves to the recovery position once, and stays where they are
     * when they log back in.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMemberRemovedWhileOnlineIsNotMovedAgainWhenTheyLogBackIn(GameTestHelper helper) {
        var profile = new GameProfile(UUID.randomUUID(), "test-mock-player");
        var player = GameTestPlayers.mock(helper, profile);
        var recovery = position(helper, new BlockPos(1, 2, 1));
        var elsewhere = position(helper, new BlockPos(3, 2, 3));
        var occasion = Occasion.builder()
                .recoveryPosition(recovery)
                .newMoment().build()
                .build();
        occasion.addMembers(player);

        occasion.removeMember(player);
        assertAt(helper, player, recovery);
        elsewhere.teleport(player);
        GameTestPlayers.logOut(player);
        var rejoined = GameTestPlayers.mock(helper, profile);

        try {
            assertAt(helper, rejoined, elsewhere);
        } finally {
            GameTestPlayers.logOut(rejoined);
        }

        helper.succeed();
    }

    /**
     * Checks that an occasion's {@code LOG_IN} handler runs once for each login of a member.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aLoginHandlerRunsOncePerLogin(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var logins = new AtomicInteger();
        var occasion = Occasion.builder()
                .recoveryPosition(position(helper, new BlockPos(1, 2, 1)))
                .eventHandler(UEvent.LOG_IN, (event, handler) -> logins.incrementAndGet(), PlayerEventPayload::player)
                .newMoment().build()
                .build();
        occasion.addMembers(player);

        Mods.modLoader().event(UEvent.LOG_IN).emit(new PlayerEventPayload.LogIn(player));

        helper.assertValueEqual(logins.get(), 1, "LOG_IN handler calls");
        occasion.complete();
        helper.succeed();
    }

    /**
     * Checks that leaving one occasion keeps the record of a second occasion of the player.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void leavingOneOccasionKeepsTheOther(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var reference = PlayerReference.get(player);
        var first = Occasion.builder().recoveryPosition(position(helper, new BlockPos(1, 2, 1))).newMoment().build().build();
        var second = Occasion.builder().recoveryPosition(position(helper, new BlockPos(1, 2, 1))).newMoment().build().build();
        first.addMembers(player);
        second.addMembers(player);

        first.removeMember(player);

        helper.assertTrue(OccasionManager.getFor(reference) == second, "the record of the second occasion was lost");
        second.complete();
        first.complete();
        helper.succeed();
    }

    /**
     * Checks that inserting a moment before the current moment of a running occasion keeps the current moment.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void insertingAMomentKeepsTheCurrentMoment(GameTestHelper helper) {
        var occasion = Occasion.builder().newMoment().build().newMoment().build().build();
        occasion.incrementMoment();
        var current = occasion.currentMoment();

        occasion.addMoment(0, Moment.create(occasion));

        helper.assertTrue(occasion.currentMoment() == current, "the current moment changed");
        occasion.complete();
        helper.succeed();
    }

    /**
     * Checks that going back to a moment starts it again with a tick count of 0.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void goingBackToAMomentStartsItAgain(GameTestHelper helper) {
        var occasion = Occasion.builder().newMoment().duration(5).build().newMoment().build().build();
        var first = occasion.moment(0);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(first.currentTick() > 5, "the first moment did not tick"))
                .thenExecute(() -> {
                    occasion.gotoMoment(1);
                    occasion.gotoMoment(0);
                    helper.assertValueEqual(first.currentTick(), 0L, "tick of the moment after going back to it");
                    helper.assertFalse(first.exceededDuration(), "the moment is over at once");
                    occasion.complete();
                })
                .thenSucceed();
    }

    /**
     * Checks that the teardown of the addon that built an occasion stops the occasion, and that the event forwarder it
     * added belongs to no addon.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anAddonTeardownStopsItsOccasionsOnly(GameTestHelper helper) {
        var addon = "occasion_addon_" + UUID.randomUUID().toString().substring(0, 8);
        var occasion = AddonOwnership.runAs(addon, () -> Occasion.builder()
                .eventHandler(UEvent.SERVER_TICK_PRE, (event, handler) -> {}, null)
                .newMoment().build()
                .build());

        helper.assertValueEqual(ListenerEvent.countAllOwnedBy(addon), 0, "listeners owned by the addon");

        var detached = AddonContext.detach(addon);
        if (detached != null) {
            detached.teardown();
        }


        helper.assertTrue(OccasionManager.getFor(occasion.uuid()) == null, "the occasion of the addon still runs");
        helper.succeed();
    }

    /**
     * Creates a level position at the center of a block in the test structure.
     *
     * @param helper the GameTest helper
     * @param relative the block position, relative to the test structure
     * @return the level position at the horizontal center of the block
     */
    private static LevelPosition position(GameTestHelper helper, BlockPos relative) {
        var absolute = helper.absolutePos(relative);
        return LevelPosition.of(ConfigurableLevel.of(helper.getLevel()), new LocalPosition(absolute.getX() + 0.5, absolute.getY(), absolute.getZ() + 0.5));
    }

    /**
     * Fails the test if the player is not in the block of the position.
     *
     * @param helper the GameTest helper
     * @param player the player to check
     * @param position the expected position
     */
    private static void assertAt(GameTestHelper helper, ServerPlayer player, LevelPosition position) {
        var target = position.position().getBlockPos();
        helper.assertTrue(player.blockPosition().equals(target), "player is at " + player.blockPosition() + ", not " + target);
    }

    /**
     * Counts the members of the occasion with {@link Occasion#forEachMember}.
     *
     * @param occasion the occasion to count the members of
     * @return the number of members that the occasion iterates over
     */
    private static int countMembers(Occasion occasion) {
        var count = new AtomicInteger();
        occasion.forEachMember(__ -> count.incrementAndGet());
        return count.get();
    }
}

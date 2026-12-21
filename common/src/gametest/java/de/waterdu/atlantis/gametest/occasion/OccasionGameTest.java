package de.waterdu.atlantis.gametest.occasion;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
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
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Occasions and their moments on a live server. The server ticks occasions, and occasions live in a global manager.
 * Thus, each test builds its own occasions.
 */
public final class OccasionGameTest {

    private static final String BATCH = "atlantis_occasions";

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
     * Checks that a member that an occasion moved into its arena goes to the recovery position at the next login after a
     * stop, because the occasion does not run after the start.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aStopSendsAMemberOutOfTheArena(GameTestHelper helper) {
        var recovery = position(helper, new BlockPos(1, 2, 1));
        var arena = position(helper, new BlockPos(3, 2, 3));

        OccasionGameTest.stopAndRejoin(helper, Occasion.builder().recoveryPosition(recovery).newMoment().startPosition(arena), true, recovery);
        helper.succeed();
    }

    /**
     * Checks that a member that the occasion never moved stays where they are after a stop.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aStopLeavesAMemberThatWasNotMoved(GameTestHelper helper) {
        OccasionGameTest.stopAndRejoin(helper, Occasion.builder().newMoment(), true, position(helper, new BlockPos(2, 2, 2)));
        helper.succeed();
    }

    /**
     * Checks that a member who is in the occasion again at the same moment after the start goes to the start position of
     * the moment, not out of the arena.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aStopKeepsAMemberOfAnOccasionThatRunsAgain(GameTestHelper helper) {
        var recovery = position(helper, new BlockPos(1, 2, 1));
        var arena = position(helper, new BlockPos(3, 2, 3));

        OccasionGameTest.stopAndRejoin(helper, Occasion.builder().recoveryPosition(recovery).newMoment().startPosition(arena), false, arena);
        helper.succeed();
    }

    /**
     * Stores the recovery positions of one occasion as a stop of the server does, and checks where its member is after the
     * next login. The occasions of other tests stay as they are.
     *
     * @param helper the GameTest helper
     * @param moment the builder of the only moment of the occasion
     * @param ends {@code true} if the occasion does not run after the start
     * @param expected the position after the login. The member logs out at the block (2, 2, 2).
     */
    private static void stopAndRejoin(GameTestHelper helper, Moment.Builder moment, boolean ends, LevelPosition expected) {
        var profile = new GameProfile(UUID.randomUUID(), "test-mock-player");
        var player = GameTestPlayers.mock(helper, profile);
        var addon = "occasion_stop_" + UUID.randomUUID().toString().substring(0, 8);
        var occasion = AddonOwnership.runAs(addon, () -> moment.timeout(3_600_000L).build().build());
        occasion.addMembers(player);
        position(helper, new BlockPos(2, 2, 2)).teleport(player);

        OccasionManager.storeRecoveries(List.of(occasion));
        GameTestPlayers.logOut(player);
        if (ends) {
            AddonContext.detach(addon).teardown();
        }

        var rejoined = GameTestPlayers.mock(helper, profile);
        try {
            assertAt(helper, rejoined, expected);
        } finally {
            GameTestPlayers.logOut(rejoined);
            if (!ends) {
                AddonContext.detach(addon).teardown();
            }
        }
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

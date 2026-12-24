package de.waterdu.atlantis.gametest.occasion;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.level.runtime.spec.StorageMode;
import de.waterdu.atlantis.occasion.Occasion;
import de.waterdu.atlantis.occasion.OccasionManager;
import de.waterdu.atlantis.occasion.OccasionMark;
import de.waterdu.atlantis.occasion.OccasionType;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * How an occasion of an {@link OccasionType} goes on after a crash of the server and after a teardown of its addon, and where
 * its members are meanwhile. A crash is simulated: the test forgets the occasion and reads its checkpoint from the disk, and
 * puts an earlier save of the player back.
 */
public final class OccasionResumeGameTest {

    private static final String BATCH = "atlantis_occasion_resume";
    private static final int TIMEOUT = 24_000;
    private static final BlockPos ELSEWHERE = new BlockPos(1, 2, 3);
    private static final BlockPos OTHER_ARENA = new BlockPos(3, 2, 1);
    private static final Duration LONG = Duration.ofMinutes(10);
    private static final Duration SHORT = Duration.ofSeconds(1);

    /**
     * Prevents instantiation.
     */
    private OccasionResumeGameTest() {}

    /**
     * Checks a crash with one member: the login puts the player at the recovery position, and at the next tick the fight goes on
     * in the arena with the time that was left and without another {@code onStart}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aMemberWhoComesBackGoesOn(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var occasion = match.fight(member);
        var ticks = new long[1];

        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    occasion.checkpoint();
                    ticks[0] = occasion.currentMoment().currentTick();
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    match.calls.clear();
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    var again = match.occasion(occasion);
                    helper.assertTrue(again.waiting(), "the occasion does not wait");
                    helper.assertTrue(again.currentMoment().currentTick() >= ticks[0], "the time started again");
                    ticks[0] = again.currentMoment().currentTick();
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    var again = match.occasion(occasion);
                    helper.assertValueEqual(again.currentMoment().currentTick(), ticks[0], "time of the fight while the occasion waits");
                    member.logIn();
                    member.assertAt(OccasionMember.RECOVERY);
                    helper.assertTrue(again.waiting(), "the occasion resumed in the login");
                })
                .thenWaitUntil(() -> helper.assertFalse(match.occasion(occasion).waiting(), "the occasion still waits"))
                .thenExecute(() -> {
                    member.assertAt(OccasionMember.ARENA);
                    match.assertCalls("resume at the arena");
                    helper.assertTrue(match.occasion(occasion).currentMoment().currentTick() <= ticks[0] + 2, "the time went on while the occasion waited");
                    match.end(member);
                })
                .thenSucceed();
    }

    /**
     * Checks a member who does not come back: the occasion resumes at the end of the time, and the member goes to the start when
     * they come later, also from a save from before the occasion.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aLateMemberGoesToTheStart(GameTestHelper helper) {
        var match = new Match(helper, SHORT);
        var first = match.member();
        var late = match.member();
        var home = late.save();
        var occasion = match.fight(first, late);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    GameTestPlayers.logOut(first.player);
                    late.crash(home);
                    match.forget(occasion);
                    first.logIn();
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(match.occasion(occasion).waiting(), "the occasion does not wait for the second member");
                    first.assertAt(OccasionMember.RECOVERY);
                })
                .thenWaitUntil(() -> helper.assertFalse(match.occasion(occasion).waiting(), "the occasion still waits"))
                .thenExecute(() -> {
                    first.assertAt(OccasionMember.ARENA);
                    helper.assertTrue(match.occasion(occasion).isMember(late.reference), "the late member was removed");
                    late.logIn();
                    late.assertAt(OccasionMember.ARENA);
                    late.goTo(ELSEWHERE);
                    GameTestPlayers.logOut(late.player);
                    late.logIn();
                    late.assertAt(ELSEWHERE);
                    match.end(first, late);
                })
                .thenSucceed();
    }

    /**
     * Checks an occasion that nobody comes back to: it ends once, and a member who comes later goes to the recovery position, and
     * gets {@code onSentBack} and a text, once.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anOccasionWithoutMembersEnds(GameTestHelper helper) {
        var match = new Match(helper, SHORT);
        var member = match.member();
        var occasion = match.fight(member);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    match.calls.clear();
                })
                .thenWaitUntil(() -> match.assertCalls("abandoned 1"))
                .thenExecute(() -> {
                    helper.assertTrue(OccasionManager.getFor(occasion.uuid()) == null, "the occasion still exists");
                    member.logIn();
                    member.assertAt(OccasionMember.RECOVERY);
                    helper.assertValueEqual(OccasionResumeGameTest.endedTexts(member), 1L, "texts about the end");
                    GameTestPlayers.logOut(member.player);
                    match.assertCalls("abandoned 1", "sent back");
                    member.logIn();
                    member.assertAt(OccasionMember.RECOVERY);
                    helper.assertValueEqual(OccasionResumeGameTest.endedTexts(member), 0L, "texts about the end at the second login");
                    GameTestPlayers.logOut(member.player);
                    match.assertCalls("abandoned 1", "sent back");
                    helper.assertFalse(match.readAgain(occasion), "the checkpoint is still on the disk");
                })
                .thenSucceed();
    }

    /**
     * Checks a member whose save is from before the occasion: they stay at home while the occasion waits, get no mark, and
     * {@code onSentBack} does not run for them when it ends.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSaveFromBeforeTheOccasionStaysAtHome(GameTestHelper helper) {
        var match = new Match(helper, SHORT);
        var member = match.member();
        var other = match.member();
        var home = member.save();
        var occasion = match.fight(member, other);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    GameTestPlayers.logOut(other.player);
                    member.crash(home);
                    match.forget(occasion);
                    match.calls.clear();
                    member.logIn();
                    member.assertAt(OccasionMember.HOME);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertTrue(OccasionMark.read(member.player.saveWithoutId(new CompoundTag())) == null, "the player at home has a mark");
                    GameTestPlayers.logOut(member.player);
                })
                .thenWaitUntil(() -> match.assertCalls("abandoned 2"))
                .thenExecute(() -> member.logInAndAssertAt(OccasionMember.HOME))
                .thenExecute(() -> match.assertCalls("abandoned 2"))
                .thenSucceed();
    }

    /**
     * Checks a relog while the occasion waits: the player keeps the mark and stays where they went, and gets
     * {@code onSentBack} when the occasion ends while they are online.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRelogWhileTheOccasionWaits(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var other = match.member();
        var occasion = match.fight(member, other);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    GameTestPlayers.logOut(other.player);
                    match.crash(occasion, member);
                    match.calls.clear();
                    member.logIn();
                    member.assertAt(OccasionMember.RECOVERY);
                    member.goTo(ELSEWHERE);
                    GameTestPlayers.logOut(member.player);
                    member.logIn();
                    member.assertAt(ELSEWHERE);
                    helper.assertTrue(OccasionMark.read(member.player.saveWithoutId(new CompoundTag())) != null, "the mark is gone");
                    match.unregister();
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertTrue(OccasionManager.getFor(occasion.uuid()) == null, "the occasion still waits without its type");
                    member.assertAt(ELSEWHERE);
                    GameTestPlayers.logOut(member.player);
                })
                .thenSucceed();
    }

    /**
     * Checks a member who came to the recovery position, went away and logged out while the occasion waited: when it ended
     * meanwhile, the login gives them {@code onSentBack} but does not teleport them again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aMemberWhoWaitedIsNotTeleportedAgain(GameTestHelper helper) {
        var match = new Match(helper, SHORT);
        var member = match.member();
        var other = match.member();
        var occasion = match.fight(member, other);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    GameTestPlayers.logOut(other.player);
                    match.crash(occasion, member);
                    match.calls.clear();
                    member.logInAndAssertAt(OccasionMember.RECOVERY);
                    member.logIn();
                    member.goTo(ELSEWHERE);
                    GameTestPlayers.logOut(member.player);
                })
                .thenWaitUntil(() -> match.assertCalls("abandoned 2"))
                .thenExecute(() -> {
                    member.logInAndAssertAt(ELSEWHERE);
                    match.assertCalls("abandoned 2", "sent back");
                })
                .thenSucceed();
    }

    /**
     * Checks a member who waited, went away and logged out, and whom the occasion then removes while they are offline: the entry
     * for the removal does not teleport them to the recovery position again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRemovedMemberWhoWaitedIsNotTeleportedAgain(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var other = match.member();
        var occasion = match.fight(member, other);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    GameTestPlayers.logOut(other.player);
                    match.crash(occasion, member);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    member.logIn();
                    member.goTo(ELSEWHERE);
                    GameTestPlayers.logOut(member.player);
                    match.calls.clear();
                    match.occasion(occasion).removeMember(member.reference);
                    member.logInAndAssertAt(ELSEWHERE);
                    match.assertCalls("sent back");
                })
                .thenSucceed();
    }

    /**
     * Checks a reload that replaces the level of the arena before the occasion resumes: the member, whom the removal of the
     * level sent away, goes to the start position in the new level.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMemberWhoLostTheirLevelGoesToTheStart(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        match.fight(member);
        var nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        match.calls.clear();

        match.unregister();
        LevelPosition.of("minecraft:the_nether", 0.5, nether.getMinBuildHeight() + 64, 0.5).teleport(member.player);
        match.register();

        helper.startSequence()
                .thenWaitUntil(() -> match.assertCalls("resume at the arena"))
                .thenExecute(() -> match.end(member))
                .thenSucceed();
    }

    /**
     * Counts the texts about the end of an occasion that the server sent to a player since the last call.
     *
     * @param member the online player
     * @return the number of texts
     */
    private static long endedTexts(OccasionMember member) {
        return GameTestConnections.sent(member.player).stream()
                .filter(packet -> packet instanceof ClientboundSystemChatPacket chat && chat.content().getString().contains("Your event cannot continue"))
                .count();
    }

    /**
     * Checks a member of an occasion that waits who joins others: a queue changes nothing, also not the mark, and a match
     * takes the player out of the one that waits, calls {@code onSentBack}, and keeps them. The occasion without members then
     * ends.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aMemberWhoJoinsAnotherMatchLeaves(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var other = match.member();
        var occasion = match.fight(member, other);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    GameTestPlayers.logOut(other.player);
                    match.calls.clear();
                    member.logIn();
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    member.build(Occasion.builder().recoveryPosition(OccasionMember.position(helper, ELSEWHERE)).newMoment());
                    helper.assertTrue(match.occasion(occasion).isMember(member.reference), "a queue took the player out of the match");
                    var mark = OccasionMark.read(member.player.saveWithoutId(new CompoundTag()));
                    helper.assertTrue(mark != null && occasion.uuid().equals(mark.occasion()), "the queue replaced the mark of the match");
                    match.assertCalls();
                    member.join(Occasion.builder().recoveryPosition(OccasionMember.position(helper, ELSEWHERE)).newMoment().startPosition(OccasionMember.position(helper, OTHER_ARENA)));
                    helper.assertFalse(match.occasion(occasion).isMember(member.reference), "the player is in two matches");
                    match.assertCalls("sent back");
                    other.logIn();
                })
                .thenWaitUntil(() -> helper.assertFalse(match.occasion(occasion).waiting(), "the occasion waits for a member who left"))
                .thenExecute(() -> {
                    member.assertAt(OTHER_ARENA);
                    other.assertAt(OccasionMember.ARENA);
                    match.end(member, other);
                })
                .thenSucceed();
    }

    /**
     * Checks a player who is in a queue that waits and was in a match without a type at the crash: they go to the recovery
     * position of the match, because the queue has none. The same holds if they were removed from the match while offline.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aQueueThatWaitsDoesNotHideTheRecoveryOfAMatch(GameTestHelper helper) {
        var addon = "occasion_queue_" + UUID.randomUUID().toString().substring(0, 8);
        GameTestWaits.atTheEnd(helper, () -> OccasionMember.tearDown(addon));
        var type = AddonOwnership.runAs(addon, () -> OccasionType.register(addon + ":queue", (builder, data) -> builder.rejoinWindow(LONG).newMoment("queue").onResume(moment -> {}).build()));
        var queue = type.start(new CompoundTag());
        var member = new OccasionMember(helper);
        var removed = new OccasionMember(helper);
        queue.addMembers(member.reference, removed.reference, UUID.randomUUID());
        member.join(member.arena());
        var match = removed.join(removed.arena());

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    GameTestPlayers.logOut(removed.player);
                    match.removeMember(removed.reference);
                    member.crash(member.save());
                    helper.assertTrue(OccasionManager.crash(queue, member.server), "the disk has no checkpoint");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertTrue(OccasionManager.getFor(queue.uuid()).waiting(), "the queue does not wait");
                    member.logInAndAssertAt(OccasionMember.RECOVERY);
                    removed.logInAndAssertAt(OccasionMember.RECOVERY);
                    removed.forget();
                })
                .thenSucceed();
    }

    /**
     * Checks a match that ended after the last save: the player goes to the recovery position and gets {@code onSentBack},
     * because the inventory of that save is from the match.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMatchThatEndedAfterTheSaveSendsBack(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var occasion = match.fight(member);
        var saved = member.save();
        occasion.complete();
        match.calls.clear();
        member.crash(saved);
        helper.assertFalse(match.readAgain(occasion), "a completed occasion is on the disk");

        member.logInAndAssertAt(OccasionMember.RECOVERY);
        match.assertCalls("sent back");
        helper.succeed();
    }

    /**
     * Checks a member whom the timeout removes while they are offline: the login brings them to the recovery position and calls
     * {@code onSentBack}, because their save is from the match.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMemberRemovedWhileOfflineIsSentBack(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var occasion = match.fight(member);
        GameTestPlayers.logOut(member.player);
        occasion.removeMember(member.reference);
        match.calls.clear();

        member.logInAndAssertAt(OccasionMember.RECOVERY);
        match.assertCalls("sent back");
        occasion.complete();
        helper.succeed();
    }

    /**
     * Checks a reinitialize: the occasion resumes at the next tick with its data and a member who is offline. The online member
     * stays where they are in the fight.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aReinitializeResumesAtOnce(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var offline = match.member();
        var occasion = match.fight(member, offline);
        occasion.data().putInt("score", 3);
        GameTestPlayers.logOut(offline.player);
        member.goTo(ELSEWHERE);
        match.calls.clear();

        match.unregister();
        match.register();

        helper.startSequence()
                .thenWaitUntil(() -> match.assertCalls("resume elsewhere"))
                .thenIdle(3)
                .thenExecute(() -> {
                    var again = match.occasion(occasion);
                    helper.assertTrue(again != occasion, "the old occasion still runs");
                    helper.assertValueEqual(again.data().getInt("score"), 3, "score");
                    helper.assertTrue(again.isMember(offline.reference), "the offline member was removed");
                    member.assertAt(ELSEWHERE);
                    offline.logIn();
                    offline.assertAt(OccasionMember.ARENA);
                    match.end(member, offline);
                })
                .thenSucceed();
    }

    /**
     * Checks that a type gives the data of an occasion that runs, that is not built again yet, and that waits, once each, and
     * none after its end.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void theTypeGivesTheOccasionsThatExist(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var occasion = match.fight(member);
        occasion.data().putString("arena", "spawn");
        occasion.checkpoint();
        helper.assertValueEqual(match.arenas(), List.of("spawn"), "arenas while the occasion runs");

        helper.startSequence()
                .thenIdle(3)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    helper.assertTrue(OccasionManager.getFor(occasion.uuid()) == null, "the occasion is built already");
                    helper.assertValueEqual(match.arenas(), List.of("spawn"), "arenas before the occasion is built again");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(match.occasion(occasion).waiting(), "the occasion does not wait");
                    helper.assertValueEqual(match.arenas(), List.of("spawn"), "arenas while the occasion waits");
                    match.occasion(occasion).complete();
                    helper.assertValueEqual(match.arenas(), List.of(), "arenas after the end");
                    match.unregister();
                })
                .thenSucceed();
    }

    /**
     * Checks an unload, and a reload whose setup does not register the type: the occasion ends at the next tick, and the member
     * goes to the recovery position.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anUnloadSendsTheMembersBack(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var occasion = match.fight(member);

        match.unregister();

        helper.startSequence()
                .thenWaitUntil(() -> member.assertAt(OccasionMember.RECOVERY))
                .thenExecute(() -> {
                    helper.assertTrue(OccasionManager.getFor(occasion.uuid()) == null, "the occasion still exists");
                    helper.assertFalse(match.readAgain(occasion), "the checkpoint is still on the disk");
                    GameTestPlayers.logOut(member.player);
                })
                .thenSucceed();
    }

    /**
     * Checks a reinitialize in a moment without {@code onResume}: the occasion ends once, and the member goes to the recovery
     * position with {@code onSentBack}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aReinitializeInAMomentThatCannotResumeEnds(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        match.fight(member).incrementMoment();
        match.calls.clear();

        match.unregister();
        match.register();

        helper.startSequence()
                .thenWaitUntil(() -> member.assertAt(OccasionMember.RECOVERY))
                .thenIdle(2)
                .thenExecute(() -> match.assertCalls("abandoned 1", "sent back"))
                .thenExecute(() -> GameTestPlayers.logOut(member.player))
                .thenSucceed();
    }

    /**
     * Checks a reinitialize while the occasion waits: it goes on to wait, and resumes when the member comes.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aReinitializeWhileTheOccasionWaits(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var occasion = match.fight(member);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    match.calls.clear();
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    match.unregister();
                    match.register();
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(match.occasion(occasion).waiting(), "the occasion does not wait any more");
                    match.assertCalls();
                    member.logIn();
                    member.assertAt(OccasionMember.RECOVERY);
                })
                .thenWaitUntil(() -> match.assertCalls("resume at the arena"))
                .thenExecute(() -> match.end(member))
                .thenSucceed();
    }

    /**
     * Checks an {@code onResume} that throws: the occasion ends, and the member goes from the arena to the recovery position.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anErrorInOnResumeEndsTheOccasion(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var occasion = match.fight(member);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    match.calls.clear();
                    match.resumeFails = true;
                    member.logIn();
                })
                .thenWaitUntil(() -> match.assertCalls("resume at the arena", "abandoned 1", "sent back"))
                .thenExecute(() -> {
                    member.assertAt(OccasionMember.RECOVERY);
                    helper.assertTrue(OccasionManager.getFor(occasion.uuid()) == null, "the occasion still runs");
                    GameTestPlayers.logOut(member.player);
                })
                .thenSucceed();
    }

    /**
     * Checks a second crash a short time after the occasion resumed: it ends, and the member goes to the recovery position.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSecondCrashEndsTheOccasion(GameTestHelper helper) {
        var match = new Match(helper, LONG);
        var member = match.member();
        var occasion = match.fight(member);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    member.logIn();
                })
                .thenWaitUntil(() -> helper.assertFalse(match.occasion(occasion).waiting(), "the occasion still waits"))
                .thenExecute(() -> {
                    match.crash(match.occasion(occasion), member);
                    match.calls.clear();
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    match.assertCalls("abandoned 1");
                    member.logInAndAssertAt(OccasionMember.RECOVERY);
                    match.assertCalls("abandoned 1", "sent back");
                })
                .thenSucceed();
    }

    /**
     * Checks an arena in a transient runtime level that is gone after the crash: the occasion waits until the addon created the
     * level again, and then goes on there.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anArenaLevelThatIsCreatedLater(GameTestHelper helper) {
        var key = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("atlantis", "arena_" + UUID.randomUUID().toString().substring(0, 8)));
        var match = new Match(helper, LONG);
        match.arena = LevelPosition.of(key.location().toString(), 0.5, 64, 0.5);
        var member = match.member();
        var occasion = match.fight(member);
        GameTestWaits.atTheEnd(helper, () -> RuntimeLevels.remove(key));

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    member.logIn();
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(match.occasion(occasion).waiting(), "the occasion resumed without its arena");
                    member.assertAt(OccasionMember.RECOVERY);
                    RuntimeLevels.create(RuntimeLevelSpec.builder(key).generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone").storage(StorageMode.TRANSIENT).build());
                })
                .thenWaitUntil(() -> helper.assertFalse(match.occasion(occasion).waiting(), "the occasion still waits"))
                .thenExecute(() -> {
                    helper.assertValueEqual(member.player.level().dimension(), key, "level of the player");
                    match.end(member);
                })
                .thenSucceed();
    }

    /**
     * Checks an arena level that does not come back: the occasion ends at the end of the time although its member is online.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anArenaLevelThatIsGoneEndsTheOccasion(GameTestHelper helper) {
        var match = new Match(helper, SHORT);
        match.arena = LevelPosition.of("atlantis:gone_arena", 0.5, 64, 0.5);
        var member = match.member();
        var occasion = match.fight(member);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    match.crash(occasion, member);
                    match.calls.clear();
                    member.logIn();
                })
                .thenWaitUntil(() -> match.assertCalls("sent back", "abandoned 1"))
                .thenExecute(() -> {
                    member.assertAt(OccasionMember.RECOVERY);
                    helper.assertTrue(OccasionMark.read(member.player.saveWithoutId(new CompoundTag())) == null, "the mark is still saved");
                    GameTestPlayers.logOut(member.player);
                })
                .thenSucceed();
    }

    /**
     * The type of a test with an addon of its own: a countdown, a fight that can resume and rewards that cannot. It records the
     * callbacks.
     */
    private static final class Match {

        private final GameTestHelper helper;
        private final Duration window;
        private final String addon = "occasion_match_" + UUID.randomUUID().toString().substring(0, 8);
        private final List<String> calls = new ArrayList<>();
        private LevelPosition arena;
        private boolean resumeFails;
        private OccasionType type;

        /**
         * Registers the type, and removes it at the end of the test.
         *
         * @param helper the GameTest helper
         * @param window how long the occasion waits for its members
         */
        private Match(GameTestHelper helper, Duration window) {
            this.helper = helper;
            this.window = window;
            this.arena = OccasionMember.position(helper, OccasionMember.ARENA);
            this.register();
            GameTestWaits.atTheEnd(helper, this::unregister);
        }

        /**
         * Registers the type as the setup of the addon does.
         */
        private void register() {
            this.type = AddonOwnership.runAs(this.addon, () -> OccasionType.register(this.addon + ":match", (builder, data) -> {
                builder.recoveryPosition(OccasionMember.position(this.helper, OccasionMember.RECOVERY)).rejoinWindow(this.window);
                builder.newMoment("countdown").startPosition(this.arena).build();
                builder.newMoment("fight").timeout(OccasionMember.LONG_TIMEOUT).onStart(moment -> this.calls.add("start")).onResume(moment -> {
                    var inArena = new boolean[]{true};
                    moment.occasion().forEachMember(player -> inArena[0] &= player.level().dimension().equals(this.arena.levelKey()) && player.blockPosition().equals(this.arena.position().getBlockPos()), null);
                    this.calls.add(inArena[0] ? "resume at the arena" : "resume elsewhere");
                    if (this.resumeFails) {
                        throw new IllegalStateException("The test lets onResume fail");
                    }
                }).build();
                builder.newMoment("rewards").onStart(moment -> this.calls.add("rewards")).build();
            }).onSentBack(player -> this.calls.add("sent back")).onAbandoned(ended -> this.calls.add("abandoned " + ended.members().size())));
        }

        /**
         * Tears the addon down, which removes the type and discards its occasions.
         */
        private void unregister() {
            OccasionMember.tearDown(this.addon);
        }

        /**
         * @return the arena of each occasion of the type that exists
         */
        private List<String> arenas() {
            return this.type.existing().stream().map(data -> data.getString("arena")).toList();
        }

        /**
         * @return a new player
         */
        private OccasionMember member() {
            return new OccasionMember(this.helper);
        }

        /**
         * Starts an occasion with the members in its second moment.
         *
         * @param members the members
         * @return the occasion
         */
        private Occasion fight(OccasionMember... members) {
            var occasion = this.type.start(new CompoundTag());
            for (var member : members) {
                occasion.addMembers(member.reference);
            }

            occasion.teleportAllToStart();
            occasion.incrementMoment();
            return occasion;
        }

        /**
         * Simulates a crash right after an autosave.
         *
         * @param occasion the occasion
         * @param member the member who is saved
         */
        private void crash(Occasion occasion, OccasionMember member) {
            member.crash(member.save());
            this.forget(occasion);
        }

        /**
         * Forgets the occasion and reads its checkpoint from the disk.
         *
         * @param occasion the occasion
         */
        private void forget(Occasion occasion) {
            this.helper.assertTrue(this.readAgain(occasion), "the disk has no checkpoint");
        }

        /**
         * Forgets the occasion and looks for its checkpoint on the disk.
         *
         * @param occasion the occasion
         * @return {@code true} if there is one
         */
        private boolean readAgain(Occasion occasion) {
            return OccasionManager.crash(occasion, this.helper.getLevel().getServer());
        }

        /**
         * Gets the occasion that Atlantis built again.
         *
         * @param before the occasion from before
         * @return the occasion with the same UUID
         */
        private Occasion occasion(Occasion before) {
            var occasion = OccasionManager.getFor(before.uuid());
            this.helper.assertTrue(occasion != null, "the occasion does not exist");
            return occasion;
        }

        /**
         * Fails the test if other callbacks ran.
         *
         * @param expected the expected callbacks
         */
        private void assertCalls(String... expected) {
            this.helper.assertValueEqual(this.calls, List.of(expected), "callbacks");
        }

        /**
         * Logs the players out and forgets the occasions of the test.
         *
         * @param members the players
         */
        private void end(OccasionMember... members) {
            for (var member : members) {
                GameTestPlayers.logOut(member.player);
                member.forget();
            }

            this.unregister();
        }
    }
}

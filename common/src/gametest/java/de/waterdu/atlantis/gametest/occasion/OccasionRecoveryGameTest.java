package de.waterdu.atlantis.gametest.occasion;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.gametest.level.RuntimeLevelGameTest;
import de.waterdu.atlantis.gametest.level.StoredLevels;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.occasion.Occasion;
import de.waterdu.atlantis.occasion.OccasionMark;
import de.waterdu.atlantis.occasion.OccasionRecovery;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.WorldFiles;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Where the members of an occasion go after a crash or a stop of the server, and after a teardown of the addon that built
 * the occasion. A crash is simulated: the test puts an earlier save of the player back and forgets the occasion.
 */
public final class OccasionRecoveryGameTest {

    private static final String BATCH = "atlantis_occasion_recovery";
    private static final int TIMEOUT = 24_000;
    private static final BlockPos NEW_ARENA = new BlockPos(3, 2, 1);
    private static final BlockPos ELSEWHERE = new BlockPos(1, 2, 3);

    /**
     * Prevents instantiation.
     */
    private OccasionRecoveryGameTest() {}

    /**
     * Checks that a save from before the occasion leaves the player where they were.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aSaveFromBeforeTheOccasionMovesNobody(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var saved = member.save();
        member.join(member.arena());

        member.crash(saved);

        member.logInAndAssertAt(OccasionMember.HOME);
        helper.succeed();
    }

    /**
     * Checks that a member at the time of the crash goes to the recovery position.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMemberAtTheCrashIsRecovered(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());

        member.crash(member.save());

        member.logInAndAssertAt(OccasionMember.RECOVERY);
        helper.succeed();
    }

    /**
     * Checks that a player whose match ended after the last save goes to the recovery position, because the crash put them
     * back into the arena.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMatchThatEndedAfterTheLastSaveIsRecovered(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var occasion = member.join(member.arena());
        var saved = member.save();
        occasion.complete();
        member.goTo(ELSEWHERE);

        member.crash(saved);

        member.logInAndAssertAt(OccasionMember.RECOVERY);
        helper.succeed();
    }

    /**
     * Checks that a save from after the occasion moves nobody.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aSaveFromAfterTheOccasionMovesNobody(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena()).complete();
        member.goTo(ELSEWHERE);

        member.crash(member.save());

        member.logInAndAssertAt(ELSEWHERE);
        helper.succeed();
    }

    /**
     * Checks that the logout at a stop of the server saves the mark, and that the login uses it once.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aStopIsRecoveredOnce(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());
        GameTestPlayers.logOut(member.player);
        member.forget();

        member.logIn();
        member.assertAt(OccasionMember.RECOVERY);
        member.goTo(ELSEWHERE);
        GameTestPlayers.logOut(member.player);

        member.logInAndAssertAt(ELSEWHERE);
        helper.succeed();
    }

    /**
     * Checks that a member without a recovery position goes to the world spawn.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMemberWithoutARecoveryPositionGoesToTheWorldSpawn(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(Occasion.builder().newMoment().startPosition(OccasionMember.position(helper, OccasionMember.ARENA)));

        member.crash(member.save());

        member.logInAndAssertAtSpawn();
        helper.succeed();
    }

    /**
     * Checks that a member that no occasion moved stays where they are.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMemberThatWasNotMovedStays(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(Occasion.builder().newMoment());

        member.crash(member.save());

        member.logInAndAssertAt(OccasionMember.HOME);
        helper.succeed();
    }

    /**
     * Checks that a member who only logs out and in again stays where they are, because the occasion still runs.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aRelogKeepsAMember(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());
        member.goTo(ELSEWHERE);
        GameTestPlayers.logOut(member.player);

        member.logIn();
        member.assertAt(ELSEWHERE);
        GameTestPlayers.logOut(member.player);
        member.forget();
        helper.succeed();
    }

    /**
     * Checks that a player goes to the start of an arena that the addon built again, although it is at another moment.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anArenaThatIsBuiltAgainKeepsThePlayer(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());
        member.crash(member.save());
        var again = Occasion.builder().recoveryPosition(OccasionMember.position(helper, OccasionMember.RECOVERY)).newMoment().build().newMoment().startPosition(OccasionMember.position(helper, NEW_ARENA)).timeout(OccasionMember.LONG_TIMEOUT);
        member.build(again).gotoMoment(1);

        member.logIn();
        member.assertAt(NEW_ARENA);
        GameTestPlayers.logOut(member.player);
        member.forget();
        helper.succeed();
    }

    /**
     * Checks that a queue at the same moment does not keep the player in the arena, that its member stays a member, and that
     * {@code LOG_IN} reaches it after the recovery. Without the event, the timeout of the queue removes the member while
     * they are online.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aQueueDoesNotKeepThePlayerAndSeesTheLogin(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var logins = new AtomicInteger();
        member.join(member.arena());
        var queue = Occasion.builder()
                .eventHandler(UEvent.LOG_IN, (event, occasion) -> logins.incrementAndGet(), PlayerEventPayload::player)
                .newMoment().timeout(0).build()
                .build();
        queue.addMembers(member.player);
        member.crash(member.save());

        member.logIn();
        member.assertAt(OccasionMember.RECOVERY);
        helper.assertValueEqual(logins.get(), 1, "LOG_IN handler calls of the queue");

        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> helper.assertTrue(queue.isMember(member.player), "the queue removed a member who is online"))
                .thenExecute(queue::complete)
                .thenExecute(() -> GameTestPlayers.logOut(member.player))
                .thenSucceed();
    }

    /**
     * Checks that a player whose recovery level is gone goes to the world spawn.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aLevelThatIsGoneGivesTheWorldSpawn(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(Occasion.builder().recoveryPosition(LevelPosition.of("atlantis:gone_lobby", 0, 64, 0)).newMoment().startPosition(OccasionMember.position(helper, OccasionMember.ARENA)));

        member.crash(member.save());

        member.logInAndAssertAtSpawn();
        helper.succeed();
    }

    /**
     * Checks the recovery to a stored persistent level that is not loaded: the player goes to the world spawn once, and stays
     * where they are at the later logins, also when the level is loaded.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aStoredLevelThatIsNotLoadedGivesTheWorldSpawnOnce(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var key = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("atlantis", "stored_lobby_" + UUID.randomUUID().toString().substring(0, 8)));
        member.join(Occasion.builder().recoveryPosition(LevelPosition.of(key.location().toString(), 0.5, 64, 0.5)).newMoment().startPosition(OccasionMember.position(helper, OccasionMember.ARENA)));
        member.crash(member.save());
        StoredLevels.put(key, "atlantis:superflat", null, true);

        try {
            member.logIn();
            member.assertAtSpawn();
            member.goTo(ELSEWHERE);
            GameTestPlayers.logOut(member.player);
            member.logInAndAssertAt(ELSEWHERE);
        } finally {
            StoredLevels.remove(key);
        }

        var created = RuntimeLevels.create(RuntimeLevelSpec.builder(key).generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone").build());
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "the level is not created"))
                .thenExecute(() -> member.logInAndAssertAt(ELSEWHERE))
                .thenExecute(() -> RuntimeLevels.remove(key))
                .thenSucceed();
    }

    /**
     * Checks a recovery whose teleport would reconfigure the player: the player goes to the world spawn, is not reconfigured,
     * and stays where they are at the next login. After a crash before the next save, the login finds the mark again and
     * brings the player to the recovery position, because each login gets every dimension type.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH + "_types", timeoutTicks = TIMEOUT)
    public static void aRecoveryThatNeedsAReconfigurationGoesToTheWorldSpawn(GameTestHelper helper) {
        var id = "occasion_lobby_" + UUID.randomUUID().toString().substring(0, 8);
        var type = ResourceLocation.fromNamespaceAndPath("atlantis", id);
        var key = ResourceKey.create(Registries.DIMENSION, type);
        var settings = Settings.get();
        var previous = settings.isRuntimeDimensionTypesEnabled();
        settings.setRuntimeDimensionTypesEnabled(true);
        GameTestWaits.atTheEnd(helper, () -> settings.setRuntimeDimensionTypesEnabled(previous));
        var member = new OccasionMember(helper);
        var occasion = member.join(Occasion.builder().recoveryPosition(LevelPosition.of(type.toString(), 0.5, 64, 0.5)).newMoment().startPosition(OccasionMember.position(helper, OccasionMember.ARENA)));
        var saved = member.save();
        var overworld = helper.getLevel().registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.OVERWORLD);
        var created = RuntimeDimensionTypes.add(type, overworld).thenCompose(holder -> RuntimeLevels.create(RuntimeLevelSpec.builder(key)
                .generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone")
                .dimensionType(ResourceKey.create(Registries.DIMENSION_TYPE, type))
                .build()
        ));

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "the level is not created"))
                .thenExecute(() -> {
                    occasion.complete();
                    member.assertAtSpawn();
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertFalse(RuntimeDimensionTypes.isReconfiguring(member.reference.uuid()), "the player is reconfigured");
                    member.goTo(ELSEWHERE);
                    GameTestPlayers.logOut(member.player);
                    member.logIn();
                    member.assertAt(ELSEWHERE);

                    member.crash(saved);
                    member.logIn();
                    helper.assertValueEqual(member.player.level().dimension(), key, "level of the player after the crash");
                    member.goTo(ELSEWHERE);
                    GameTestPlayers.logOut(member.player);
                    RuntimeLevels.remove(key);
                    RuntimeLevelGameTest.forgetStoredType(type);
                })
                .thenSucceed();
    }

    /**
     * Checks that a member who was dead at the crash is out of the arena, before and after the respawn.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aDeadMemberIsRecoveredAtTheLogin(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());
        member.player.setHealth(0);
        member.crash(member.save());

        member.logIn();
        helper.assertTrue(member.player.isDeadOrDying(), "the player is not dead after the login");
        member.assertAt(OccasionMember.RECOVERY);

        member.respawn();
        member.assertNotAt(OccasionMember.ARENA);
        GameTestPlayers.logOut(member.player);
        helper.succeed();
    }

    /**
     * Checks that a member who is dead at a teardown of the addon is out of the arena, before and after the respawn.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aDeadMemberIsSentBackAfterATeardown(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());
        member.player.setHealth(0);

        member.forget();

        helper.startSequence()
                .thenWaitUntil(() -> member.assertAt(OccasionMember.RECOVERY))
                .thenExecute(member::respawn)
                .thenExecute(() -> member.assertNotAt(OccasionMember.ARENA))
                .thenExecute(() -> GameTestPlayers.logOut(member.player))
                .thenSucceed();
    }

    /**
     * Checks a player whom two occasions moved: the mark is from the one that they joined last, and when it is gone at the
     * login, the player goes to the start of the other one.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void theOtherOfTwoOccasionsTakesThePlayer(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var first = Occasion.builder().recoveryPosition(OccasionMember.position(helper, OccasionMember.RECOVERY)).newMoment().startPosition(OccasionMember.position(helper, NEW_ARENA)).timeout(OccasionMember.LONG_TIMEOUT).build().build();
        first.addMembers(member.player);
        first.teleportToStart(member.player);
        var second = member.join(member.arena());

        var mark = OccasionMark.read(member.player.saveWithoutId(new CompoundTag()));
        helper.assertValueEqual(mark, new OccasionMark(second.uuid(), OccasionMember.position(helper, OccasionMember.RECOVERY)), "mark of the player");
        member.crash(member.save());

        member.logIn();
        member.assertAt(NEW_ARENA);
        first.complete();
        GameTestPlayers.logOut(member.player);
        helper.succeed();
    }

    /**
     * Checks that a member who is removed while offline goes to the recovery position of that time, not to the older one of
     * the mark.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anEntryComesBeforeTheMark(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var occasion = member.join(member.arena());
        GameTestPlayers.logOut(member.player);
        occasion.setSpecificRecoveryPosition(member.reference, OccasionMember.position(helper, ELSEWHERE));
        occasion.complete();

        member.logInAndAssertAt(ELSEWHERE);
        helper.succeed();
    }

    /**
     * Checks that a member of a queue who logs out stays where they were, also when the queue removes them while they are offline.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aMemberOfAQueueWhoLogsOutStays(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var queue = Occasion.builder().newMoment().timeout(OccasionMember.LONG_TIMEOUT).build().build();
        queue.addMembers(member.player);
        GameTestPlayers.logOut(member.player);
        queue.removeMember(member.reference);
        queue.complete();

        member.logInAndAssertAt(OccasionMember.HOME);
        helper.succeed();
    }

    /**
     * Checks that a player who was removed from a queue while offline stays in the match that still runs, and that the
     * entry of the queue is not used later.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anEntryDoesNotTakeThePlayerOutOfAMatch(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());
        var queue = Occasion.builder().newMoment().timeout(OccasionMember.LONG_TIMEOUT).build().build();
        queue.addMembers(member.player);
        GameTestPlayers.logOut(member.player);
        queue.complete();

        member.logIn();
        member.assertAt(OccasionMember.ARENA);
        member.goTo(ELSEWHERE);
        GameTestPlayers.logOut(member.player);
        member.logInAndAssertAt(ELSEWHERE);
        member.forget();
        helper.succeed();
    }

    /**
     * Checks that a later queue with a recovery position does not hide the match that still runs, so that an entry does not
     * take the player out of the match.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aLaterQueueDoesNotHideAMatch(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());
        member.build(Occasion.builder().recoveryPosition(OccasionMember.position(helper, ELSEWHERE)).newMoment());
        GameTestPlayers.logOut(member.player);
        putEntry(helper, member.reference, -1);

        member.logInAndAssertAt(OccasionMember.ARENA);
        member.forget();
        helper.succeed();
    }

    /**
     * Checks that a player with an entry goes to the start of a match that added them while they were offline.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aPlayerWithAnEntryGoesToTheStartOfAMatch(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        GameTestPlayers.logOut(member.player);
        putEntry(helper, member.reference, -1);
        member.build(member.arena());

        member.logInAndAssertAt(OccasionMember.ARENA);
        member.forget();
        helper.succeed();
    }

    /**
     * Checks that a queue with a recovery position does not keep a player with an entry in the arena, because it has no
     * place for them.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aQueueDoesNotKeepAPlayerWithAnEntry(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var arena = member.join(member.arena());
        member.build(Occasion.builder().recoveryPosition(OccasionMember.position(helper, ELSEWHERE)).newMoment());
        GameTestPlayers.logOut(member.player);
        arena.complete();

        member.logInAndAssertAt(OccasionMember.RECOVERY);
        member.forget();
        helper.succeed();
    }

    /**
     * Checks the entries of an old {@code occasions.json}: one with a moment index leaves the player in an arena that was
     * built again and else recovers them, and one with {@code -1} recovers them.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void oldEntriesStillWork(GameTestHelper helper) {
        var again = new OccasionMember(helper);
        again.join(again.arena());
        GameTestPlayers.logOut(again.player);
        putEntry(helper, again.reference, 2);
        again.logInAndAssertAt(OccasionMember.ARENA);
        again.forget();

        putEntry(helper, again.reference, -1);
        again.logInAndAssertAt(OccasionMember.RECOVERY);

        var stopped = new OccasionMember(helper);
        GameTestPlayers.logOut(stopped.player);
        putEntry(helper, stopped.reference, 2);
        stopped.logInAndAssertAt(OccasionMember.RECOVERY);
        helper.succeed();
    }

    /**
     * Checks that the online members go to the recovery position after a teardown of the addon, for example after an unload.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aTeardownSendsTheMembersBack(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());

        member.forget();

        helper.startSequence()
                .thenWaitUntil(() -> member.assertAt(OccasionMember.RECOVERY))
                .thenExecute(() -> member.goTo(ELSEWHERE))
                .thenIdle(3)
                .thenExecute(() -> member.assertAt(ELSEWHERE))
                .thenExecute(() -> GameTestPlayers.logOut(member.player))
                .thenSucceed();
    }

    /**
     * Checks that an addon that adds its members again in the same step, as the setup of a reinitialize can, keeps them.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aReinitializeThatAddsTheMembersAgainKeepsThem(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());

        member.forget();
        var again = member.build(Occasion.builder().recoveryPosition(OccasionMember.position(helper, OccasionMember.RECOVERY)).newMoment().startPosition(OccasionMember.position(helper, NEW_ARENA)));

        helper.startSequence()
                .thenIdle(3)
                .thenExecute(() -> member.assertAt(NEW_ARENA))
                .thenExecute(() -> helper.assertTrue(again.isMember(member.player), "not a member of the new occasion"))
                .thenExecute(() -> GameTestPlayers.logOut(member.player))
                .thenExecute(member::forget)
                .thenSucceed();
    }

    /**
     * Checks that a player who leaves between the teardown and the next tick has the mark in its data, so that the next
     * login brings them back.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aPlayerWhoLeavesRightAfterATeardownIsRecovered(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        member.join(member.arena());
        member.forget();
        GameTestPlayers.logOut(member.player);

        helper.startSequence()
                .thenIdle(3)
                .thenExecute(() -> member.logInAndAssertAt(OccasionMember.RECOVERY))
                .thenSucceed();
    }

    /**
     * Checks that a player object that never logs in, such as one that a mod makes to edit an offline player, saves the mark
     * again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aCopyOfAnOfflinePlayerKeepsTheMark(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var occasion = member.join(member.arena());
        member.crash(member.save());
        var copy = new ServerPlayer(member.server, helper.getLevel(), member.profile, ClientInformation.createDefault());

        member.server.getPlayerList().load(copy);
        var mark = OccasionMark.read(copy.saveWithoutId(new CompoundTag()));

        helper.assertValueEqual(mark, new OccasionMark(occasion.uuid(), OccasionMember.position(helper, OccasionMember.RECOVERY)), "mark that the copy saves");
        helper.succeed();
    }

    /**
     * Checks that old data that a mod gives to an online player brings back no mark.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void oldDataOfAnOnlinePlayerBringsBackNoMark(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var occasion = member.join(member.arena());
        var old = member.player.saveWithoutId(new CompoundTag());
        occasion.complete();

        member.player.load(old);

        helper.assertTrue(OccasionMark.read(old) != null, "the old data has no mark");
        helper.assertTrue(OccasionMark.read(member.player.saveWithoutId(new CompoundTag())) == null, "the old mark is saved again");
        GameTestPlayers.logOut(member.player);
        helper.succeed();
    }

    /**
     * Checks that a member who respawns still has the mark, although the respawn makes a new player object.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aRespawnKeepsTheMark(GameTestHelper helper) {
        var member = new OccasionMember(helper);
        var occasion = member.join(member.arena());

        member.respawn();

        helper.assertValueEqual(OccasionMark.read(member.player.saveWithoutId(new CompoundTag())), new OccasionMark(occasion.uuid(), OccasionMember.position(helper, OccasionMember.RECOVERY)), "mark after the respawn");
        GameTestPlayers.logOut(member.player);
        member.forget();
        helper.succeed();
    }

    /**
     * Puts an entry for the recovery position into {@code occasions.json}, as an earlier build wrote it, and reads the file
     * again. The entries of other players stay.
     *
     * @param helper the GameTest helper
     * @param reference the player
     * @param number the index of the moment, or {@code -1}
     */
    private static void putEntry(GameTestHelper helper, PlayerReference reference, int number) {
        var server = helper.getLevel().getServer();
        var file = WorldFiles.folder(server).resolve("occasions.json");
        var target = OccasionMember.position(helper, OccasionMember.RECOVERY);
        var entry = """
                {"a": %d, "b": {"level": "%s", "position": {"x": %s, "y": %s, "z": %s, "xRot": 0.0, "yRot": 0.0}}}
                """.formatted(number, target.levelKey().location(), target.x(), target.y(), target.z());
        try {
            var root = Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject() : new JsonObject();
            var entries = root.has("recovery") ? root.getAsJsonObject("recovery") : new JsonObject();
            entries.add(reference.uuid().toString(), JsonParser.parseString(entry));
            root.add("recovery", entries);
            Files.createDirectories(file.getParent());
            Files.writeString(file, root.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        OccasionRecovery.load(server);
    }
}

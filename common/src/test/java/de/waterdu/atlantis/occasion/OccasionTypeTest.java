package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerTickEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.WorldFiles;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the checkpoints of the occasions of an {@link OccasionType}: when they are written, and how an occasion goes on after
 * a stop or a crash of the server. The occasions have no online members here, and an occasion that never had members does not
 * wait for any.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class OccasionTypeTest {

    private static final String KEY = "test_addon:match";
    private static final String ADDON = "test_addon";
    private static final LevelPosition LOBBY = LevelPosition.of("minecraft:overworld", 10, 70, 10);

    private final List<String> calls = new ArrayList<>();
    private MinecraftServer server;

    @TempDir
    private Path world;

    /**
     * Forgets the types, the occasions and the recovery positions of the test.
     */
    @AfterEach
    void clear() {
        this.teardown(ADDON);
        this.teardown("other_addon");
        OccasionManager.onServerStopped();
        OccasionRecovery.unload();
    }

    /**
     * Checks that occasions without a type make no file, also with names and a request to save.
     *
     * @param loader the test mod loader
     */
    @Test
    void anOccasionWithoutATypeWritesNothing(TestModLoader loader) {
        this.start(loader);
        var occasion = Occasion.builder().newMoment("fight").onResume(moment -> {}).build().newMoment().build().build();
        occasion.addMembers(PlayerReference.get(UUID.randomUUID()));
        occasion.checkpoint();

        this.ticks(500);
        occasion.incrementMoment();
        OccasionManager.onServerStopping(this.server);
        occasion.complete();

        assertThat(this.file()).doesNotExist();
    }

    /**
     * Checks that a checkpoint reads as it was written, with the types of the numbers in the data.
     *
     * @param loader the test mod loader
     */
    @Test
    void aCheckpointReadsAsItWasWritten(TestModLoader loader) {
        this.start(loader);
        var first = PlayerReference.get(UUID.randomUUID());
        var second = PlayerReference.get(UUID.randomUUID());
        var data = new CompoundTag();
        data.putString("arena", "it's \"3\"");
        data.putIntArray("score", new int[]{2, 1});
        data.putLong("fee", 5L);
        var occasion = this.register((builder, tag) -> builder.newMoment("fight").onResume(moment -> {}).build()).start(data);
        occasion.addMembers(first, second);
        occasion.setSpecificRecoveryPosition(second, LOBBY);

        this.ticks(3);
        OccasionManager.onServerStopping(this.server);

        assertThat(OccasionCheckpoints.load(this.server)).containsExactly(new OccasionCheckpoint(KEY, occasion.uuid(), "fight", 3, 3, data, List.of(
                new OccasionCheckpoint.Member(first, false, null),
                new OccasionCheckpoint.Member(second, false, LOBBY)
        ), false));
    }

    /**
     * Checks that a change of the members is on the disk at the end of the tick, and that the time and the data follow after at
     * most 200 ticks.
     *
     * @param loader the test mod loader
     */
    @Test
    void membersAreSavedAtTheEndOfTheTickAndTheTimeLater(TestModLoader loader) {
        this.start(loader);
        var occasion = this.register((builder, tag) -> builder.newMoment("fight").build()).start(new CompoundTag());
        this.ticks(1);

        occasion.addMembers(PlayerReference.get(UUID.randomUUID()));
        assertThat(this.onDisk().members()).isEmpty();
        this.ticks(1);
        assertThat(this.onDisk().members()).hasSize(1);

        occasion.data().putInt("score", 1);
        this.ticks(199);
        assertThat(this.onDisk().momentTick()).isEqualTo(2);
        this.ticks(1);
        assertThat(this.onDisk().momentTick()).isEqualTo(202);
        assertThat(this.onDisk().data().getInt("score")).isEqualTo(1);

        occasion.data().putInt("score", 2);
        occasion.checkpoint();
        this.ticks(1);
        assertThat(this.onDisk().data().getInt("score")).isEqualTo(2);
    }

    /**
     * Checks that the disk has the new moment when its {@code onStart} runs, and no checkpoint when {@code onComplete} runs, for
     * each way to change the moment.
     *
     * @param loader the test mod loader
     */
    @Test
    void theDiskIsAheadOfTheCallbacks(TestModLoader loader) {
        this.start(loader);
        var type = this.register((builder, tag) -> builder
                .onComplete(occasion -> this.calls.add("complete " + this.momentsOnDisk()))
                .newMoment("countdown").build()
                .newMoment("fight").onStart(moment -> this.calls.add("fight " + this.momentsOnDisk())).build()
                .newMoment("rewards").onStart(moment -> this.calls.add("rewards " + this.momentsOnDisk())).build()
        );

        var match = type.start(new CompoundTag());
        match.incrementMoment();
        match.gotoMoment(2);
        match.incrementMoment();
        type.start(new CompoundTag()).complete();

        assertThat(this.calls).containsExactly("fight [fight]", "rewards [rewards]", "complete []", "complete []");
    }

    /**
     * Checks that a last moment that completes the occasion in its {@code onStart} runs {@code onComplete} once.
     */
    @Test
    void aMomentThatCompletesTheOccasionCompletesItOnce() {
        var occasion = Occasion.builder()
                .onComplete(completed -> this.calls.add("complete"))
                .newMoment().build()
                .newMoment().onStart(moment -> moment.occasion().complete()).build()
                .build();

        assertThat(occasion.incrementMoment()).isTrue();

        assertThat(this.calls).containsExactly("complete");
    }

    /**
     * Checks that a repeating occasion is on the disk again before its first moment starts again.
     *
     * @param loader the test mod loader
     */
    @Test
    void aRepeatingOccasionIsSavedAgain(TestModLoader loader) {
        this.start(loader);
        var occasion = this.register((builder, tag) -> builder
                .repeats()
                .onComplete(completed -> this.calls.add("complete " + this.momentsOnDisk()))
                .newMoment("fight").onStart(moment -> this.calls.add("fight " + this.momentsOnDisk())).build()
        ).start(new CompoundTag());

        this.ticks(1);
        occasion.complete();

        assertThat(this.calls).containsExactly("fight [fight]", "complete []", "fight [fight]");
    }

    /**
     * Checks that the moment is found by its name although a moment was added before it, that its time goes on, and that only
     * {@code onResume} runs.
     *
     * @param loader the test mod loader
     */
    @Test
    void theMomentGoesOnWhereItWas(TestModLoader loader) {
        this.start(loader);
        this.register(this::match).start(new CompoundTag()).incrementMoment();
        this.ticks(30);
        this.calls.clear();

        this.stop(false);
        this.register((builder, tag) -> this.match(builder.newMoment("warmup").build(), tag));
        this.startAgain();
        this.ticks(1);

        var occasion = this.running();
        assertThat(this.calls).containsExactly("resume fight");
        assertThat(occasion.waiting()).isFalse();
        assertThat(occasion.currentMomentOrdinal()).isEqualTo(2);
        assertThat(occasion.currentMoment().currentTick()).isEqualTo(31);
        assertThat(occasion.currentTick()).isEqualTo(31);
    }

    /**
     * Checks each moment and factory with which an occasion cannot resume: it ends once, before the first tick, and nothing of
     * it is left on the disk.
     *
     * @param loader the test mod loader
     */
    @Test
    void anOccasionThatCannotResumeEnds(TestModLoader loader) {
        this.start(loader);
        var factories = new ArrayList<BiConsumer<Occasion.Builder, CompoundTag>>();
        factories.add((builder, tag) -> builder.newMoment("fight").build());
        factories.add((builder, tag) -> builder.newMoment("renamed").onResume(moment -> {}).build());
        factories.add((builder, tag) -> builder.newMoment().onResume(moment -> {}).build());
        factories.add((builder, tag) -> {
            throw new IllegalStateException("The data is from an older version");
        });

        for (var factory : factories) {
            this.register((builder, tag) -> builder.newMoment("fight").build()).start(new CompoundTag());
            this.stop(false);
            this.register(factory);
            this.calls.clear();
            this.startAgain();

            assertThat(this.calls).containsExactly("abandoned fight []");
            assertThat(this.momentsOnDisk()).isEqualTo("[]");
            this.stop(false);
        }
    }

    /**
     * Checks that a current moment without a name ends the occasion.
     *
     * @param loader the test mod loader
     */
    @Test
    void aMomentWithoutANameEndsTheOccasion(TestModLoader loader) {
        this.start(loader);
        this.register((builder, tag) -> builder.newMoment().onResume(moment -> {}).build()).start(new CompoundTag());
        this.stop(false);

        this.register((builder, tag) -> builder.newMoment().onResume(moment -> {}).build());
        this.startAgain();

        assertThat(this.calls).containsExactly("abandoned null []");
    }

    /**
     * Checks that an occasion waits 2 minutes for a type that is not registered, and resumes if it comes in that time.
     *
     * @param loader the test mod loader
     */
    @Test
    void aMissingTypeHasTwoMinutes(TestModLoader loader) {
        this.start(loader);
        this.register(this::match).start(new CompoundTag()).incrementMoment();
        this.ticks(1);
        this.stop(false);
        this.calls.clear();

        this.startAgain();
        this.ticks(2000);
        assertThat(this.momentsOnDisk()).isEqualTo("[fight]");
        this.register(this::match);
        this.ticks(1);
        assertThat(this.calls).containsExactly("resume fight");

        this.stop(false);
        this.startAgain();
        this.ticks(2400);
        assertThat(this.momentsOnDisk()).isEqualTo("[fight]");
        this.ticks(1);
        assertThat(this.momentsOnDisk()).isEqualTo("[]");
    }

    /**
     * Checks that a crash in the minute after a resume ends the occasion, also if the error stops the server in the normal way,
     * and that a normal stop in that minute, or a crash after it, does not.
     *
     * @param loader the test mod loader
     */
    @Test
    void aSecondCrashEndsTheOccasion(TestModLoader loader) {
        this.start(loader);
        this.register(this::match).start(new CompoundTag()).incrementMoment();
        this.ticks(1);
        this.restart(true);
        assertThat(this.calls).endsWith("resume fight");

        this.restart(false);
        assertThat(this.calls).endsWith("resume fight", "resume fight");

        this.ticks(1200);
        this.restart(true);
        assertThat(this.calls).endsWith("resume fight", "resume fight", "resume fight");

        when(this.server.isRunning()).thenReturn(true);
        this.restart(false);
        assertThat(this.calls).endsWith("resume fight", "abandoned fight []");
        assertThat(this.momentsOnDisk()).isEqualTo("[]");
    }

    /**
     * Checks that the disk tells that an occasion resumed while its factory and its {@code onResume} run, so that neither can
     * stop the server at each start.
     *
     * @param loader the test mod loader
     */
    @Test
    void aFactoryThatStopsTheServerRunsOnce(TestModLoader loader) {
        this.start(loader);
        this.register(this::match).start(new CompoundTag()).incrementMoment();
        this.ticks(1);
        this.stop(false);
        this.calls.clear();

        this.register((builder, tag) -> {
            this.calls.add("factory " + this.onDisk().resumed());
            builder.newMoment("fight").onResume(moment -> this.calls.add("resume " + this.onDisk().resumed())).build();
        });
        this.startAgain();
        assertThat(this.onDisk().resumed()).isFalse();
        this.ticks(1);

        assertThat(this.calls).containsExactly("factory true", "resume true");
    }

    /**
     * Checks an {@code onResume} that completes another occasion that still waits: that one completes, and does not also end as
     * one that cannot resume.
     *
     * @param loader the test mod loader
     */
    @Test
    void anOccasionThatAnotherOneCompletesDoesNotEndAgain(TestModLoader loader) {
        this.start(loader);
        var waits = UUID.randomUUID();
        this.register((builder, tag) -> builder
                .onComplete(occasion -> this.calls.add("complete"))
                .newMoment("fight")
                .onResume(moment -> OccasionManager.getFor(waits).complete())
                .build()
        );
        var member = new OccasionCheckpoint.Member(PlayerReference.get(UUID.randomUUID()), false, null);
        OccasionResumes.add(new OccasionCheckpoint(KEY, UUID.randomUUID(), "fight", 1, 1, new CompoundTag(), List.of(), false));
        OccasionResumes.add(new OccasionCheckpoint(KEY, waits, "fight", 1, 1, new CompoundTag(), List.of(member), false));

        this.ticks(2);

        assertThat(this.calls).containsExactly("complete");
    }

    /**
     * Checks a reload whose setup adds a member of the old occasion to a new one that has a place for them: the old one does not
     * take the member back, also if it never teleported them itself.
     *
     * @param loader the test mod loader
     */
    @Test
    void aMemberWithANewPlaceAfterAReloadLeaves(TestModLoader loader) {
        this.start(loader);
        BiConsumer<Occasion.Builder, CompoundTag> factory = (builder, tag) -> builder.newMoment("fight").startPosition(LOBBY).onResume(moment -> this.calls.add("resume")).build();
        var member = PlayerReference.get(UUID.randomUUID());
        var old = this.register(factory).start(new CompoundTag());
        old.addMembers(member);

        this.register(factory);
        var added = Occasion.builder().newMoment().startPosition(LOBBY).build().build();
        added.addMembers(member);
        this.ticks(1);

        assertThat(OccasionManager.getFor(member)).isSameAs(added);
        assertThat(OccasionManager.getFor(old.uuid())).isNull();
        assertThat(this.calls).containsExactly("abandoned fight []");
    }

    /**
     * Checks that no handler, no logout time and no tick changes an occasion after its state is saved at the stop, so that the
     * file and the players agree at the next start. An occasion without a type still gets the events.
     *
     * @param loader the test mod loader
     */
    @Test
    void theStopIsTheLastThingThatAnOccasionSees(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        var player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(member.uuid());
        BiConsumer<Occasion.Builder, CompoundTag> factory = (builder, tag) -> builder
                .eventHandler(UEvent.LOG_OUT, (event, occasion) -> occasion.removeMember(event.player()), PlayerEventPayload::player)
                .onTick((tick, occasion) -> this.calls.add("tick"))
                .newMoment("fight").onResume(moment -> {}).build();
        var occasion = this.register(factory).start(new CompoundTag());
        occasion.addMembers(member);
        var untyped = Occasion.builder();
        factory.accept(untyped, new CompoundTag());
        var other = untyped.onTick((tick, ticked) -> {}).build();
        other.addMembers(member);

        OccasionManager.onServerStopping(this.server);
        OccasionManager.handleEvent(new PlayerEventPayload.LogOut(player));
        OccasionManager.tick();

        assertThat(occasion.isMember(member)).isTrue();
        assertThat(occasion.logouts).isEmpty();
        assertThat(other.isMember(member)).isFalse();
        assertThat(this.calls).isEmpty();
        assertThat(this.onDisk().member(member)).isNotNull();
    }

    /**
     * Checks a new moment after a normal stop, a short time after the occasion resumed: the next start does not take the stop
     * for a crash.
     *
     * @param loader the test mod loader
     */
    @Test
    void aMomentThatChangesAtTheStopCanResume(TestModLoader loader) {
        this.start(loader);
        this.register(this::match).start(new CompoundTag()).incrementMoment();
        this.ticks(1);
        this.restart(true);
        var occasion = this.running();

        OccasionManager.onServerStopping(this.server);
        occasion.gotoMoment(1);

        assertThat(this.onDisk().resumed()).isFalse();
    }

    /**
     * Checks a stop that did not reach its end, as after an error in single player: the next world still gets checkpoints.
     *
     * @param loader the test mod loader
     */
    @Test
    void aStopWithoutAnEndDoesNotReachTheNextWorld(TestModLoader loader) {
        this.start(loader);
        this.register(this::match).start(new CompoundTag());
        OccasionManager.onServerStopping(this.server);

        OccasionManager.onServerStarting(this.server);
        OccasionManager.onServerStarted();
        OccasionType.find(KEY).start(new CompoundTag()).incrementMoment();

        assertThat(this.momentsOnDisk()).isEqualTo("[fight]");
    }

    /**
     * Checks a write that fails when the occasion completes: Atlantis tries again, so that it does not resume later.
     *
     * @param loader the test mod loader
     * @throws IOException if a file cannot be changed
     */
    @Test
    void aWriteThatFailedIsTriedAgain(TestModLoader loader) throws IOException {
        this.start(loader);
        var occasion = this.register(this::match).start(new CompoundTag());
        this.ticks(1);
        var saved = Files.readString(this.file());
        Files.delete(this.file());
        Files.createDirectories(this.file().resolve("not_empty"));
        occasion.complete();
        Files.delete(this.file().resolve("not_empty"));
        Files.delete(this.file());
        Files.writeString(this.file(), saved);

        this.ticks(200);

        assertThat(this.momentsOnDisk()).isEqualTo("[]");
    }

    /**
     * Checks a first {@code onStart} that throws: the caller gets the error, and nothing of the occasion is left. While it ran,
     * the occasion was on the disk, so that a crash there gives {@code onAbandoned}.
     *
     * @param loader the test mod loader
     */
    @Test
    void aFirstStartThatThrowsLeavesNothing(TestModLoader loader) {
        this.start(loader);
        var member = PlayerReference.get(UUID.randomUUID());
        var type = this.register((builder, tag) -> builder.newMoment("fight").onStart(moment -> {
            moment.occasion().addMembers(member);
            this.calls.add("start " + this.momentsOnDisk());
            throw new IllegalStateException("The arena is gone");
        }).build());

        assertThatIllegalStateException().isThrownBy(() -> type.start(new CompoundTag())).withMessage("The arena is gone");

        assertThat(this.calls).containsExactly("start [fight]");
        assertThat(OccasionManager.getFor(member)).isNull();
        assertThat(this.momentsOnDisk()).isEqualTo("[]");
    }

    /**
     * Checks that what a listener of the addon itself does after the stop is in the file, so that the file and the players agree:
     * a removal of one member or of all, a completion, and a start that throws.
     *
     * @param loader the test mod loader
     */
    @Test
    void aChangeAfterTheStopIsSaved(TestModLoader loader) {
        this.start(loader);
        var fails = new boolean[1];
        var type = this.register((builder, tag) -> builder.newMoment("fight").onStart(moment -> {
            if (fails[0]) {
                throw new IllegalStateException("The arena is gone");
            }
        }).onResume(moment -> {}).build());
        var stays = type.start(new CompoundTag());
        var empty = type.start(new CompoundTag());
        var ends = type.start(new CompoundTag());
        var member = PlayerReference.get(UUID.randomUUID());
        var removed = PlayerReference.get(UUID.randomUUID());
        stays.addMembers(member, removed);
        empty.addMembers(PlayerReference.get(UUID.randomUUID()), PlayerReference.get(UUID.randomUUID()));

        OccasionManager.onServerStopping(this.server);
        stays.removeMember(removed);
        empty.removeAllMembers();
        ends.complete();
        fails[0] = true;
        assertThatIllegalStateException().isThrownBy(() -> type.start(new CompoundTag()));

        var saved = OccasionCheckpoints.load(this.server);
        assertThat(saved).extracting(OccasionCheckpoint::uuid).containsExactlyInAnyOrder(stays.uuid(), empty.uuid());
        assertThat(saved).allSatisfy(checkpoint -> assertThat(checkpoint.members()).extracting(OccasionCheckpoint.Member::player).isEqualTo(checkpoint.uuid().equals(stays.uuid()) ? List.of(member) : List.of()));
    }

    /**
     * Checks a crash in the tick of the start, before the members are saved: the occasion ends with its data, and does not resume
     * without members. One whose first tick ended resumes, also without members.
     *
     * @param loader the test mod loader
     */
    @Test
    void aStartThatDidNotFinishItsTickEnds(TestModLoader loader) {
        this.start(loader);
        BiConsumer<Occasion.Builder, CompoundTag> factory = (builder, tag) -> builder.newMoment("fight").onResume(moment -> this.calls.add("resume")).build();
        this.register(factory).start(new CompoundTag());
        this.stop(true);
        this.register(factory);
        this.startAgain();
        this.ticks(1);
        assertThat(this.calls).containsExactly("abandoned fight []");

        OccasionType.find(KEY).start(new CompoundTag());
        this.ticks(1);
        this.stop(true);
        this.register(factory);
        this.startAgain();
        this.ticks(1);
        assertThat(this.calls).containsExactly("abandoned fight []", "resume");
    }

    /**
     * Checks the tick in which the host of a single-player world leaves, which also tells the server to stop: the timeout of
     * the moment does not remove the host.
     *
     * @param loader the test mod loader
     */
    @Test
    void theHostWhoLeavesStaysAMember(TestModLoader loader) {
        this.start(loader);
        var host = PlayerReference.get(UUID.randomUUID());
        var occasion = this.register(this::match).start(new CompoundTag());
        occasion.addMembers(host);
        occasion.logouts.put(host, 0L);
        var listeners = new OccasionListeners();

        listeners.onTick(new ServerTickEventPayload.Post(this.server));
        assertThat(occasion.isMember(host)).isTrue();

        when(this.server.isRunning()).thenReturn(true);
        listeners.onTick(new ServerTickEventPayload.Post(this.server));
        assertThat(occasion.isMember(host)).isFalse();
    }

    /**
     * Checks that a file that cannot be read is renamed and ends every occasion.
     *
     * @param loader the test mod loader
     * @throws IOException if the file cannot be written
     */
    @Test
    void aFileThatCannotBeReadIsRenamed(TestModLoader loader) throws IOException {
        this.start(loader);
        Files.createDirectories(this.file().getParent());
        Files.writeString(this.file(), "{\"occasions\": [{\"type\": \"" + KEY + "\"}]}");

        this.startAgain();

        assertThat(this.file()).doesNotExist();
        try (var files = Files.list(this.file().getParent())) {
            assertThat(files.map(path -> path.getFileName().toString())).singleElement().asString().startsWith("occasion_checkpoints.json.broken-");
        }
    }

    /**
     * Checks that a key belongs to the addon whose ID it starts with, that it is registered once, and that a teardown makes it
     * free.
     */
    @Test
    void aKeyBelongsToOneAddonUntilItsTeardown() {
        var type = this.register(this::match);

        assertThatIllegalArgumentException().isThrownBy(() -> AddonOwnership.runAs("other_addon", () -> OccasionType.register(KEY, this::match))).withMessageContaining("must start with other_addon:");
        assertThatIllegalStateException().isThrownBy(() -> AddonOwnership.runAs(ADDON, () -> OccasionType.register(KEY, this::match))).withMessageContaining("the addon test_addon");
        this.teardown("other_addon");
        assertThat(OccasionType.find(KEY)).isSameAs(type);

        this.teardown(ADDON);
        assertThatIllegalStateException().isThrownBy(() -> type.start(new CompoundTag())).withMessageContaining("not registered any more");
        assertThat(this.register(this::match)).isNotSameAs(type);
    }

    /**
     * Checks the errors for mistakes in a definition.
     */
    @Test
    void mistakesInADefinitionThrow() {
        for (var key : new String[]{"match", ":match", "My Addon:match"}) {
            assertThatIllegalArgumentException().as(key).isThrownBy(() -> OccasionType.register(key, this::match));
        }

        var builds = this.register((builder, tag) -> builder.newMoment("fight").build().build());
        assertThatIllegalStateException().isThrownBy(() -> builds.start(new CompoundTag())).withMessageContaining("must not build");
        assertThatIllegalArgumentException().isThrownBy(() -> Occasion.builder().newMoment("fight").build().newMoment("fight").build());
        assertThatIllegalArgumentException().isThrownBy(() -> Occasion.builder().rejoinWindow(Duration.ofSeconds(-1)));
    }

    /**
     * Checks that the occasion has its own copy of the data, so that one tag can start two occasions.
     */
    @Test
    void theOccasionHasItsOwnData() {
        var type = this.register((builder, tag) -> builder.eventHandler(UEvent.SERVER_STARTED, (event, occasion) -> {}).newMoment("fight").build());
        var data = new CompoundTag();
        var first = type.start(data);

        first.data().putInt("score", 1);

        assertThat(data.isEmpty()).isTrue();
        assertThat(type.start(data).data().isEmpty()).isTrue();
    }

    /**
     * Adds a countdown without {@code onResume} and a fight with one.
     *
     * @param builder the builder
     * @param data the data of the occasion
     */
    private void match(Occasion.Builder builder, CompoundTag data) {
        builder.newMoment("countdown").onStart(moment -> this.calls.add("start countdown")).build();
        builder.newMoment("fight").onStart(moment -> this.calls.add("start fight")).onResume(moment -> this.calls.add("resume fight")).build();
    }

    /**
     * Registers the type of the test as the addon {@link #ADDON}, and removes an earlier one.
     *
     * @param factory the factory
     * @return the type
     */
    private OccasionType register(BiConsumer<Occasion.Builder, CompoundTag> factory) {
        this.teardown(ADDON);
        return AddonOwnership.runAs(ADDON, () -> OccasionType.register(KEY, factory)).onAbandoned(ended -> this.calls.add("abandoned " + ended.moment() + " " + ended.members()));
    }

    /**
     * Tears an addon down.
     *
     * @param addon the ID of the addon
     */
    private void teardown(String addon) {
        var context = AddonContext.detach(addon);
        if (context != null) {
            context.teardown();
        }
    }

    /**
     * Ticks the occasions.
     *
     * @param count the number of ticks
     */
    private void ticks(int count) {
        for (var i = 0; i < count; i++) {
            OccasionManager.tick();
            OccasionCheckpoints.tick();
        }
    }

    /**
     * Stops the server and removes the type.
     *
     * @param killed {@code true} if the process is killed, so that nothing is saved
     */
    private void stop(boolean killed) {
        if (!killed) {
            OccasionManager.onServerStopping(this.server);
        }

        OccasionManager.onServerStopped();
        this.teardown(ADDON);
    }

    /**
     * Starts the server again in the same world.
     */
    private void startAgain() {
        OccasionManager.onServerStarting(this.server);
        OccasionManager.onServerStarted();
    }

    /**
     * Stops the server, starts it again with the type of {@link #match}, and lets one tick run.
     *
     * @param killed {@code true} if the process is killed, so that nothing is saved
     */
    private void restart(boolean killed) {
        this.stop(killed);
        this.register(this::match);
        this.startAgain();
        this.ticks(1);
    }

    /**
     * @return the only occasion that runs
     */
    private Occasion running() {
        return OccasionManager.getFor(this.onDisk().uuid());
    }

    /**
     * @return the names of the moments of the checkpoints on the disk
     */
    private String momentsOnDisk() {
        return this.file().toFile().exists() ? this.read().stream().map(OccasionCheckpoint::moment).toList().toString() : "[]";
    }

    /**
     * @return the only checkpoint on the disk
     */
    private OccasionCheckpoint onDisk() {
        assertThat(this.read()).hasSize(1);
        return this.read().getFirst();
    }

    /**
     * Reads the file without a change of the state of {@link OccasionCheckpoints}.
     *
     * @return the checkpoints on the disk
     */
    private List<OccasionCheckpoint> read() {
        return WorldFiles.read(this.server, OccasionCheckpoints.FILE_NAME, OccasionCheckpoints.Content.class, () -> new OccasionCheckpoints.Content(List.of())).occasions();
    }

    /**
     * @return the file with the checkpoints
     */
    private Path file() {
        return WorldFiles.folder(this.world).resolve(OccasionCheckpoints.FILE_NAME);
    }

    /**
     * Gives the loader a server with an overworld and the folder of the test.
     *
     * @param loader the test mod loader
     */
    private void start(TestModLoader loader) {
        var overworld = mock(ServerLevel.class);
        when(overworld.dimension()).thenReturn(Level.OVERWORLD);
        when(overworld.getSharedSpawnPos()).thenReturn(BlockPos.ZERO);
        this.server = mock(MinecraftServer.class);
        when(this.server.isSameThread()).thenReturn(true);
        when(this.server.getPlayerList()).thenReturn(mock(PlayerList.class));
        when(this.server.overworld()).thenReturn(overworld);
        when(this.server.getWorldPath(LevelResource.ROOT)).thenReturn(this.world);
        loader.server(this.server);
    }
}

package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.MockServers;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests what {@link RuntimeLevels} finishes and fails when the server stops. The mock server never runs its queue, as a
 * server that stops before it reaches a queued operation.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class RuntimeLevelsStopTest {

    /**
     * Forgets a stop of the server in an earlier test, which only the start of the next server resets.
     *
     * @throws ReflectiveOperationException if the field cannot be set
     */
    @BeforeEach
    void start() throws ReflectiveOperationException {
        var field = RuntimeLevels.class.getDeclaredField("stopping");
        field.setAccessible(true);
        field.setBoolean(null, false);
    }

    /**
     * Forgets the operations of the test.
     */
    @AfterEach
    void stop() {
        RuntimeLevels.onServerStopped();
    }

    /**
     * Checks that a creation, a removal and an evacuation that still wait in the queue fail when the server stopped.
     *
     * @param loader the test loader
     */
    @Test
    void queuedOperationsFailWhenTheServerStopped(TestModLoader loader) {
        var server = MockServers.executingInline();
        when(server.isRunning()).thenReturn(true);
        loader.server(server);
        var spec = RuntimeLevelSpec.builder("test", "queued").generator(AtlantisLevelRegistry.VOID_CHUNK_GENERATOR).build();
        List<CompletableFuture<?>> operations = List.of(RuntimeLevels.create(spec), RuntimeLevels.remove(spec.key()), RuntimeLevels.evacuate(spec.key()));

        assertThat(operations).noneMatch(CompletableFuture::isDone);

        RuntimeLevels.onServerStopped();

        assertThat(operations).allMatch(CompletableFuture::isDone);
        assertThat(operations).allSatisfy(operation -> assertThat(operation.handle((result, error) -> error).join())
                .isInstanceOfSatisfying(RuntimeLevelException.class, error -> assertThat(error.reason()).isEqualTo(RuntimeLevelException.Reason.SERVER_STOPPING)));
    }

    /**
     * Checks that a move to the trash that waits behind other file work runs when the server stops, and runs once.
     *
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    @Timeout(60)
    void aWaitingTrashMoveRunsAtTheStop() throws InterruptedException {
        var server = MockServers.executingInline();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        var moves = new AtomicInteger();
        var thread = new AtomicReference<Thread>();
        RuntimeLevelsStopTest.onFileThread(() -> {
            started.countDown();
            RuntimeLevelsStopTest.await(release);
        });
        started.await();
        RuntimeLevels.runTrashMove(server, () -> {
            moves.incrementAndGet();
            thread.set(Thread.currentThread());
        });

        var waiting = moves.get();

        RuntimeLevels.finishTrashMoves();
        var finished = moves.get();
        release.countDown();

        assertThat(waiting).isZero();
        assertThat(finished).isEqualTo(1);
        assertThat(thread).hasValue(Thread.currentThread());

        RuntimeLevelsStopTest.onFileThread(done::countDown);
        done.await();

        assertThat(moves).hasValue(1);
    }

    /**
     * Checks that the stop waits for a move to the trash that already runs. The move ends only when the stop waits.
     *
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    @Timeout(60)
    void theStopWaitsForARunningTrashMove() throws InterruptedException {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var moves = new AtomicInteger();
        RuntimeLevels.runTrashMove(MockServers.executingInline(), () -> {
            started.countDown();
            RuntimeLevelsStopTest.await(release);
            moves.incrementAndGet();
        });
        started.await();
        var stop = Thread.currentThread();
        var returned = new AtomicBoolean();
        var releaser = new Thread(() -> {
            while (stop.getState() != Thread.State.WAITING && !returned.get()) {
                Thread.onSpinWait();
            }

            release.countDown();
        });
        releaser.start();

        RuntimeLevels.finishTrashMoves();
        var finished = moves.get();
        returned.set(true);
        releaser.join();

        assertThat(finished).isEqualTo(1);
    }

    /**
     * Checks that file work of a world that stopped does not go on when the next world starts in the same process.
     *
     * @throws ReflectiveOperationException if the stop cannot be reset
     */
    @Test
    void fileWorkEndsAtTheStopAndStaysEnded() throws ReflectiveOperationException {
        var goOn = RuntimeLevels.untilTheStop();
        assertThat(goOn.getAsBoolean()).isTrue();

        RuntimeLevels.onServerStopping(MockServers.executingInline());
        assertThat(goOn.getAsBoolean()).isFalse();

        this.start();

        assertThat(goOn.getAsBoolean()).isFalse();
        assertThat(RuntimeLevels.untilTheStop().getAsBoolean()).isTrue();
    }

    /**
     * Checks that the copy of a loaded level ends at the stop and stays ended when the next world starts, and that it ends
     * when the runtime level that it reads is removed.
     *
     * @throws ReflectiveOperationException if the stop cannot be reset
     */
    @Test
    void aLiveCopyEndsWithItsLevel() throws ReflectiveOperationException {
        var level = mock(ServerLevel.class);
        var runtime = mock(RuntimeLevel.class);
        when(runtime.level()).thenReturn(level);
        var ofWorld = RuntimeLevels.whileLoaded(level, null);
        var ofRuntime = RuntimeLevels.whileLoaded(level, runtime);

        assertThat(ofWorld.getAsBoolean()).isTrue();
        assertThat(ofRuntime.getAsBoolean()).isTrue();

        when(runtime.level()).thenReturn(null);
        assertThat(ofWorld.getAsBoolean()).isTrue();
        assertThat(ofRuntime.getAsBoolean()).isFalse();

        RuntimeLevels.onServerStopping(MockServers.executingInline());
        assertThat(ofWorld.getAsBoolean()).isFalse();

        this.start();
        assertThat(ofWorld.getAsBoolean()).isFalse();
    }

    /**
     * Checks that a purge that still waits for the file thread at the stop deletes nothing after the next start.
     *
     * @param loader the test loader
     * @param world the world folder
     * @throws ReflectiveOperationException if the stop cannot be reset
     * @throws IOException if a folder cannot be created
     */
    @Test
    @Timeout(60)
    void aWaitingPurgeEndsWithItsWorld(TestModLoader loader, @TempDir Path world) throws ReflectiveOperationException, IOException {
        var server = MockServers.executingInline();
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(world);
        loader.server(server);
        var trashed = Files.createDirectories(RuntimeLevels.trashRoot(server).resolve("test/arena-20261222-101112-0a1b2c3d"));
        Files.writeString(trashed.resolve("notes.txt"), "kept");
        var release = new CountDownLatch(1);
        RuntimeLevelsStopTest.onFileThread(() -> RuntimeLevelsStopTest.await(release));
        var purge = RuntimeLevels.emptyTrash();

        RuntimeLevels.onServerStopping(server);
        this.start();
        release.countDown();

        assertThat(purge.join().deleted()).isZero();
        assertThat(trashed.resolve("notes.txt")).exists();
        assertThat(RuntimeLevels.emptyTrash().join().deleted()).isEqualTo(1);
    }

    /**
     * Checks that a purge that is requested while the server stops, or after the stop, deletes nothing after the next
     * start.
     *
     * @param loader the test loader
     * @param world the world folder
     * @throws ReflectiveOperationException if the stop cannot be reset
     * @throws IOException if a folder cannot be created
     */
    @Test
    @Timeout(60)
    void aPurgeAtTheStopDoesNotGoOnInTheNextWorld(TestModLoader loader, @TempDir Path world) throws ReflectiveOperationException, IOException {
        var server = MockServers.executingInline();
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(world);
        loader.server(server);
        var trashed = Files.createDirectories(RuntimeLevels.trashRoot(server).resolve("test/arena-20261222-101112-0a1b2c3d"));
        Files.writeString(trashed.resolve("notes.txt"), "kept");
        var release = new CountDownLatch(1);
        RuntimeLevelsStopTest.onFileThread(() -> RuntimeLevelsStopTest.await(release));

        RuntimeLevels.onServerStopping(server);
        var whileStopping = RuntimeLevels.emptyTrash();
        RuntimeLevels.onServerStopped();
        var afterTheStop = RuntimeLevels.emptyTrash();
        this.start();
        release.countDown();

        assertThat(whileStopping.join().deleted()).isZero();
        assertThat(afterTheStop.join().deleted()).isZero();
        assertThat(trashed.resolve("notes.txt")).exists();
    }

    /**
     * Runs a task on the file thread of the runtime levels.
     *
     * @param task the task
     */
    private static void onFileThread(Runnable task) {
        try {
            var field = RuntimeLevels.class.getDeclaredField("IO");
            field.setAccessible(true);
            ((ExecutorService) field.get(null)).execute(task);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Waits for a latch.
     *
     * @param latch the latch
     */
    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

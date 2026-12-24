package de.waterdu.atlantis.network.internal.frame;

import net.minecraft.network.protocol.PacketFlow;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the attachments of {@link ConnectionFrames} and their close.
 */
class ConnectionFramesTest {

    private static final int ROUNDS = 2_000;

    /**
     * Checks that the close closes each attachment once, removes them, and that a second close does nothing.
     */
    @Test
    void theCloseClosesEachAttachmentOnce() {
        var state = new ConnectionFrames(PacketFlow.SERVERBOUND);
        var first = state.attachment(First.class, First::new);
        var second = state.attachment(Second.class, Second::new);

        state.close();
        state.close();

        assertThat(first.closes).hasValue(1);
        assertThat(second.closes).hasValue(1);
        assertThat(state.closed()).isTrue();
        assertThat(state.attached(First.class)).isNull();
    }

    /**
     * Checks that an attachment asked for after the close is made, closed at once and not kept.
     */
    @Test
    void anAttachmentAfterTheCloseIsClosedAtOnceAndNotKept() {
        var state = new ConnectionFrames(PacketFlow.SERVERBOUND);
        state.close();

        var late = state.attachment(First.class, First::new);

        assertThat(late.closes).hasValue(1);
        assertThat(state.attached(First.class)).isNull();
    }

    /**
     * Checks that attachments that another thread adds while the state closes are all closed: none is added after
     * the close and left open.
     *
     * @throws InterruptedException if the test thread is interrupted
     */
    @Test
    void attachmentsAddedDuringTheCloseAreAllClosed() throws InterruptedException {
        var made = new CopyOnWriteArrayList<Counting>();
        List<Function<ConnectionFrames, Counting>> adds = List.of(
                it -> it.attachment(First.class, First::new),
                it -> it.attachment(Second.class, Second::new),
                it -> it.attachment(Third.class, Third::new)
        );
        for (var round = 0; round < ROUNDS; round++) {
            var state = new ConnectionFrames(PacketFlow.SERVERBOUND);
            var start = new CountDownLatch(1);
            var adder = new Thread(() -> {
                ConnectionFramesTest.await(start);
                for (var add : adds) {
                    made.add(add.apply(state));
                }
            });
            adder.start();
            start.countDown();
            state.close();
            adder.join();
        }

        assertThat(made).hasSize(ROUNDS * 3).allSatisfy(attachment -> assertThat(attachment.closes).hasValue(1));
    }

    /**
     * Checks that the sent-frame count starts at 0, grows by each frame that {@code sendAll} hands to its sender, and
     * does not change for an empty unit.
     */
    @Test
    void sentFramesCountsEveryFrameHandedToTheSender() {
        var state = new ConnectionFrames(PacketFlow.CLIENTBOUND);
        var sink = new ArrayList<byte[]>();

        assertThat(state.sentFrames()).isZero();

        state.sendAll(List.of(new byte[]{1}, new byte[]{2}, new byte[]{3}), sink::add);

        assertThat(state.sentFrames()).isEqualTo(3);
        assertThat(sink).hasSize(3);

        state.sendAll(List.of(), sink::add);

        assertThat(state.sentFrames()).isEqualTo(3);
    }

    /**
     * Checks that a frame counts also if its sender throws, and that the frames after it do not go to the sender.
     */
    @Test
    void aFrameCountsAlsoIfTheSenderThrows() {
        var state = new ConnectionFrames(PacketFlow.CLIENTBOUND);
        var error = new IllegalStateException("test");

        assertThatThrownBy(() -> state.sendAll(List.of(new byte[]{1}, new byte[]{2}), frame -> {
            throw error;
        })).isSameAs(error);

        assertThat(state.sentFrames()).isEqualTo(1);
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

    /**
     * An attachment that counts its closes.
     */
    private abstract static class Counting implements AutoCloseable {

        final AtomicInteger closes = new AtomicInteger();

        /**
         * Counts the close.
         */
        @Override
        public void close() {
            this.closes.incrementAndGet();
        }
    }

    /**
     * The first attachment type.
     */
    private static final class First extends Counting {}

    /**
     * The second attachment type.
     */
    private static final class Second extends Counting {}

    /**
     * The third attachment type.
     */
    private static final class Third extends Counting {}
}

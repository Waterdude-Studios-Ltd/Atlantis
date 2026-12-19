package de.waterdu.atlantis.mod.wrapper.modloader.event;

import de.waterdu.atlantis.mod.impl.common.event.Cancellable;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.world.InteractionResult;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the listener order, cancellation and registration of {@link ListenerEvent}.
 */
class ListenerEventTest {

    /**
     * Creates an event key with a random path, so that each test gets its own event.
     *
     * @param <P> the payload type of the event
     * @return a new key in the {@code atlantis_test} namespace
     */
    private static <P extends EventPayload> Key<UEvent<P>> freshKey() {
        return Key.of("atlantis_test", "event/" + UUID.randomUUID());
    }

    /**
     * Removes the listeners, addon contexts, owners and restart marks that a test made.
     */
    @AfterEach
    void clearAddonState() {
        List.of("addon_a", "addon_b", "addon_c", "addon_r", "addon_t").forEach(ListenerEvent::unlistenAll);
        AddonContext.clearForTesting();
        AddonOwnership.clearForTesting();
        AddonRegistries.clearForTesting();
    }

    /**
     * Checks that {@link ListenerEvent#unlisten(String)} removes only the listeners of the addon.
     */
    @Test
    void unlistenRemovesOnlyListenersOfTheAddon() {
        Key<UEvent<Plain>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(__ -> pass(order, "atlantis"));
        AddonOwnership.runAs("addon_a", () -> event.listen(__ -> pass(order, "a")));
        AddonOwnership.runAs("addon_b", () -> event.listen(__ -> pass(order, "b")));

        assertThat(event.countOwnedBy("addon_a")).isEqualTo(1);
        assertThat(event.unlisten("addon_a")).isEqualTo(1);
        event.emit(new Plain(key));

        assertThat(order).containsExactly("atlantis", "b");
        assertThat(event.countOwnedBy("addon_a")).isZero();
    }

    /**
     * Checks that {@link ListenerEvent#emitTo(String, EventPayload)} calls only the listeners of the addon, in priority
     * order.
     */
    @Test
    void emitToCallsOnlyListenersOfTheAddon() {
        Key<UEvent<Plain>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(UEvent.Priority.HIGHEST, __ -> pass(order, "atlantis"));
        AddonOwnership.runAs("addon_a", () -> {
            event.listen(UEvent.Priority.LOW, __ -> pass(order, "a-low"));
            event.listen(UEvent.Priority.HIGH, __ -> pass(order, "a-high"));
        });
        AddonOwnership.runAs("addon_b", () -> event.listen(__ -> pass(order, "b")));

        event.emitTo("addon_a", new Plain(key));

        assertThat(order).containsExactly("a-high", "a-low");
    }

    /**
     * Checks that the teardown of the {@link AddonContext} of an addon removes its listeners from every event.
     */
    @Test
    void teardownRemovesListenersOfTheAddon() {
        Key<UEvent<Plain>> first = freshKey();
        Key<UEvent<Plain>> second = freshKey();
        var order = new ArrayList<String>();
        AddonOwnership.runAs("addon_a", () -> {
            ListenerEvent.of(first).listen(__ -> pass(order, "first"));
            ListenerEvent.of(second).listen(__ -> pass(order, "second"));
        });

        assertThat(ListenerEvent.countAllOwnedBy("addon_a")).isEqualTo(2);
        assertThat(AddonContext.of("addon_a").teardown()).isZero();
        ListenerEvent.of(first).emit(new Plain(first));
        ListenerEvent.of(second).emit(new Plain(second));

        assertThat(order).isEmpty();
        assertThat(ListenerEvent.countAllOwnedBy("addon_a")).isZero();
    }

    /**
     * Checks that {@link ListenerEvent#unlistenAll(String)} removes the listeners of the addon from every event.
     */
    @Test
    void unlistenAllRemovesListenersFromEveryEvent() {
        Key<UEvent<Plain>> first = freshKey();
        Key<UEvent<Plain>> second = freshKey();
        AddonOwnership.runAs("addon_c", () -> {
            ListenerEvent.of(first).listen(__ -> InteractionResult.PASS);
            ListenerEvent.of(second).listen(__ -> InteractionResult.PASS);
        });

        assertThat(ListenerEvent.unlistenAll("addon_c")).isEqualTo(2);
        assertThat(ListenerEvent.countAllOwnedBy("addon_c")).isZero();
    }

    /**
     * Checks that an addon that listens to registry injection needs a restart to reload.
     */
    @Test
    void registryInjectListenerMarksRestartRequired() {
        AddonOwnership.runAs("addon_r", () -> ListenerEvent.of(UEvent.REGISTRY_INJECT).listen(__ -> InteractionResult.PASS));

        assertThat(AddonRegistries.restartRequiredReason("addon_r")).isNotNull();
        assertThat(AddonRegistries.restartRequiredReason("addon_other")).isNull();
        ListenerEvent.unlistenAll("addon_r");
    }

    /**
     * Checks that the same key always gives the same event, and that the event type is that key.
     */
    @Test
    void sameKeyReturnsSameEvent() {
        Key<UEvent<Plain>> key = freshKey();

        assertThat(ListenerEvent.of(key)).isSameAs(ListenerEvent.of(key));
        assertThat(ListenerEvent.of(key).eventType()).isEqualTo(key);
    }

    /**
     * Checks that listeners run in the order of {@link UEvent.Priority}, not in the order they are added.
     */
    @Test
    void listenersRunInPriorityOrder() {
        Key<UEvent<Plain>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<UEvent.Priority>();
        for (var priority : List.of(UEvent.Priority.LOWEST, UEvent.Priority.NORMAL, UEvent.Priority.HIGHEST, UEvent.Priority.LOW, UEvent.Priority.HIGH)) {
            event.listen(priority, __ -> {
                order.add(priority);
                return InteractionResult.PASS;
            });
        }

        event.emit(new Plain(key));

        assertThat(order).containsExactly(UEvent.Priority.values());
    }

    /**
     * Checks that a listener added without a priority runs between the high and the low listeners.
     */
    @Test
    void defaultPriorityIsNormal() {
        Key<UEvent<Plain>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(UEvent.Priority.LOW, __ -> pass(order, "low"));
        event.listen(__ -> pass(order, "default"));
        event.listen(UEvent.Priority.HIGH, __ -> pass(order, "high"));

        event.emit(new Plain(key));

        assertThat(order).containsExactly("high", "default", "low");
    }

    /**
     * Checks that a listener that returns a result other than {@link InteractionResult#PASS} cancels a cancellable
     * payload, and that the remaining listeners do not run.
     */
    @Test
    void nonPassCancelsAndSkipsRemainingListeners() {
        Key<UEvent<Cancelable>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(UEvent.Priority.HIGH, __ -> pass(order, "first"));
        event.listen(UEvent.Priority.NORMAL, __ -> {
            order.add("canceller");
            return InteractionResult.FAIL;
        });
        event.listen(UEvent.Priority.LOW, __ -> pass(order, "skipped"));

        var payload = event.emit(new Cancelable(key));

        assertThat(payload.cancelled()).isTrue();
        assertThat(order).containsExactly("first", "canceller");
    }

    /**
     * Checks that no listener runs when the payload is already cancelled before it is emitted.
     */
    @Test
    void alreadyCancelledPayloadRunsNoListeners() {
        Key<UEvent<Cancelable>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(__ -> pass(order, "listener"));
        var payload = new Cancelable(key);
        payload.cancel();

        event.emit(payload);

        assertThat(order).isEmpty();
    }

    /**
     * Checks that a result other than {@link InteractionResult#PASS} does not skip listeners when the payload is not
     * cancellable.
     */
    @Test
    void nonPassOnNonCancellablePayloadRunsEveryListener() {
        Key<UEvent<Plain>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(UEvent.Priority.HIGH, __ -> {
            order.add("success");
            return InteractionResult.SUCCESS;
        });
        event.listen(UEvent.Priority.LOW, __ -> pass(order, "after"));

        event.emit(new Plain(key));

        assertThat(order).containsExactly("success", "after");
    }

    /**
     * Checks that a listener that throws does not stop the next listeners, and that it does not cancel the payload.
     */
    @Test
    void throwingListenerDoesNotStopTheOthers() {
        Key<UEvent<Cancelable>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(UEvent.Priority.HIGH, __ -> pass(order, "first"));
        AddonOwnership.runAs("addon_t", () -> event.listen(UEvent.Priority.NORMAL, __ -> {
            order.add("thrower");
            throw new IllegalStateException("test");
        }));
        event.listen(UEvent.Priority.LOW, __ -> pass(order, "after"));

        var payload = event.emit(new Cancelable(key));
        event.emit(new Cancelable(key));

        assertThat(payload.cancelled()).isFalse();
        assertThat(order).containsExactly("first", "thrower", "after", "first", "thrower", "after");
    }

    /**
     * Checks that the exception of a listener of an addon is logged with the prefix of the addon, and that the message
     * does not name the addon a second time. A listener of Atlantis has no prefix.
     */
    @Test
    void aThrowingListenerOfAnAddonIsLoggedWithItsPrefix() {
        Key<UEvent<Plain>> key = freshKey();
        var event = ListenerEvent.of(key);
        AddonOwnership.runAs("addon_t", () -> event.listen(__ -> {
            throw new IllegalStateException("addon");
        }));
        event.listen(__ -> {
            throw new IllegalArgumentException("atlantis");
        });

        try (var log = LogCapture.atlantis()) {
            event.emit(new Plain(key));

            var messages = log.events(Level.ERROR).stream().map(logged -> logged.getMessage().getFormattedMessage()).toList();
            assertThat(messages).hasSize(2);
            assertThat(messages.get(0)).startsWith("♆ [addon_t] A listener (").doesNotContain("of addon");
            assertThat(messages.get(1)).startsWith("A listener (");
        }
    }

    /**
     * Checks that a {@link LinkageError}, such as the {@link NoClassDefFoundError} of an addon that was torn down, does
     * not stop the next listeners.
     */
    @Test
    void linkageErrorDoesNotStopTheOthers() {
        Key<UEvent<Plain>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(UEvent.Priority.HIGH, __ -> {
            throw new NoClassDefFoundError("test");
        });
        event.listen(UEvent.Priority.LOW, __ -> pass(order, "after"));

        event.emit(new Plain(key));

        assertThat(order).containsExactly("after");
    }

    /**
     * Checks that a listener that throws can still cancel through the other listeners, and that the next listener
     * after a cancel does not run.
     */
    @Test
    void cancelAfterThrowingListenerStillStops() {
        Key<UEvent<Cancelable>> key = freshKey();
        var event = ListenerEvent.of(key);
        var order = new ArrayList<String>();
        event.listen(UEvent.Priority.HIGHEST, __ -> {
            throw new IllegalStateException("test");
        });
        event.listen(UEvent.Priority.NORMAL, __ -> {
            order.add("canceller");
            return InteractionResult.FAIL;
        });
        event.listen(UEvent.Priority.LOW, __ -> pass(order, "skipped"));

        var payload = event.emit(new Cancelable(key));

        assertThat(payload.cancelled()).isTrue();
        assertThat(order).containsExactly("canceller");
    }

    /**
     * Checks that {@code emit} returns the payload instance that it got.
     */
    @Test
    void emitReturnsTheSamePayload() {
        Key<UEvent<Plain>> key = freshKey();
        var payload = new Plain(key);

        assertThat(ListenerEvent.of(key).emit(payload)).isSameAs(payload);
    }

    /**
     * Checks that no listener is lost when eight threads add listeners at the same time.
     *
     * @throws InterruptedException if the test thread is interrupted while it waits for the threads to stop
     */
    @Test
    void concurrentRegistrationKeepsEveryListener() throws InterruptedException {
        Key<UEvent<Plain>> key = freshKey();
        var event = ListenerEvent.of(key);
        var threads = 8;
        var perThread = 250;
        var start = new CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try (var executor = Executors.newFixedThreadPool(threads)) {
            for (var t = 0; t < threads; t++) {
                executor.submit(() -> {
                    start.await();

                    for (var i = 0; i < perThread; i++) {
                        event.listen(UEvent.Priority.values()[i % 5], __ -> {
                            calls.incrementAndGet();
                            return InteractionResult.PASS;
                        });
                    }

                    return null;
                });
            }

            start.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }

        event.emit(new Plain(key));

        assertThat(calls).hasValue(threads * perThread);
    }

    /**
     * Adds the name to the order list.
     *
     * @param order the list that records the order in which listeners run
     * @param name the name of the listener
     * @return {@link InteractionResult#PASS}
     */
    private static InteractionResult pass(List<String> order, String name) {
        order.add(name);
        return InteractionResult.PASS;
    }

    /**
     * Is a payload that cannot be cancelled.
     *
     * @param type the key of the event
     */
    private record Plain(Key<?> type) implements EventPayload {}

    /**
     * Is a payload that can be cancelled.
     */
    private static final class Cancelable implements EventPayload, Cancellable {

        private final Key<?> type;
        private boolean cancelled;

        /**
         * Creates a payload that is not cancelled.
         *
         * @param type the key of the event
         */
        private Cancelable(Key<?> type) {
            this.type = type;
        }

        /**
         * @return the key of the event
         */
        @Override
        public Key<?> type() {
            return this.type;
        }

        /**
         * Marks this payload as cancelled.
         */
        @Override
        public void cancel() {
            this.cancelled = true;
        }

        /**
         * @return {@code true} if {@link #cancel()} was called
         */
        @Override
        public boolean cancelled() {
            return this.cancelled;
        }
    }
}

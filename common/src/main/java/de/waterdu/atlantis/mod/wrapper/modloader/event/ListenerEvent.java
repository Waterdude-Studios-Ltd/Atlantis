package de.waterdu.atlantis.mod.wrapper.modloader.event;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.impl.common.event.Cancellable;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.object.ModObjectKey;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.world.InteractionResult;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Keeps a list of listeners for one event type and calls them when the event is emitted. Both loaders use this
 * implementation.
 *
 * @param <Payload> the type of the event payload
 */
public final class ListenerEvent<Payload extends EventPayload> extends UEvent<Payload> {

    public static final ModObjectKey TYPE = new ModObjectKey(Atlantis.ID, "event");

    private static final Map<Key<?>, ListenerEvent<?>> EVENTS = new ConcurrentHashMap<>();

    private final List<Listener<Payload>> listeners = new CopyOnWriteArrayList<>();

    /**
     * Creates an event with no listeners.
     *
     * @param eventType the key of the event type
     */
    private ListenerEvent(Key<UEvent<Payload>> eventType) {
        super(TYPE, eventType);
    }

    /**
     * Gets the event for the event type. Creates the event on the first call for the type.
     *
     * @param eventType the key of the event type
     * @param <Payload> the type of the event payload
     * @return the one event for the event type
     */
    @SuppressWarnings("unchecked")
    public static <Payload extends EventPayload> ListenerEvent<Payload> of(Key<UEvent<Payload>> eventType) {
        return (ListenerEvent<Payload>) EVENTS.computeIfAbsent(eventType, __ -> new ListenerEvent<>(eventType));
    }

    /**
     * Removes all events, together with their listeners. Use only in tests.
     */
    @VisibleForTesting
    public static void clearForTesting() {
        EVENTS.clear();
    }

    /**
     * Calls each listener in priority order. If the payload is {@link Cancellable}, a result other than
     * {@link InteractionResult#PASS} cancels it, and the loop stops before the next listener. A listener that throws
     * does not stop the other listeners: the exception is logged with the owner of the listener, and the listener
     * counts as a {@link InteractionResult#PASS}. Repeated exceptions of one type from one listener are logged at most
     * once a minute. A {@link RegistryInjectEventPayload} also records the exceptions of the addons.
     *
     * @param payload the payload to give to the listeners
     * @return the same payload
     */
    @Override
    public Payload emit(Payload payload) {
        return this.emit(null, payload);
    }

    /**
     * Calls only the listeners that the addon added, in priority order. Trident uses it to replay the lifecycle events
     * that an addon missed after a reinitialize. Cancellation works as in {@link #emit(EventPayload)}.
     *
     * @param owner the ID of the addon
     * @param payload the payload to give to the listeners
     * @return the same payload
     */
    public Payload emitTo(String owner, Payload payload) {
        return this.emit(Objects.requireNonNull(owner), payload);
    }

    /**
     * Removes all listeners that the addon added.
     *
     * @param owner the ID of the addon
     * @return the number of removed listeners
     */
    public synchronized int unlisten(String owner) {
        var before = this.listeners.size();
        this.listeners.removeIf(listener -> owner.equals(listener.owner()));
        return before - this.listeners.size();
    }

    /**
     * @param owner the ID of the addon
     * @return the number of listeners of this event that the addon added
     */
    public int countOwnedBy(String owner) {
        var count = 0;
        for (var listener : this.listeners) {
            if (owner.equals(listener.owner())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Removes the listeners that the addon added from all events but {@link UEvent#REGISTRY_INJECT}. Those add content
     * that a world can hold, so only their undo action in the {@link AddonContext} removes them.
     *
     * @param owner the ID of the addon
     * @return the number of removed listeners
     */
    public static int unlistenAll(String owner) {
        var count = 0;
        for (var event : EVENTS.values()) {
            if (!UEvent.REGISTRY_INJECT.equals(event.eventType())) {
                count += event.unlisten(owner);
            }
        }
        return count;
    }

    /**
     * Counts the listeners that the addon added to all events.
     *
     * @param owner the ID of the addon
     * @return the number of listeners of the addon
     */
    public static int countAllOwnedBy(String owner) {
        var count = 0;
        for (var event : EVENTS.values()) {
            count += event.countOwnedBy(owner);
        }
        return count;
    }

    /**
     * Calls the listeners of the owner, or all listeners if the owner is {@code null}.
     *
     * @param owner the ID of the addon whose listeners to call, or {@code null} for all listeners
     * @param payload the payload to give to the listeners
     * @return the same payload
     */
    private Payload emit(@Nullable String owner, Payload payload) {
        var cancellable = payload instanceof Cancellable it ? it : null;
        for (var listener : this.listeners) {
            if (owner != null && !owner.equals(listener.owner())) {
                continue;
            }

            if (cancellable != null && cancellable.cancelled()) {
                break;
            }

            InteractionResult result;
            try {
                result = listener.handler().apply(payload);
            } catch (RuntimeException | LinkageError error) {
                if (listener.owner() != null && payload instanceof RegistryInjectEventPayload registry) {
                    registry.recordFailure(listener.owner(), error);
                }

                this.report(listener, error);
                continue;
            }

            if (result != InteractionResult.PASS && cancellable != null) {
                cancellable.cancel();
            }
        }
        return payload;
    }

    /**
     * Logs the exception of a listener, unless the listener threw an exception of the same type less than a minute
     * ago. The exception of a listener of an addon goes through {@link TridentLogger}, which names the addon.
     *
     * @param listener the listener that threw
     * @param error the exception
     */
    private void report(Listener<Payload> listener, Throwable error) {
        var suppressed = listener.failures().record(error.getClass(), System.nanoTime());
        if (suppressed == ListenerFailures.SUPPRESSED) {
            return;
        }

        var repeats = suppressed == 0 ? "" : " It threw " + suppressed + " more times since the last report.";
        var message = "A listener (" + listener.handler().getClass().getName() + ") of event " + this.eventType()
            + " threw an exception. The other listeners still run." + repeats;
        var owner = listener.owner();
        if (owner == null) {
            AtlantisLogger.error(message, error);
            return;
        }

        TridentLogger.logFor(owner, AtlantisLogger.Severity.ERROR, message, error);
    }

    /**
     * Adds the listener and sorts the list by priority. The sort is stable, so listeners with the same priority keep
     * the order that they were added in. If an addon adds the listener, the listener belongs to the addon, and the
     * teardown of the addon removes it.
     *
     * @param priority the priority of the listener
     * @param handler the handler to call when the event is emitted
     */
    @Override
    public void listen(Priority priority, Function<Payload, InteractionResult> handler) {
        var owner = AddonOwnership.callerAddon();
        var listener = new Listener<>(priority, handler, owner, new ListenerFailures());
        synchronized (this) {
            this.listeners.add(listener);
            this.listeners.sort(Comparator.comparing(Listener::priority));
        }

        if (owner != null) {
            if (UEvent.REGISTRY_INJECT.equals(this.eventType())) {
                AddonContext.of(owner).recordContent(() -> this.remove(listener));
                AddonRegistries.markRestartRequired(owner, "listens to registry injection");
            } else {
                AddonContext.of(owner).record(() -> this.remove(listener));
            }
        }
    }

    /**
     * Removes the listener.
     *
     * @param listener the listener to remove
     */
    private synchronized void remove(Listener<Payload> listener) {
        this.listeners.remove(listener);
    }

    /**
     * Holds one listener of the event. Two listeners are equal only if they are the same object.
     *
     * @param priority the priority of the listener
     * @param handler the handler to call when the event is emitted
     * @param owner the ID of the addon that added the listener, or {@code null} if no addon added it
     * @param failures the exceptions that the listener threw, for the rate limit of their logs
     * @param <Payload> the type of the event payload
     */
    private record Listener<Payload>(Priority priority, Function<Payload, InteractionResult> handler, @Nullable String owner, ListenerFailures failures) {

        /**
         * @param other the other object
         * @return {@code true} only if the other object is this listener
         */
        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        /**
         * @return the identity hash code of this listener
         */
        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }
}

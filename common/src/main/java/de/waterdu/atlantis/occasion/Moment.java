package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.EventHandler;
import de.waterdu.atlantis.util.java.interfaces.EventConsumer;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.level.LocalPosition;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Holds one stage of an {@link Occasion}. Each moment has its own tick counter, duration, callbacks, event handlers,
 * start position and boss bars.
 */
public class Moment extends EventHandler<Moment> {

    public static final Moment VOID = new Moment(Occasion.VOID, null);

    protected final Occasion occasion;

    private final @Nullable String name;
    protected final UUID uuid;
    protected final AtomicLong tick;
    protected final AtomicLong duration;
    protected final AtomicLong timeout;

    protected final AtomicReference<LevelPosition> startPosition;
    protected final AtomicReference<ServerBossEvent> header;
    protected final Map<PlayerReference, ServerBossEvent> individualHeaders;

    protected final AtomicReference<Consumer<Moment>> onStart;
    protected final AtomicReference<Consumer<Moment>> onEnd;
    private final AtomicReference<@Nullable Consumer<Moment>> onResume;
    protected final AtomicReference<BiConsumer<Long, Moment>> onTick;
    protected final AtomicReference<BiConsumer<PlayerReference, Moment>> onPlayerAdded;
    protected final AtomicReference<BiConsumer<PlayerReference, Moment>> onPlayerRemoved;
    protected final AtomicReference<BiConsumer<PlayerReference, Moment>> onPlayerChanged;

    /**
     * Creates a moment with a random UUID, a duration of 100 ticks and callbacks that do nothing.
     *
     * @param occasion the occasion that the moment belongs to
     * @param name the name of the moment, or {@code null} for none
     */
    private Moment(Occasion occasion, @Nullable String name) {
        super();
        this.occasion = occasion;
        this.name = name;
        this.uuid = UUID.randomUUID();
        this.tick = new AtomicLong(0);
        this.duration = new AtomicLong(100);
        this.timeout = new AtomicLong(0);
        this.startPosition = new AtomicReference<>();
        this.header = new AtomicReference<>();
        this.individualHeaders = new HashMap<>();
        this.onStart = new AtomicReference<>(moment -> {});
        this.onEnd = new AtomicReference<>(moment -> {});
        this.onResume = new AtomicReference<>();
        this.onTick = new AtomicReference<>((tick, moment) -> {});
        this.onPlayerAdded = new AtomicReference<>((player, moment) -> {});
        this.onPlayerRemoved = new AtomicReference<>((player, moment) -> {});
        this.onPlayerChanged = new AtomicReference<>((player, moment) -> {});
    }

    /**
     * Creates a moment for the occasion. It does not add the moment to the occasion.
     *
     * @param occasion the occasion that the moment belongs to
     * @return the new moment
     */
    public static Moment create(Occasion occasion) {
        return new Moment(occasion, null);
    }

    /**
     * @return the occasion that this moment belongs to
     */
    public Occasion occasion() {
        return this.occasion;
    }

    /**
     * Checks if the player is a member of the occasion. The event handlers of this moment use it to filter players.
     *
     * @param player the player to check
     * @return {@code true} if the player is a member of the occasion
     */
    public boolean playerValid(Player player) {
        return this.occasion().isMember(player);
    }

    /**
     * Runs the removal callbacks and hides the boss bars of this moment from the player.
     * Does not remove the player from the occasion. Use {@link Occasion#removeMember(Object)} for that.
     */
    public void removePlayer(PlayerReference player) {
        Callbacks.runAll(
                () -> this.onPlayerRemoved.get().accept(player, this),
                () -> this.onPlayerChanged.get().accept(player, this),
                () -> this.hideFrom(player.uuid()),
                () -> this.removeIndividualBossBar(player)
        );
    }

    /**
     * Removes every player object with the UUID from the boss bars of this moment, also a player object from before a
     * relog.
     *
     * @param uuid the UUID of the player
     */
    public void hideFrom(UUID uuid) {
        var shared = this.header.get();
        if (shared != null) {
            Moment.removeFromBar(shared, uuid);
        }

        for (var individual : this.individualHeaders.values()) {
            Moment.removeFromBar(individual, uuid);
        }
    }

    /**
     * Shows the boss bars of this moment to a member who logged in again, with the new player object.
     *
     * @param reference the member
     */
    public void rejoin(PlayerReference reference) {
        var entity = reference.entity();
        if (entity == null) {
            return;
        }

        this.hideFrom(entity.getUUID());
        var shared = this.header.get();
        if (shared != null) {
            shared.addPlayer(entity);
        }

        var individual = this.individualHeaders.get(reference);
        if (individual != null) {
            individual.addPlayer(entity);
        }
    }

    /**
     * Removes every player object with the UUID from the boss bar.
     *
     * @param bar the boss bar
     * @param uuid the UUID of the player
     */
    private static void removeFromBar(ServerBossEvent bar, UUID uuid) {
        for (var player : List.copyOf(bar.getPlayers())) {
            if (player.getUUID().equals(uuid)) {
                bar.removePlayer(player);
            }
        }
    }

    /**
     * @return the name of this moment, or {@code null} if it has none. An occasion of an {@link OccasionType} finds its current
     *     moment by the name when it resumes.
     */
    public @Nullable String name() {
        return this.name;
    }

    /**
     * Checks if the occasion can resume in this moment.
     *
     * @return {@code true} if the moment has an {@link Builder#onResume(Consumer)}
     */
    boolean canResume() {
        return this.onResume.get() != null;
    }

    /**
     * Runs the {@link Builder#onResume(Consumer)} callback.
     */
    void resume() {
        var callback = this.onResume.get();
        if (callback != null) {
            callback.accept(this);
        }
    }

    /**
     * Makes this moment go on from a saved tick.
     *
     * @param tick the tick of this moment
     */
    void restoreTick(long tick) {
        this.tick.set(tick);
    }

    /**
     * @return the random UUID of this moment
     */
    public UUID uuid() {
        return this.uuid;
    }

    /**
     * @return -1 when the moment is not part of its occasion
     */
    public int ordinal() {
        return this.occasion().momentOrdinal(this);
    }

    /**
     * The moment does not end by itself when the duration is over. Check {@link #exceededDuration()}.
     *
     * @return the duration in ticks
     */
    public long duration() {
        return this.duration.get();
    }

    /**
     * Sets the tick counter to 0, and hides and removes all boss bars of this moment.
     */
    public void reset() {
        this.resetTick();
        var globalHeader = this.header.get();
        if (globalHeader != null) {
            globalHeader.removeAllPlayers();
        }

        this.header.set(null);

        for (var individualHeader : this.individualHeaders.values()) {
            individualHeader.removeAllPlayers();
        }

        this.individualHeaders.clear();
    }

    /**
     * Changes the boss bar that all members share. The first call creates it and shows it to the online members.
     * Members that join later do not see it until you add them.
     */
    public void updateBossBar(Consumer<ServerBossEvent> consumer) {
        if (this.header.get() == null) {
            this.header.set(new ServerBossEvent(Component.literal(""), BossEvent.BossBarColor.WHITE, BossEvent.BossBarOverlay.PROGRESS));
            this.occasion().forEachMember(player -> {
                var entity = player.entity();
                if (entity != null) {
                    this.header.get().addPlayer(entity);
                }
            });
        }

        consumer.accept(this.header.get());
    }

    /**
     * Changes the boss bar of one player. The first call creates it and shows it to the player if they are online.
     */
    public void updateIndividualBossBar(PlayerReference reference, Consumer<ServerBossEvent> consumer) {
        consumer.accept(this.individualHeaders.computeIfAbsent(reference, key -> {
            var event = new ServerBossEvent(Component.literal(""), BossEvent.BossBarColor.WHITE, BossEvent.BossBarOverlay.PROGRESS);
            var entity = reference.entity();
            if (entity != null) {
                event.addPlayer(entity);
            }

            return event;
        }));
    }

    /**
     * Forgets the boss bar of the player, but does not hide it. Remove the player from the boss bar first.
     */
    public void removeIndividualBossBar(PlayerReference reference) {
        this.individualHeaders.remove(reference);
    }

    /**
     * Sets the tick counter of this moment to 0.
     */
    public void resetTick() {
        this.tick.set(0);
    }

    /**
     * @return the number of ticks since the moment started or was last reset
     */
    public long currentTick() {
        return this.tick.get();
    }

    /**
     * Checks if the moment has run for its full duration.
     *
     * @return {@code true} if {@link #currentTick()} is at least {@link #duration()}
     */
    public boolean exceededDuration() {
        return this.currentTick() >= this.duration();
    }

    /**
     * Adds one to the tick counter and removes the members whose logout timeout is over. The logout times belong to
     * the occasion, so a member who logged out during an earlier moment is removed by the timeout of this moment. A member
     * whose client is reconfigured for a runtime dimension type stays, because they come back on the same connection.
     * Then runs the tick callback. The occasion calls it each tick while this is the current moment.
     */
    protected void tick() {
        this.tick.incrementAndGet();
        var timeout = System.currentTimeMillis() - this.timeout.get();
        for (var reference : this.occasion().membersDirect()) {
            var logout = this.occasion().logouts.get(reference);
            if (logout != null && logout < timeout && !RuntimeDimensionTypes.hasSwitchedConnection(reference.uuid())) {
                this.occasion().removeMember(reference);
            }
        }

        this.onTick.get().accept(this.currentTick(), this);
    }

    /**
     * Creates a builder for a new moment of the occasion that the parent builder builds.
     *
     * @param occasion the builder of the occasion
     * @param name the name of the moment, or {@code null} for none
     * @return the new builder
     */
    static Builder builder(Occasion.Builder occasion, @Nullable String name) {
        return new Builder(occasion, name);
    }

    /**
     * Builds a {@link Moment} and adds it to the occasion of the parent {@link Occasion.Builder}.
     */
    public static class Builder {

        private final Occasion.Builder parent;
        private final Moment moment;

        /**
         * Creates a builder and a new moment for the occasion of the parent builder.
         *
         * @param parent the builder of the occasion
         * @param name the name of the moment, or {@code null} for none
         */
        private Builder(Occasion.Builder parent, @Nullable String name) {
            this.parent = parent;
            this.moment = new Moment(this.parent.occasion(), name);
        }

        /**
         * @param duration the duration in ticks. The default is 100. See {@link Moment#duration()}.
         */
        public Builder duration(long duration) {
            this.moment.duration.set(duration);
            return this;
        }

        /**
         * Needs the default login and logout handlers of {@link Occasion.Builder}.
         *
         * @param timeout the time in milliseconds before a member that logged out is removed from the occasion. The
         *     default is 0, which removes the member at the next tick.
         */
        public Builder timeout(long timeout) {
            this.moment.timeout.set(timeout);
            return this;
        }

        /**
         * Sets the position that members teleport to when the occasion sends them to the start.
         *
         * @param level the level of the position
         * @param position the position in the level
         * @return this builder
         */
        public Builder startPosition(ConfigurableLevel level, LocalPosition position) {
            return this.startPosition(LevelPosition.of(level, position));
        }

        /**
         * Sets the position that members teleport to when the occasion sends them to the start.
         *
         * @param position the start position
         * @return this builder
         */
        public Builder startPosition(LevelPosition position) {
            this.moment.startPosition.set(position);
            return this;
        }

        /**
         * Adds a handler that runs only while this moment is the current moment.
         * Also registers the event with {@link OccasionManager}.
         *
         * @param playerGetter gets the player from the event. If it is not null, the handlers for this event run only
         *     when the player is a member. The last getter for an event applies to all of its handlers.
         */
        public <Payload extends EventPayload> Builder eventHandler(
                Key<UEvent<Payload>> event,
                EventConsumer<Payload, Moment> handler,
                @Nullable Function<Payload, ? extends Player> playerGetter
        ) {
            this.moment.addEventHandler(event, handler, playerGetter);
            OccasionManager.registerEventHandlers(event);

            return this;
        }

        /**
         * Adds a handler that runs only while this moment is the current moment. The handler runs for every player.
         *
         * @param <Payload> the type of the event payload
         * @param event the key of the event
         * @param handler the handler to add
         * @return this builder
         */
        public <Payload extends EventPayload> Builder eventHandler(
                Key<UEvent<Payload>> event,
                EventConsumer<Payload, Moment> handler
        ) {
            return this.eventHandler(event, handler, null);
        }

        /**
         * Removes all handlers of the event from this moment.
         *
         * @param <Payload> the type of the event payload
         * @param event the key of the event
         * @return this builder
         */
        public <Payload extends EventPayload> Builder clearEventHandlers(Key<UEvent<Payload>> event) {
            this.moment.clearEventHandlers(event);
            return this;
        }

        /**
         * Sets the callback that runs when this moment starts. It replaces the earlier callback.
         *
         * @param onStart the callback
         * @return this builder
         */
        public Builder onStart(Consumer<Moment> onStart) {
            this.moment.onStart.set(onStart);
            return this;
        }

        /**
         * Sets the callback that runs when this moment ends. It replaces the earlier callback.
         *
         * @param onEnd the callback
         * @return this builder
         */
        public Builder onEnd(Consumer<Moment> onEnd) {
            this.moment.onEnd.set(onEnd);
            return this;
        }

        /**
         * Lets an occasion of an {@link OccasionType} resume in this moment, after a stop or a crash of the server or a reload of
         * the addon. The callback runs in place of {@link #onStart(Consumer)}, and makes again what is only in memory, such as a
         * scoreboard. After a start of the server, the members who are online are at the nearest start position at or before this
         * moment. After a reload, they are where they were. The time of the moment goes on from the last checkpoint;
         * {@link Moment#resetTick()} starts it again. The moment needs a name.
         * <p>
         * Leave it out if the moment must not go on. The occasion then ends with {@link OccasionType#onAbandoned(Consumer)}. Give
         * rewards in {@link Occasion.Builder#onComplete(Consumer)}, because an occasion that completed never comes back.
         *
         * @param onResume the callback
         * @return this builder
         */
        public Builder onResume(Consumer<Moment> onResume) {
            this.moment.onResume.set(onResume);
            return this;
        }

        /**
         * Sets the callback that runs each tick while this is the current moment. It replaces the earlier callback.
         *
         * @param onTick gets the current tick of the moment and the moment
         * @return this builder
         */
        public Builder onTick(BiConsumer<Long, Moment> onTick) {
            this.moment.onTick.set(onTick);
            return this;
        }

        /**
         * Sets the callback that runs when a player joins the occasion while this is the current moment. It replaces
         * the earlier callback.
         *
         * @param onPlayerAdded the callback
         * @return this builder
         */
        public Builder onPlayerAdded(BiConsumer<PlayerReference, Moment> onPlayerAdded) {
            this.moment.onPlayerAdded.set(onPlayerAdded);
            return this;
        }

        /**
         * Sets the callback that runs when {@link Moment#removePlayer(PlayerReference)} removes a player. It replaces
         * the earlier callback.
         *
         * @param onPlayerRemoved the callback
         * @return this builder
         */
        public Builder onPlayerRemoved(BiConsumer<PlayerReference, Moment> onPlayerRemoved) {
            this.moment.onPlayerRemoved.set(onPlayerRemoved);
            return this;
        }

        /**
         * Sets the callback that runs after a player is added or removed. It replaces the earlier callback.
         *
         * @param onPlayerChanged the callback
         * @return this builder
         */
        public Builder onPlayerChanged(BiConsumer<PlayerReference, Moment> onPlayerChanged) {
            this.moment.onPlayerChanged.set(onPlayerChanged);
            return this;
        }

        /**
         * Adds the moment after the last moment of the occasion.
         *
         * @return the builder of the occasion
         */
        public Occasion.Builder build() {
            return this.build(this.moment.occasion().momentCount());
        }

        /**
         * Adds the moment to the occasion at the index.
         *
         * @param index the position of the moment in the occasion
         * @return the builder of the occasion
         */
        public Occasion.Builder build(int index) {
            this.moment.occasion().addMoment(index, this.moment);
            return this.parent;
        }
    }
}

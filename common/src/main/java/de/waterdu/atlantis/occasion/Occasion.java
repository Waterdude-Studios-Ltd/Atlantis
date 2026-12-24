package de.waterdu.atlantis.occasion;

import com.google.common.collect.Lists;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.EventHandler;
import de.waterdu.atlantis.util.java.collection.Pair;
import de.waterdu.atlantis.util.java.interfaces.EventConsumer;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.level.LocalPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import net.minecraft.Util;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Runs a sequence of {@link Moment}s for a group of member players. {@link OccasionManager} ticks each occasion and
 * forwards events to it.
 */
@NullMarked
public class Occasion extends EventHandler<Occasion> {

    public static final Occasion VOID = new Occasion(Util.NIL_UUID, null, new CompoundTag());
    private static final int UNSTABLE_TICKS = 1200;
    private static final long FAILURE_LOG_NANOS = TimeUnit.MINUTES.toNanos(1);

    protected final UUID uuid;
    private final @Nullable OccasionType type;
    private final CompoundTag data;
    private final AtomicLong rejoinTicks;
    private final AtomicBoolean waiting;
    private final AtomicBoolean tracksLogouts;
    private final AtomicInteger unstableTicks;
    private final Set<PlayerReference> awaited;
    protected final AtomicBoolean repeats;
    protected final AtomicLong tick;
    protected final List<PlayerReference> members;
    protected final Set<PlayerReference> memberSet;
    protected final List<Moment> moments;
    protected final Map<UUID, Pair<Integer, Moment>> momentMap;
    protected final AtomicInteger currentMoment;

    protected final Map<PlayerReference, LevelPosition> specificRecoveryPositions;
    protected final Map<PlayerReference, Long> logouts;
    private final Set<PlayerReference> moved;
    private final Map<Class<?>, Long> failures;
    private @Nullable Runnable teardown;
    private @Nullable String owner;
    private @Nullable Moment ending;
    private boolean completing;
    private boolean hadStart;
    private int momentChanges;
    private int completions;
    protected final AtomicReference<LevelPosition> recoveryPosition;

    protected final AtomicReference<Consumer<Occasion>> onComplete;
    protected final AtomicReference<BiConsumer<Long, Occasion>> onTick;
    protected final AtomicReference<BiConsumer<PlayerReference, Occasion>> onPlayerAdded;
    protected final AtomicReference<BiConsumer<PlayerReference, Occasion>> onPlayerRemoved;
    protected final AtomicReference<BiConsumer<PlayerReference, Occasion>> onPlayerChanged;

    /**
     * Creates an occasion that does not repeat, has no members and no moments, and recovers players to the spawn point.
     *
     * @param uuid the UUID of the occasion
     * @param type the type of the occasion, or {@code null} for none
     * @param data the state that the addon gave the occasion
     */
    Occasion(UUID uuid, @Nullable OccasionType type, CompoundTag data) {
        super();
        this.uuid = uuid;
        this.type = type;
        this.data = data;
        this.rejoinTicks = new AtomicLong(OccasionResumes.DEFAULT_WINDOW_TICKS);
        this.waiting = new AtomicBoolean(false);
        this.tracksLogouts = new AtomicBoolean(false);
        this.unstableTicks = new AtomicInteger(0);
        this.awaited = ConcurrentHashMap.newKeySet();
        this.failures = new ConcurrentHashMap<>();
        this.repeats = new AtomicBoolean(false);
        this.tick = new AtomicLong(0);
        this.members = Lists.newCopyOnWriteArrayList();
        this.memberSet = new HashSet<>();
        this.moments = new ArrayList<>();
        this.momentMap = new HashMap<>();
        this.currentMoment = new AtomicInteger(0);
        this.specificRecoveryPositions = new HashMap<>();
        this.logouts = new ConcurrentHashMap<>();
        this.moved = ConcurrentHashMap.newKeySet();
        this.recoveryPosition = new AtomicReference<>();
        this.onComplete = new AtomicReference<>(occasion -> {});
        this.onTick = new AtomicReference<>((tick, occasion) -> {});
        this.onPlayerAdded = new AtomicReference<>((player, occasion) -> {});
        this.onPlayerRemoved = new AtomicReference<>((player, occasion) -> {});
        this.onPlayerChanged = new AtomicReference<>((player, occasion) -> {});
    }

    /**
     * Runs the start callback of the current moment, if there is one.
     *
     * @return this occasion
     */
    Occasion init() {
        var moment = this.currentMoment();
        if (moment != null) {
            moment.onStart.get().accept(moment);
        }
        return this;
    }

    /**
     * @return the UUID of this occasion
     */
    public UUID uuid() {
        return this.uuid;
    }

    /**
     * Gets the state of an occasion of an {@link OccasionType}. Atlantis saves it, and the factory gets it again after a
     * restart. Change it freely: Atlantis saves the changes at the next change of the members or the moment, after at most 10
     * seconds, or at the end of the tick after {@link #checkpoint()}.
     *
     * @return the live state. An occasion without a type has one too, but Atlantis does not save it.
     */
    public CompoundTag data() {
        return this.data;
    }

    /**
     * Saves this occasion at the end of the tick, for example after a change of {@link #data()} that a crash must not lose. While
     * the server stops, no more ticks come, so it saves at once. Does nothing if the occasion has no {@link OccasionType}.
     */
    public void checkpoint() {
        if (this.type == null) {
            return;
        }

        if (OccasionCheckpoints.isStopped()) {
            OccasionCheckpoints.write(this);
        } else {
            OccasionCheckpoints.markDirty();
        }
    }

    /**
     * Checks if the occasion waits for its members after a restart. It then does not tick and gets no events, and its members
     * are at the recovery position. The addon can end the wait with {@link #gotoMoment(int)}, {@link #incrementMoment()} or
     * {@link #complete()}.
     *
     * @return {@code true} while the occasion waits
     */
    public boolean waiting() {
        return this.waiting.get();
    }

    /**
     * @return the type of this occasion, or {@code null} if it has none
     */
    @Nullable OccasionType type() {
        return this.type;
    }

    /**
     * @return the number of ticks that the occasion waits for its members after a start of the server
     */
    long rejoinTicks() {
        return this.rejoinTicks.get();
    }

    /**
     * Makes a checkpoint of an occasion with a type.
     *
     * @return the checkpoint, which does not change with the occasion
     */
    OccasionCheckpoint snapshot() {
        var moment = this.currentMoment();
        var saved = new ArrayList<OccasionCheckpoint.Member>();
        for (var member : this.members) {
            saved.add(new OccasionCheckpoint.Member(member, this.moved.contains(member), this.specificRecoveryPositions.get(member)));
        }

        return new OccasionCheckpoint(
                Objects.requireNonNull(this.type, "type").key(),
                this.uuid,
                moment == null ? null : moment.name(),
                moment == null ? 0 : moment.currentTick(),
                this.currentTick(),
                this.data.copy(),
                List.copyOf(saved),
                this.unstableTicks.get() > 0
        );
    }

    /**
     * Puts an occasion that the factory just built into the state of a checkpoint. No callback runs. The occasion then waits.
     *
     * @param checkpoint the checkpoint
     * @return why the occasion cannot resume, or {@code null} if it can
     */
    @Nullable String restore(OccasionCheckpoint checkpoint) {
        if (checkpoint.moment() == null) {
            return "its moment has no name";
        }

        var index = this.namedMoment(checkpoint.moment());
        if (index < 0) {
            return "it has no moment " + checkpoint.moment() + " any more";
        }

        var moment = this.moments.get(index);
        if (!moment.canResume()) {
            return "its moment " + checkpoint.moment() + " has no onResume";
        }

        this.changeMoment(index);
        this.hadStart = this.moments.subList(0, index).stream().anyMatch(before -> before.startPosition.get() != null);
        moment.restoreTick(checkpoint.momentTick());
        this.tick.set(checkpoint.occasionTick());
        this.waiting.set(true);

        for (var member : checkpoint.members()) {
            var reference = member.player();
            if (this.memberSet.add(reference)) {
                this.members.add(reference);
            }

            if (member.moved()) {
                this.moved.add(reference);
            }

            if (member.recovery() != null) {
                this.specificRecoveryPositions.put(reference, member.recovery());
            }
        }

        return null;
    }

    /**
     * Ends the wait: the occasion ticks and gets events again. A member who is not online counts as logged out from now on, and
     * goes to the start position when they log in.
     *
     * @param unstable {@code true} if a crash in the next minute must not make the occasion resume again
     */
    void release(boolean unstable) {
        this.waiting.set(false);
        this.unstableTicks.set(unstable ? UNSTABLE_TICKS : 0);

        for (var member : this.members) {
            if (member.entity() != null) {
                continue;
            }

            this.awaited.add(member);
            if (this.tracksLogouts.get()) {
                this.logouts.put(member, System.currentTimeMillis());
            }
        }
    }

    /**
     * Sends the online members to the start position and runs the {@code onResume} of the current moment. A member who is still
     * in the level where the teardown of the addon left them stays where they are.
     *
     * @param places the level of each member who was online at the teardown, empty after a start of the server
     */
    void resume(Map<PlayerReference, ResourceKey<Level>> places) {
        for (var member : this.members) {
            var player = member.entity();
            if (player != null && !player.level().dimension().equals(places.get(member))) {
                this.teleportToNearestStart(member);
            } else if (player != null && this.moved.contains(member)) {
                OccasionManager.movedBy(member, this);
            }
        }

        var moment = this.currentMoment();
        if (moment != null) {
            moment.resume();
        }
    }

    /**
     * Checks if a member was not online when the occasion resumed, and did not come back since.
     *
     * @param member the member
     * @return {@code true} if the occasion still waits for the member
     */
    boolean awaits(PlayerReference member) {
        return this.awaited.contains(member);
    }

    /**
     * Brings a member who comes back after the occasion resumed to the start position.
     *
     * @param member the online member
     * @return {@code false} if no moment so far has a start position
     */
    boolean welcomeLate(PlayerReference member) {
        this.awaited.remove(member);
        return this.teleportToNearestStart(member);
    }

    /**
     * Teleports a member to the start position of the current moment, or of the nearest moment before it that has one.
     *
     * @param member the member
     * @return {@code false} if no such moment has a start position
     */
    private boolean teleportToNearestStart(PlayerReference member) {
        var start = this.nearestStart();
        if (start == null) {
            return false;
        }

        this.move(member, start);
        return true;
    }

    /**
     * @return the start position of the current moment, or of the nearest moment before it that has one, or {@code null}
     */
    private @Nullable LevelPosition nearestStart() {
        for (var i = Math.min(this.currentMomentOrdinal(), this.moments.size() - 1); i >= 0; i--) {
            var start = this.moments.get(i).startPosition.get();
            if (start != null) {
                return start;
            }
        }
        return null;
    }

    /**
     * Checks if the members can go to the start position when the occasion resumes.
     *
     * @return {@code false} if its level is not loaded or is being removed. {@code true} if there is no start position.
     */
    boolean startAcceptsPlayers() {
        var start = this.nearestStart();
        return start == null || start.level() != null && RuntimeLevels.acceptsPlayers(start.levelKey());
    }

    /**
     * @return {@code true} if every member is online and alive
     */
    boolean allMembersBack() {
        for (var member : this.members) {
            var player = member.entity();
            if (player == null || player.isDeadOrDying()) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return {@code true} if a member is online
     */
    boolean anyMemberOnline() {
        for (var member : this.members) {
            if (member.entity() != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes a member without a teleport and without a callback, because another occasion has the player now.
     *
     * @param member the member
     */
    void forget(PlayerReference member) {
        this.members.remove(member);
        this.memberSet.remove(member);
        this.moved.remove(member);
        this.awaited.remove(member);
        this.specificRecoveryPositions.remove(member);
        OccasionManager.removePlayer(member, this);
    }

    /**
     * Finds the moment with the name.
     *
     * @param name the name
     * @return the index of the moment, or {@code -1} if there is none
     */
    private int namedMoment(String name) {
        for (var i = 0; i < this.moments.size(); i++) {
            if (name.equals(this.moments.get(i).name())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Saves that the current moment changed or that the occasion completed, before the callback for it runs. Does nothing if
     * the occasion has no type.
     */
    private void saveMoment() {
        if (this.type != null) {
            OccasionCheckpoints.write(this);
        }
    }

    /**
     * Ends the wait of an occasion that waits, because the addon changes its moment itself.
     */
    private void endWait() {
        if (this.waiting()) {
            OccasionResumes.release(this);
        }
    }

    /**
     * @return {@code true} if the occasion resets and runs again after it completes
     */
    public boolean repeats() {
        return this.repeats.get();
    }

    /**
     * Removes all members. If the occasion repeats, also resets the ticks and all moments. It does not start the
     * first moment. {@link #incrementMoment()} and {@link #complete()} start it after they reset a repeating
     * occasion.
     */
    public void reset() {
        Callbacks.runAll(this::removeAllMembers, this::resetMoments);
    }

    /**
     * Goes back to the first moment and forgets the recovery positions of single players, if the occasion repeats.
     */
    private void resetMoments() {
        if (this.repeats()) {
            this.resetTick();
            this.changeMoment(0);
            this.specificRecoveryPositions.clear();
            this.hadStart = false;

            for (var moment : this.moments) {
                moment.reset();
            }
        }
    }

    /**
     * @return {@code true} if the occasion is not completed
     */
    public boolean active() {
        return !this.completed();
    }

    /**
     * @return {@code true} if the occasion has gone past its last moment
     */
    public boolean completed() {
        return this.currentMoment.get() >= this.moments.size();
    }

    /**
     * @param members any objects that {@link PlayerReference#find(Object)} accepts. Other objects are ignored.
     * @return the number of players that were not members before
     */
    public int addMembers(Object... members) {
        var added = new AtomicInteger(0);
        for (var member : members) {
            var reference = PlayerReference.find(member);
            if (reference == null || this.memberSet.contains(reference)) {
                continue;
            }

            this.members.add(reference);
            this.memberSet.add(reference);
            if (!this.waiting() && this.hasPlaceFor(reference)) {
                OccasionResumes.leave(reference);
            }

            OccasionManager.addPlayer(reference, this);
            this.checkpoint();
            this.onPlayerAdded.get().accept(reference, this);
            this.onPlayerChanged.get().accept(reference, this);
            var moment = this.currentMoment();
            if (moment != null) {
                moment.onPlayerAdded.get().accept(reference, moment);
                moment.onPlayerChanged.get().accept(reference, moment);
            }

            added.getAndIncrement();
        }
        return added.get();
    }

    /**
     * Checks if the player is a member of this occasion. Event handlers with a player getter run only for members.
     *
     * @param player the player from the event
     * @return {@code true} if the player is a member
     */
    @Override
    public boolean playerValid(Player player) {
        return this.isMember(player);
    }

    /**
     * Checks if the player is a member of this occasion.
     *
     * @param reference any object that {@link PlayerReference#find(Object)} accepts
     * @return {@code true} if the player is a member. {@code false} if the object is not a valid player reference.
     */
    public boolean isMember(Object reference) {
        var player = PlayerReference.find(reference);
        return player != null && this.memberSet.contains(player);
    }

    /**
     * Inserts the moment at the index. The moments after it move up by one, and their ordinals change to match. If the
     * occasion runs and the index is at or before the current moment, the current moment stays the same moment.
     *
     * @param index the position of the moment in the sequence
     * @param moment the moment to add
     * @return the moment
     * @throws IllegalArgumentException if another moment of the occasion has the name of the moment
     */
    public Moment addMoment(int index, Moment moment) {
        if (moment.name() != null && this.namedMoment(moment.name()) >= 0) {
            throw new IllegalArgumentException("The occasion already has a moment " + moment.name());
        }

        this.moments.add(index, moment);
        var current = this.currentMoment.get();
        if (current > 0 || this.tick.get() > 0) {
            if (index <= current && current < this.moments.size() - 1) {
                this.currentMoment.incrementAndGet();
            }
        }

        for (var i = index; i < this.moments.size(); i++) {
            var later = this.moments.get(i);
            this.momentMap.put(later.uuid(), Pair.of(i, later));
        }

        return moment;
    }

    /**
     * @return the live list of members, not a copy
     */
    protected List<PlayerReference> membersDirect() {
        return this.members;
    }

    /**
     * Runs the action for each member, online or offline.
     *
     * @param forEach runs for each member
     */
    public void forEachMember(Consumer<PlayerReference> forEach) {
        for (var reference : this.members) {
            forEach.accept(reference);
        }
    }

    /**
     * @param forEach runs for each online member
     * @param orElse runs for each offline member. Can be null.
     */
    public void forEachMember(Consumer<ServerPlayer> forEach, @Nullable Consumer<PlayerReference> orElse) {
        for (var reference : this.members) {
            var player = reference.entity();
            if (player != null) {
                forEach.accept(player);
            } else if (orElse != null) {
                orElse.accept(reference);
            }
        }
    }

    /**
     * Sends the message to all members with {@link MessageUtils#send}.
     *
     * @param message the message to send
     * @param <T> the type of the message
     */
    public <T> void send(T message) {
        MessageUtils.send(message, this.members);
    }

    /**
     * @return the current moment, or {@code null} when the occasion is completed
     */
    public @Nullable Moment currentMoment() {
        return this.completed() ? null : this.moments.get(this.currentMomentOrdinal());
    }

    /**
     * @return the index of the current moment. It is equal to or more than {@link #momentCount()} when the occasion
     *     is completed.
     */
    public int currentMomentOrdinal() {
        return this.currentMoment.get();
    }

    /**
     * Gets the moment with the UUID.
     *
     * @param uuid the UUID of the moment
     * @return the moment, or {@code null} when the moment is not part of this occasion
     */
    public @Nullable Moment moment(UUID uuid) {
        if (!this.momentMap.containsKey(uuid)) {
            return null;
        }
        return this.momentMap.get(uuid).getB();
    }

    /**
     * Gets the moment at the index.
     *
     * @param ordinal the index of the moment
     * @return the moment, or {@code null} when the index is out of range
     */
    public @Nullable Moment moment(int ordinal) {
        if (ordinal < 0 || ordinal >= this.moments.size()) {
            return null;
        }
        return this.moments.get(ordinal);
    }

    /**
     * @return -1 when the moment is not part of this occasion
     */
    public int momentOrdinal(Moment moment) {
        if (!this.momentMap.containsKey(moment.uuid())) {
            return -1;
        }
        return this.momentMap.get(moment.uuid()).getA();
    }

    /**
     * Ends the current moment and starts the next one.
     *
     * @return {@code true} if there is no next moment, or if the start of the next moment completed an occasion that does not
     *     repeat. The occasion then ran its completion callback once and reset. A repeating occasion then starts its first
     *     moment again. Also {@code true} if the occasion completes already, for example because {@code onEnd} completed it.
     */
    public boolean incrementMoment() {
        if (this.isOver()) {
            return true;
        }

        this.endWait();
        var completionsBefore = this.completions;
        var prevMoment = this.currentMoment();
        if (prevMoment != null) {
            if (!this.end(prevMoment)) {
                return this.completions != completionsBefore;
            }

            prevMoment.updateBossBar(ServerBossEvent::removeAllPlayers);
            this.forEachMember(member -> prevMoment.updateIndividualBossBar(member, ServerBossEvent::removeAllPlayers));
        }

        this.changeMoment(this.currentMomentOrdinal() + 1);
        this.saveMoment();

        var nextMoment = this.currentMoment();
        if (nextMoment != null) {
            nextMoment.onStart.get().accept(nextMoment);
            return this.completed();
        }

        this.runCompletion();
        return true;
    }

    /**
     * Ends the current moment and starts the moment at the index. Both moments are reset, so the new moment starts with
     * a tick count of 0 and shows its boss bars again.
     *
     * @return {@code false} when the index is out of range. Then nothing changes. If {@code onEnd} completes the occasion or
     *     changes the moment itself, that counts and this changes nothing more.
     */
    public boolean gotoMoment(int index) {
        if (index < 0 || index >= this.momentCount()) {
            return false;
        }

        this.endWait();
        var prevMoment = this.currentMoment();
        if (prevMoment != null) {
            if (!this.end(prevMoment)) {
                return true;
            }

            prevMoment.reset();
        }

        this.changeMoment(index);

        var nextMoment = this.currentMoment();
        if (nextMoment != null) {
            nextMoment.reset();
            this.saveMoment();
            nextMoment.onStart.get().accept(nextMoment);
        }

        return true;
    }

    /**
     * Ends the current moment, runs the completion callback and resets the occasion. The reset removes all members.
     * A repeating occasion then starts its first moment again. Does nothing if the occasion completes or completed already, so
     * the callbacks that run at the end can call this. The {@code onEnd} of the current moment runs once, also if it calls this.
     */
    public void complete() {
        if (this.isOver()) {
            return;
        }

        this.completing = true;
        try {
            this.endWait();
            var moment = this.currentMoment();
            if (moment != null) {
                this.end(moment);
                moment.updateBossBar(ServerBossEvent::removeAllPlayers);
                this.forEachMember(member -> moment.updateIndividualBossBar(member, ServerBossEvent::removeAllPlayers));
            }

            this.changeMoment(this.momentCount());
            this.saveMoment();
            this.runCompletion();
        } finally {
            this.completing = false;
        }
    }

    /**
     * Runs the {@code onEnd} of the current moment, unless it runs already. Remembers if the moment had a start position.
     *
     * @param moment the current moment
     * @return {@code false} if {@code onEnd} completed the occasion or changed the moment, so that the caller must not go on
     */
    private boolean end(Moment moment) {
        if (moment.startPosition.get() != null) {
            this.hadStart = true;
        }

        if (this.ending == moment) {
            return true;
        }

        var changesBefore = this.momentChanges;
        this.ending = moment;
        try {
            moment.onEnd.get().accept(moment);
        } finally {
            this.ending = null;
        }

        return this.momentChanges == changesBefore;
    }

    /**
     * Makes a moment the current one, also if it is the current one already and starts again.
     *
     * @param ordinal the index of the moment, or {@link #momentCount()} to complete the occasion
     */
    private void changeMoment(int ordinal) {
        this.currentMoment.set(ordinal);
        this.momentChanges++;
        this.ending = null;
    }

    /**
     * @return {@code true} while the occasion completes, and after it completed if it does not repeat
     */
    private boolean isOver() {
        return this.completing || this.completions > 0 && this.completed();
    }

    /**
     * @return how many times the occasion completed
     */
    int completions() {
        return this.completions;
    }

    /**
     * Records an action in the context of the addon that owns this occasion, which runs when the addon is torn down.
     *
     * @param context the context of the addon
     * @param action the action
     */
    void recordTeardown(AddonContext context, Runnable action) {
        context.record(action);
        this.owner = context.addonId();
        this.teardown = () -> context.forget(action);
    }

    /**
     * Forgets the action of {@link #recordTeardown}, because the occasion ended, so that the context does not keep the
     * occasion in memory.
     */
    void forgetTeardown() {
        if (this.teardown != null) {
            this.teardown.run();
            this.teardown = null;
        }
    }

    /**
     * Runs the completion callback, then resets the occasion. If it repeats, starts its first moment again. A callback that
     * throws stops none of this, so that no member stays in the arena. The exception is thrown at the end.
     */
    private void runCompletion() {
        this.completing = true;
        this.completions++;
        Callbacks.runAll(
                () -> this.onComplete.get().accept(this),
                this::reset,
                () -> this.completing = false,
                this::restart
        );
    }

    /**
     * Logs an exception of a callback or handler of this occasion with the addon or the type of the occasion, at most one line
     * for each type of exception and minute.
     *
     * @param failure the exception
     */
    void logFailure(Throwable failure) {
        var now = System.nanoTime();
        var last = this.failures.get(failure.getClass());
        if (last != null && now - last < FAILURE_LOG_NANOS) {
            return;
        }

        this.failures.put(failure.getClass(), now);
        var source = this.type != null ? "of the type " + this.type : this.owner != null ? "of the addon " + this.owner : this.uuid.toString();
        AtlantisLogger.error("The occasion " + source + " failed", failure);
    }

    /**
     * Starts the first moment again if the occasion repeats.
     */
    private void restart() {
        if (this.repeats()) {
            this.saveMoment();
            this.init();
        }
    }

    /**
     * Removes the player. A member that the occasion moved goes to their recovery position, or at their next login if they are
     * offline: the occasion sent them to the start of a moment, the current moment or one that ran before it has a start
     * position, or a recovery position is set. Any other member, such as one in a queue, stays where they are. If another
     * occasion that runs has a place for the member, they stay there, or go to the start of its current moment.
     *
     * @return {@code false} when the player is not a member
     */
    public boolean removeMember(Object reference) {
        var moment = this.currentMoment();
        var player = PlayerReference.find(reference);
        if (player == null || !this.members.remove(player)) {
            return false;
        }

        this.removePlayer(moment, player);
        return true;
    }

    /**
     * Removes each member as {@link #removeMember(Object)} does. A callback that
     * throws for one player does not stop the removal of the others. The exception is thrown at the end.
     */
    public void removeAllMembers() {
        var moment = this.currentMoment();
        Callbacks.runAll(
                () -> Callbacks.forEach(this.members, player -> {
                    if (this.members.remove(player)) {
                        this.removePlayer(moment, player);
                    }
                }),
                this.members::clear,
                this::checkpoint
        );
    }

    /**
     * Removes the player from the member set and the manager, and brings them back with
     * {@link #bringBack(PlayerReference)} if the occasion moved them. Does not remove the player from the member list. The checkpoint is written again after the callbacks, so that it holds what they changed also while the
     * server stops.
     *
     * @param moment the current moment, or {@code null} when there is none
     * @param player the player to remove
     */
    private void removePlayer(@Nullable Moment moment, PlayerReference player) {
        var moved = this.movedUntilNow(player);
        this.memberSet.remove(player);
        this.logouts.remove(player);
        this.moved.remove(player);
        this.awaited.remove(player);
        OccasionResumes.forgetMark(this, player);
        OccasionManager.removePlayer(player, this);
        this.checkpoint();
        if (moved) {
            this.bringBack(player);
        }

        Callbacks.runAll(
                () -> this.onPlayerRemoved.get().accept(player, this),
                () -> this.onPlayerChanged.get().accept(player, this),
                () -> {
                    if (moment != null) {
                        moment.removePlayer(player);
                    }
                },
                this::checkpoint
        );
    }

    /**
     * Checks if the occasion moved a member who leaves. The start position of a moment that is over counts too, because an addon
     * can teleport its members itself.
     *
     * @param member the member
     * @return {@code true} if the member goes to the recovery position
     */
    private boolean movedUntilNow(PlayerReference member) {
        return this.hadStart || this.moves(member);
    }

    /**
     * Teleports a player who left to their recovery position. If the occasion that moved them last still runs, they stay. If
     * another occasion that runs has a place for them, they go to the start of its current moment. If the player is offline, the position is stored in
     * {@link OccasionRecovery}.
     *
     * @param player the player
     */
    private void bringBack(PlayerReference player) {
        var recovery = this.recoveryPosition(player);
        if (player.entity() == null) {
            OccasionRecovery.add(player, recovery);
            return;
        }

        if (OccasionManager.isInPlace(player)) {
            return;
        }

        var other = OccasionManager.placeOf(player);
        var moment = other == null ? null : other.currentMoment();
        if (moment != null && moment.startPosition.get() != null) {
            other.teleportToStart(player);
        } else {
            OccasionRecovery.restore(player, recovery);
        }
    }

    /**
     * @return the number of members
     */
    public int memberCount() {
        return this.memberSet.size();
    }

    /**
     * @return the number of moments
     */
    public int momentCount() {
        return this.moments.size();
    }

    /**
     * Teleports the player to the start position of the current moment. Does nothing when there is no current moment
     * or it has no start position.
     *
     * @param reference any object that {@link PlayerReference#get(Object)} accepts
     */
    public void teleportToStart(Object reference) {
        var moment = this.currentMoment();
        if (moment != null) {
            var startPosition = moment.startPosition.get();
            if (startPosition != null) {
                this.move(PlayerReference.get(reference), startPosition);
            }
        }
    }

    /**
     * Teleports a player to a start position and records that this occasion moved them. The player leaves each occasion that
     * waits and would move them away from there.
     *
     * @param player the player
     * @param startPosition the start position
     */
    private void move(PlayerReference player, LevelPosition startPosition) {
        if (!this.waiting()) {
            OccasionResumes.leave(player);
        }

        startPosition.teleport(player);
        if (this.isMember(player)) {
            OccasionManager.movedBy(player, this);
        }

        if (this.moved.add(player)) {
            this.checkpoint();
        }
    }

    /**
     * Teleports all members to the start position of the current moment. Does nothing when there is no current moment
     * or it has no start position.
     */
    public void teleportAllToStart() {
        var moment = this.currentMoment();
        if (moment != null) {
            var startPosition = moment.startPosition.get();
            if (startPosition != null) {
                for (var reference : this.membersDirect()) {
                    this.move(reference, startPosition);
                }
            }
        }
    }

    /**
     * Gets the position where the player goes when they are removed.
     *
     * @param reference any object that {@link PlayerReference#get(Object)} accepts
     * @return the specific recovery position of the player, or the recovery position of the occasion when it has none.
     *     If the occasion has none too, the spawn point of the overworld now.
     */
    public LevelPosition recoveryPosition(Object reference) {
        var chosen = this.chosenRecoveryPosition(PlayerReference.get(reference));
        return chosen != null ? chosen : ServerUtils.spawnPoint();
    }

    /**
     * Gets the recovery position that was set for the member or for the occasion.
     *
     * @param member the member
     * @return the position, or {@code null} if none was set, so that the member goes to the world spawn
     */
    private @Nullable LevelPosition chosenRecoveryPosition(PlayerReference member) {
        var specific = this.specificRecoveryPositions.get(member);
        return specific != null ? specific : this.recoveryPosition.get();
    }

    /**
     * Makes the mark that the player data of a member gets while the occasion moves the member.
     *
     * @param member the member
     * @return the mark with the UUID of this occasion and the recovery position that was set
     */
    OccasionMark mark(PlayerReference member) {
        return new OccasionMark(this.uuid, this.type == null ? null : this.type.key(), this.chosenRecoveryPosition(member), false);
    }

    /**
     * Checks if the occasion moves the member: it sent the member to the start of a moment, the current moment has a start
     * position, or a recovery position was set for the member or the occasion. Another member, such as a player who waits
     * in a queue, stays where they are.
     *
     * @param member the member
     * @return {@code true} if the member must go to the recovery position when the occasion ends without them
     */
    boolean moves(PlayerReference member) {
        if (this.hasPlaceFor(member)) {
            return true;
        }
        return this.recoveryPosition.get() != null || this.specificRecoveryPositions.containsKey(member);
    }

    /**
     * Checks if the occasion has a place for a member: it sent the member to the start of a moment, or the current moment
     * has a start position.
     *
     * @param member the member
     * @return {@code true} if the member can stay in the occasion or go to the start of its current moment
     */
    boolean hasPlaceFor(PlayerReference member) {
        var moment = this.currentMoment();
        return this.moved.contains(member) || moment != null && moment.startPosition.get() != null;
    }

    /**
     * Sets a recovery position for one player. It replaces the recovery position of the occasion for that player.
     * {@link #reset()} clears it when the occasion repeats.
     *
     * @param reference any object that {@link PlayerReference#get(Object)} accepts
     * @param position the recovery position of the player
     */
    public void setSpecificRecoveryPosition(Object reference, LevelPosition position) {
        this.specificRecoveryPositions.put(PlayerReference.get(reference), position);
        this.checkpoint();
    }

    /**
     * Teleports the player to their recovery position. Does not remove the player.
     *
     * @param reference any object that {@link PlayerReference#get(Object)} accepts
     */
    public void teleportToRecovery(Object reference) {
        this.recoveryPosition(reference).teleport(PlayerReference.get(reference));
    }

    /**
     * Checks if the occasion gets no ticks and no events now: it waits for its members, or it has a type and the server stops, so
     * that its state is already saved.
     *
     * @return {@code true} if the occasion does not run now
     */
    private boolean paused() {
        return this.waiting() || this.type != null && OccasionCheckpoints.isStopped();
    }

    /**
     * Runs the handlers of this occasion for the event, then passes the event to the current moment. An occasion that waits
     * gets no events, and neither does one of an {@link OccasionType} while the server stops.
     *
     * @param payload the event payload
     * @param <Payload> the type of the event payload
     */
    @Override
    public <Payload extends EventPayload> void handleEvent(Payload payload) {
        if (this.paused()) {
            return;
        }

        super.handleEvent(payload);
        var moment = this.currentMoment();
        if (moment != null) {
            moment.handleEvent(payload);
        }
    }

    /**
     * Sets the tick counter to 0.
     */
    public void resetTick() {
        this.tick.set(0);
    }

    /**
     * @return the number of ticks since the occasion started or was last reset
     */
    public long currentTick() {
        return this.tick.get();
    }

    /**
     * Ticks the occasion and its current moment, then runs the tick callback. A completed occasion that repeats
     * resets instead. An occasion that waits does nothing. The first tick is saved at its end, because a checkpoint of tick 0 is
     * from a start that did not finish.
     *
     * @return {@code true} if the occasion is completed and does not repeat, so that the manager removes it
     */
    protected boolean tick() {
        if (this.paused()) {
            return false;
        }

        if (this.unstableTicks.get() > 0 && this.unstableTicks.decrementAndGet() == 0) {
            this.checkpoint();
        }

        if (!this.completed()) {
            if (this.tick.incrementAndGet() == 1) {
                this.checkpoint();
            }

            var moment = this.currentMoment();
            if (moment != null) {
                moment.tick();
            }

            this.onTick.get().accept(this.currentTick(), this);
            return false;
        }

        if (this.repeats()) {
            this.reset();
            return false;
        }

        return true;
    }

    /**
     * Gets the hash code of the UUID of this occasion.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return this.uuid.hashCode();
    }

    /**
     * Checks if the object is an occasion with the same UUID.
     *
     * @param obj the object to compare with
     * @return {@code true} if the UUIDs are equal
     */
    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }

        if (!(obj instanceof Occasion other)) {
            return false;
        }

        return this.uuid.equals(other.uuid);
    }

    /**
     * @return {@code Occasion(<uuid>)}
     */
    @Override
    public String toString() {
        return "Occasion(" + this.uuid + ")";
    }

    /**
     * Creates a builder for a new occasion with a random UUID.
     *
     * @return the builder
     */
    public static Builder builder() {
        return new Builder(new Occasion(UUID.randomUUID(), null, new CompoundTag()));
    }

    /**
     * Builds an {@link Occasion}. Call {@link #build()} to register and start it.
     */
    public static class Builder {

        private final Occasion occasion;

        /**
         * Creates a builder for a new occasion and adds the default login and logout handlers.
         *
         * @param occasion the occasion
         */
        Builder(Occasion occasion) {
            this.occasion = occasion;
            this.defaultLoginLogoutHandlers();
        }

        /**
         * Creates a builder for a moment of this occasion.
         *
         * @return the moment builder
         */
        public Moment.Builder newMoment() {
            return Moment.builder(this, null);
        }

        /**
         * Creates a builder for a moment with a name. An occasion of an {@link OccasionType} finds its moment by the name when it
         * resumes, so do not change the name.
         *
         * @param name the name, which no other moment of this occasion has
         * @return the moment builder
         */
        public Moment.Builder newMoment(String name) {
            return Moment.builder(this, Objects.requireNonNull(name, "name"));
        }

        /**
         * Sets how long an occasion of an {@link OccasionType} waits for its members after a start of the server. It resumes when
         * all of them are back, and at the end of this time if at least one is. The time counts ticks of the server, 20 for each
         * second. The factory sets it again at each start.
         *
         * @param window the time, 2 minutes by default
         * @return this builder
         * @throws IllegalArgumentException if the time is negative
         */
        public Builder rejoinWindow(Duration window) {
            if (window.isNegative()) {
                throw new IllegalArgumentException("The time to wait for members is negative: " + window);
            }

            this.occasion.rejoinTicks.set(window.toMillis() / 50);
            return this;
        }

        /**
         * @return the occasion that this builder builds
         */
        protected Occasion occasion() {
            return this.occasion;
        }

        /**
         * Makes the occasion reset and run again after it completes. Otherwise, it is removed after it completes.
         */
        public Builder repeats() {
            this.occasion.repeats.set(true);
            return this;
        }

        /**
         * Makes the occasion run once. It is removed after it completes. This is the default.
         *
         * @return this builder
         */
        public Builder single() {
            this.occasion.repeats.set(false);
            return this;
        }

        /**
         * Sets where removed members go.
         *
         * @param level the level of the position
         * @param position the position in the level
         * @return this builder
         */
        public Builder recoveryPosition(ConfigurableLevel level, LocalPosition position) {
            return this.recoveryPosition(LevelPosition.of(level, position));
        }

        /**
         * Sets where members go that the occasion moved. The default is the overworld spawn point at the time of the removal.
         * If an addon teleports its members itself, and no moment has a start position, set this, because the members stay in the
         * arena else.
         */
        public Builder recoveryPosition(LevelPosition position) {
            this.occasion.recoveryPosition.set(position);
            return this;
        }

        /**
         * Also registers the event with {@link OccasionManager}.
         *
         * @param playerGetter gets the player from the event. If it is not null, the handlers for this event run only
         *     when the player is a member. The last getter for an event applies to all of its handlers.
         */
        public <Payload extends EventPayload> Builder eventHandler(
                Key<UEvent<Payload>> event,
                EventConsumer<Payload, Occasion> handler,
                @Nullable Function<Payload, ? extends Player> playerGetter
        ) {
            this.occasion.addEventHandler(event, handler, playerGetter);
            OccasionManager.registerEventHandlers(event);

            return this;
        }

        /**
         * Adds a handler that runs for every occurrence of the event, with no player check. Also registers the event
         * with {@link OccasionManager}.
         *
         * @param event the key of the event
         * @param handler the handler to run
         * @param <Payload> the type of the event payload
         * @return this builder
         */
        public <Payload extends EventPayload> Builder eventHandler(
                Key<UEvent<Payload>> event,
                EventConsumer<Payload, Occasion> handler
        ) {
            return this.eventHandler(event, handler, null);
        }

        /**
         * Removes all handlers of the occasion for the event.
         *
         * @param event the key of the event
         * @param <Payload> the type of the event payload
         * @return this builder
         */
        public <Payload extends EventPayload> Builder clearEventHandlers(Key<UEvent<Payload>> event) {
            this.occasion.clearEventHandlers(event);
            if ((Key<?>) event == UEvent.LOG_OUT) {
                this.occasion.tracksLogouts.set(false);
            }

            return this;
        }

        /**
         * The builder adds these handlers by default. They record when members log in and out, so that the timeout of
         * the current moment can remove members that stay offline. The logout time belongs to the occasion, so it
         * stays when the moment changes.
         *
         * @return this builder
         */
        public Builder defaultLoginLogoutHandlers() {
            this.occasion.tracksLogouts.set(true);
            return this
                    .eventHandler(UEvent.LOG_IN,
                            (event, handler) -> handler.logouts.remove(PlayerReference.get(event.player())),
                            PlayerEventPayload::player
                    )
                    .eventHandler(UEvent.LOG_OUT,
                            (event, handler) -> handler.logouts.put(PlayerReference.get(event.player()), System.currentTimeMillis()),
                            PlayerEventPayload::player
                    );
        }

        /**
         * Removes all handlers for {@code LOG_IN} and {@code LOG_OUT}, not only the default ones.
         */
        public Builder noLoginLogoutHandlers() {
            return this.clearEventHandlers(UEvent.LOG_IN).clearEventHandlers(UEvent.LOG_OUT);
        }

        /**
         * Sets the callback that runs when the occasion completes, before it resets.
         *
         * @param onComplete receives the occasion
         * @return this builder
         */
        public Builder onComplete(Consumer<Occasion> onComplete) {
            this.occasion.onComplete.set(onComplete);
            return this;
        }

        /**
         * Sets the callback that runs each tick while the occasion is not completed, after the current moment ticks.
         *
         * @param onTick receives the current tick and the occasion
         * @return this builder
         */
        public Builder onTick(BiConsumer<Long, Occasion> onTick) {
            this.occasion.onTick.set(onTick);
            return this;
        }

        /**
         * Sets the callback that runs when a player becomes a member.
         *
         * @param onPlayerAdded receives the player and the occasion
         * @return this builder
         */
        public Builder onPlayerAdded(BiConsumer<PlayerReference, Occasion> onPlayerAdded) {
            this.occasion.onPlayerAdded.set(onPlayerAdded);
            return this;
        }

        /**
         * Sets the callback that runs when a member is removed.
         *
         * @param onPlayerRemoved receives the player and the occasion
         * @return this builder
         */
        public Builder onPlayerRemoved(BiConsumer<PlayerReference, Occasion> onPlayerRemoved) {
            this.occasion.onPlayerRemoved.set(onPlayerRemoved);
            return this;
        }

        /**
         * Sets the callback that runs when a player is added or removed, after the added or removed callback.
         *
         * @param onPlayerChanged receives the player and the occasion
         * @return this builder
         */
        public Builder onPlayerChanged(BiConsumer<PlayerReference, Occasion> onPlayerChanged) {
            this.occasion.onPlayerChanged.set(onPlayerChanged);
            return this;
        }

        /**
         * Registers the occasion with {@link OccasionManager} and starts its first moment.
         *
         * @return the occasion
         * @throws IllegalStateException in the factory of an {@link OccasionType}, because Atlantis starts the occasion there
         */
        public Occasion build() {
            if (this.occasion.type != null) {
                throw new IllegalStateException("The factory of the occasion type " + this.occasion.type + " must not build the occasion");
            }

            return OccasionManager.add(this.occasion).init();
        }
    }
}

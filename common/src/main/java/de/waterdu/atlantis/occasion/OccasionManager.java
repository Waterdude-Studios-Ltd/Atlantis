package de.waterdu.atlantis.occasion;

import com.google.common.collect.Sets;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionResult;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.VisibleForTesting;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Keeps track of all active occasions and their members. Ticks the occasions and forwards events to them.
 */
public final class OccasionManager {

    private static final OccasionListeners LISTENERS = new OccasionListeners();
    private static final Map<UEvent.Priority, Set<Key<?>>> REGISTERED_HANDLERS = new HashMap<>();
    private static final Set<Occasion> OCCASIONS = Sets.newConcurrentHashSet();
    private static final Map<UUID, Occasion> UUID_MAP = new ConcurrentHashMap<>();
    private static final Map<PlayerReference, Occasion> PLAYER_MAP = new ConcurrentHashMap<>();
    private static final Map<PlayerReference, Occasion> MOVED_LAST = new ConcurrentHashMap<>();
    private static final Map<PlayerReference, OccasionMark> SENT_BACK = new ConcurrentHashMap<>();

    private OccasionManager() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Subscribes the login, logout and tick listeners of the occasions.
     */
    public static void register() {
        LISTENERS.register();
    }

    /**
     * {@link #registerEventHandlers(UEvent.Priority, Key)} with the priority from the settings.
     */
    public static <Payload extends EventPayload> void registerEventHandlers(Key<UEvent<Payload>> event) {
        OccasionManager.registerEventHandlers(Settings.get().getOccasionsDefaultEventHandlerPriority(), event);
    }

    /**
     * Forwards the event to all occasions. Each event is registered only once for each priority. The event handler
     * methods of the builders call this. The forwarder belongs to no addon, because all occasions share it.
     * {@code LOG_IN} and {@code LOG_OUT} are skipped, because {@link OccasionListeners} forwards them already.
     */
    public static <Payload extends EventPayload> void registerEventHandlers(UEvent.Priority priority, Key<UEvent<Payload>> event) {
        if ((Key<?>) event == UEvent.LOG_IN || (Key<?>) event == UEvent.LOG_OUT) {
            return;
        }

        if (OccasionManager.markRegistered(priority, event)) {
            @SuppressWarnings("unchecked")
            Key<UEvent<EventPayload>> castKey = (Key<UEvent<EventPayload>>) (Key<?>) event;
            AddonOwnership.runUnowned(() -> Mods.modLoader().event(castKey).listen(priority, payload -> {
                handleEvent(payload);
                return InteractionResult.PASS;
            }));
        }
    }

    /**
     * Records that the event is forwarded at the priority.
     *
     * @param priority the priority of the forwarder
     * @param event the key of the event
     * @return {@code true} if the event was not forwarded at the priority before
     */
    private static synchronized boolean markRegistered(UEvent.Priority priority, Key<?> event) {
        return REGISTERED_HANDLERS.computeIfAbsent(priority, key -> new HashSet<>()).add(event);
    }

    /**
     * Forwards each event to all occasions, with the priority from the settings.
     *
     * @param events the keys of the events
     */
    @SafeVarargs
    public static void registerEventHandlers(Key<UEvent<?>>... events) {
        OccasionManager.registerEventHandlers(Settings.get().getOccasionsDefaultEventHandlerPriority(), events);
    }

    /**
     * Forwards each event to all occasions, with the priority from the settings.
     *
     * @param events the events
     */
    public static void registerEventHandlers(UEvent<?>... events) {
        OccasionManager.registerEventHandlers(Settings.get().getOccasionsDefaultEventHandlerPriority(), events);
    }

    /**
     * Forwards each event to all occasions. Each event is registered only once for each priority.
     *
     * @param priority the priority of the listeners
     * @param events the keys of the events
     */
    @SafeVarargs
    public static void registerEventHandlers(UEvent.Priority priority, Key<UEvent<?>>... events) {
        for (var eventKey : events) {
            registerEventHandlers(priority, eventKey);
        }
    }

    /**
     * Forwards each event to all occasions. Each event type is registered only once for each priority.
     *
     * @param priority the priority of the listeners
     * @param events the events
     */
    public static void registerEventHandlers(UEvent.Priority priority, UEvent<?>... events) {
        for (var event : events) {
            Key<?> type = event.eventType();
            if (type == UEvent.LOG_IN || type == UEvent.LOG_OUT) {
                continue;
            }

            if (OccasionManager.markRegistered(priority, event.eventType())) {
                @SuppressWarnings("unchecked")
                UEvent<EventPayload> castEvent = (UEvent<EventPayload>) event;
                AddonOwnership.runUnowned(() -> castEvent.listen(priority, payload -> {
                    handleEvent(payload);
                    return InteractionResult.PASS;
                }));
            }
        }
    }

    /**
     * Passes the event to every occasion. A handler that throws does not keep the event from the other occasions. The
     * exception is logged with its occasion.
     *
     * @param payload the event payload
     */
    public static void handleEvent(EventPayload payload) {
        OccasionManager.forEachOccasion(occasion -> occasion.handleEvent(payload));
    }

    /**
     * Registers the occasion so that it ticks and gets events. If an addon builds it, the teardown of the addon stops
     * it.
     *
     * @param occasion the occasion to add
     * @return the occasion
     */
    static Occasion add(Occasion occasion) {
        OCCASIONS.add(occasion);
        UUID_MAP.put(occasion.uuid(), occasion);

        var addon = AddonOwnership.callerAddon();
        if (addon != null) {
            occasion.recordTeardown(AddonContext.of(addon), () -> OccasionManager.discard(occasion));
        }

        return occasion;
    }

    /**
     * Stops an occasion at once, for example because the addon that built it is torn down. No callback runs, and the boss
     * bars of its current moment are hidden. At the next tick, the online members that the occasion moved go to their
     * recovery positions, unless an occasion moves them again by then, for example because the setup of a reload added
     * them. Offline members go there at their next login. An occasion of an {@link OccasionType} resumes at the next tick if
     * the type is registered again by then.
     *
     * @param occasion the occasion to stop
     */
    static void discard(Occasion occasion) {
        if (!OCCASIONS.contains(occasion)) {
            return;
        }

        OccasionManager.sendBackLater(occasion);
        if (occasion.type() != null && occasion.active()) {
            OccasionResumes.discard(occasion);
        }

        OccasionManager.drop(occasion);
    }

    /**
     * Sends the online members that the occasion moved back at the next {@link #sendBack()}.
     *
     * @param occasion the occasion that ends
     */
    static void sendBackLater(Occasion occasion) {
        for (var reference : occasion.membersDirect()) {
            if (OccasionManager.movingOccasion(reference) == occasion && reference.entity() != null) {
                SENT_BACK.putIfAbsent(reference, occasion.mark(reference));
            }
        }
    }

    /**
     * Unregisters an occasion and hides the boss bars of its current moment. No callback runs, and no member is teleported.
     *
     * @param occasion the occasion
     */
    static void drop(Occasion occasion) {
        OccasionManager.remove(occasion);
        var moment = occasion.currentMoment();
        if (moment != null) {
            moment.reset();
        }
    }

    /**
     * Writes the mark of the player into its data at each save, so that the data tells where the player goes if the
     * occasion does not run at the next login. A player that no occasion moved gets no mark. The mark of an occasion that waits
     * comes first, because the player still has what that occasion gave them, also in a queue. An error is logged and never
     * stops the save of the player.
     *
     * @param reference the player
     * @param loaded the mark that the player object loaded and that no login used yet, or {@code null}
     * @param data the data of the player that is saved
     */
    @ApiStatus.Internal
    public static void saveMark(PlayerReference reference, @Nullable OccasionMark loaded, CompoundTag data) {
        try {
            var waiting = OccasionResumes.mark(reference);
            var occasion = waiting != null ? null : OccasionManager.movingOccasion(reference);
            var kept = waiting != null ? waiting : SENT_BACK.getOrDefault(reference, loaded);
            var mark = occasion != null && !occasion.awaits(reference) ? occasion.mark(reference) : kept;
            if (mark != null) {
                mark.write(data);
            }
        } catch (RuntimeException e) {
            AtlantisLogger.error("Failed to save the occasion of " + reference.uuid() + " in the player data", e);
        }
    }

    /**
     * Finds the active occasion that moves the player. An occasion that has a place for the player comes first, because the
     * player can also be a member of one that only has a recovery position, such as a queue. Of several, the occasion that
     * the player joined last comes first.
     *
     * @param reference the player
     * @return the occasion, or {@code null} if no occasion moves the player
     */
    private static @Nullable Occasion movingOccasion(PlayerReference reference) {
        var occasion = OccasionManager.activeOccasion(reference, candidate -> candidate.hasPlaceFor(reference));
        return occasion != null ? occasion : OccasionManager.activeOccasion(reference, candidate -> candidate.moves(reference));
    }

    /**
     * Finds an active occasion of the player that passes a check and does not wait for its members. The occasion that
     * the player joined last comes first, and the others have no order.
     *
     * @param reference the player
     * @param check the check
     * @return the occasion, or {@code null} if no active occasion of the player passes
     */
    private static @Nullable Occasion activeOccasion(PlayerReference reference, Predicate<Occasion> check) {
        Predicate<Occasion> valid = occasion -> occasion.active() && !occasion.waiting() && occasion.isMember(reference) && check.test(occasion);
        var latest = OccasionManager.getFor(reference);
        if (latest != null && valid.test(latest)) {
            return latest;
        }

        for (var occasion : OCCASIONS) {
            if (valid.test(occasion)) {
                return occasion;
            }
        }
        return null;
    }

    /**
     * Brings a player who logs in out of an arena that they are no longer part of. An entry in {@link OccasionRecovery}
     * comes before the mark in the player data, which it replaces. An entry is dropped if an occasion that runs has a place
     * for the player, for example because the player was removed from a queue while offline and is still in a match. A player
     * who already went to the recovery position and waited there is not teleported again. A member
     * of an occasion that waits goes to its recovery position, and one who comes back after it resumed goes to its start.
     *
     * @param reference the player
     * @param loaded the mark from the player data, or {@code null} if it has none
     */
    static void recoverAtLogin(PlayerReference reference, @Nullable OccasionMark loaded) {
        SENT_BACK.remove(reference);
        var entry = OccasionRecovery.pop(reference);
        if (OccasionManager.welcomeLate(reference, loaded) || OccasionManager.welcomeWaiting(reference, loaded, entry == null ? null : entry.getB())) {
            return;
        }

        if (entry != null && entry.getA() < 0) {
            if (!OccasionManager.returnToOccasion(reference, loaded)) {
                if (loaded == null || !loaded.recovered()) {
                    OccasionRecovery.restore(reference, entry.getB());
                }

                OccasionManager.sentBack(reference, loaded);
            }

            return;
        }

        var mark = entry != null ? new OccasionMark(null, entry.getB()) : loaded;
        if (mark == null) {
            return;
        }

        OccasionManager.recover(reference, mark);
        if (mark.type() != null && !OccasionManager.isIn(reference)) {
            reference.send(Strings.Occasion.Ended.warning());
        }
    }

    /**
     * Brings a member who was not online when their occasion resumed to its start position.
     *
     * @param reference the player
     * @param loaded the mark from the player data, or {@code null} if it has none
     * @return {@code true} if the player is at the start position
     */
    private static boolean welcomeLate(PlayerReference reference, @Nullable OccasionMark loaded) {
        var occasion = OccasionManager.activeOccasion(reference, candidate -> candidate.awaits(reference));
        if (occasion == null || !occasion.welcomeLate(reference)) {
            return false;
        }

        OccasionManager.sentBack(reference, loaded);
        return true;
    }

    /**
     * Brings a member of an occasion that waits to its recovery position. If an occasion that runs has a place for the player,
     * they leave the one that waits instead.
     *
     * @param reference the player
     * @param loaded the mark from the player data, or {@code null} if it has none
     * @param removed the recovery position of an occasion that the player was removed from while offline, or {@code null}
     * @return {@code true} if an occasion waits for the player
     */
    private static boolean welcomeWaiting(PlayerReference reference, @Nullable OccasionMark loaded, @Nullable LevelPosition removed) {
        if (OccasionManager.hasPlace(reference)) {
            OccasionResumes.leave(reference);
            return false;
        }

        return OccasionResumes.welcome(reference, loaded, removed);
    }

    /**
     * Checks if an occasion that runs has a place for a player.
     *
     * @param reference the player
     * @return {@code true} if the player is a member of such an occasion
     */
    static boolean hasPlace(PlayerReference reference) {
        return OccasionManager.placeOf(reference) != null;
    }

    /**
     * Finds an occasion that runs and has a place for a player.
     *
     * @param reference the player
     * @return the occasion, or {@code null} if there is none
     */
    static @Nullable Occasion placeOf(PlayerReference reference) {
        return OccasionManager.activeOccasion(reference, occasion -> occasion.hasPlaceFor(reference));
    }

    /**
     * Records that an occasion teleported a member to its start.
     *
     * @param reference the player
     * @param occasion the occasion
     */
    static void movedBy(PlayerReference reference, Occasion occasion) {
        MOVED_LAST.put(reference, occasion);
    }

    /**
     * Checks if the occasion that teleported a player last still runs and has a place for them.
     *
     * @param reference the player
     * @return {@code true} if the player stands where that occasion wants them
     */
    static boolean isInPlace(PlayerReference reference) {
        var occasion = MOVED_LAST.get(reference);
        return occasion != null && occasion.active() && !occasion.waiting() && occasion.isMember(reference) && occasion.hasPlaceFor(reference);
    }

    /**
     * Calls {@link OccasionType#onSentBack} for an online player whose saved data is from an occasion that they are not in any
     * more. Does nothing if the occasion has no type, the type is not registered, or the player is still a member.
     *
     * @param reference the player
     * @param mark the mark from the saved data, or {@code null} if it has none
     */
    static void sentBack(PlayerReference reference, @Nullable OccasionMark mark) {
        var type = mark == null ? null : OccasionType.find(mark.type());
        var player = reference.entity();
        if (type == null || player == null) {
            return;
        }

        var occasion = mark.occasion() == null ? null : OccasionManager.getFor(mark.occasion());
        if (occasion == null || !occasion.isMember(reference)) {
            type.sentBack(player);
        }
    }

    /**
     * Keeps a player in an active occasion that has a place for them. The player stays where they are if the saved data is
     * from that occasion, else they go to the start of its current moment. An occasion without a start position that did not
     * move the player itself, such as a queue with a recovery position, has no place for them and is passed over.
     *
     * @param reference the player
     * @param loaded the mark from the player data, or {@code null} if it has none
     * @return {@code true} if the player is in their place in an occasion
     */
    private static boolean returnToOccasion(PlayerReference reference, @Nullable OccasionMark loaded) {
        var occasion = OccasionManager.activeOccasion(reference, candidate -> candidate.hasPlaceFor(reference));
        if (occasion == null) {
            return false;
        }

        if (loaded == null || !occasion.uuid().equals(loaded.occasion())) {
            OccasionManager.sentBack(reference, loaded);
            occasion.teleportToStart(reference);
        }

        return true;
    }

    /**
     * Applies a mark to an online player. A member of the occasion of the mark stays where they are. A member of another
     * occasion that moves them, for example because the addon built it again, goes to the start of its current moment.
     * Any other player goes to the recovery position, unless they already went there and waited for the occasion. A recovery
     * position alone also counts as an occasion that moves its members: a player whom an addon adds to a queue with a recovery
     * position before the login stays in the old arena.
     *
     * @param reference the player
     * @param mark the mark
     */
    private static void recover(PlayerReference reference, OccasionMark mark) {
        var own = mark.occasion() == null ? null : OccasionManager.getFor(mark.occasion());
        if (own != null && own.isMember(reference)) {
            return;
        }

        var occasion = OccasionManager.movingOccasion(reference);
        if (occasion != null) {
            OccasionManager.sentBack(reference, mark);
            occasion.teleportToStart(reference);
            return;
        }

        if (!mark.recovered()) {
            var recovery = mark.recovery();
            OccasionRecovery.restore(reference, recovery != null ? recovery : ServerUtils.spawnPoint());
        }

        OccasionManager.sentBack(reference, mark);
    }

    /**
     * Applies the marks of the players whose occasion was discarded since the last tick. A player who left meanwhile has
     * the mark in its data, and the next login applies it.
     */
    private static void sendBack() {
        for (var reference : List.copyOf(SENT_BACK.keySet())) {
            var mark = SENT_BACK.remove(reference);
            if (mark != null && reference.entity() != null && !OccasionManager.welcomeWaiting(reference, mark, null)) {
                OccasionManager.recover(reference, mark);
            }
        }
    }

    /**
     * Reads the checkpoints of the occasions of the last run. If the stop of an earlier world in this process did not reach its
     * end, first forgets that world. Atlantis calls this before {@code SERVER_STARTING}.
     *
     * @param server the server that starts
     */
    @ApiStatus.Internal
    public static void onServerStarting(MinecraftServer server) {
        if (OccasionCheckpoints.isStopped()) {
            OccasionManager.onServerStopped();
        }

        OccasionResumes.clear();
        OccasionCheckpoints.load(server).forEach(OccasionResumes::add);
    }

    /**
     * Builds the occasions of the last run whose type is registered, so that they wait before the first player logs in.
     * Atlantis calls this after {@code SERVER_STARTED}.
     */
    @ApiStatus.Internal
    public static void onServerStarted() {
        OccasionResumes.build();
    }

    /**
     * Saves the exact state of each occasion of a type. Atlantis calls this after {@code SERVER_STOPPING}, before the logouts
     * of the players. An error is logged, so that the stop goes on. A server that an error stops still counts as running here.
     *
     * @param server the server that stops
     */
    @ApiStatus.Internal
    public static void onServerStopping(MinecraftServer server) {
        try {
            OccasionCheckpoints.onServerStopping(server.isRunning());
        } catch (RuntimeException e) {
            AtlantisLogger.error("Failed to save the occasions at the stop of the server", e);
        }
    }

    /**
     * Does what a crash and a start of the server do to one occasion of a type: forgets it, and reads its checkpoint from the
     * disk. Use it only in tests. The test must log the members out before.
     *
     * @param occasion the occasion
     * @param server the server
     * @return {@code true} if the disk had a checkpoint
     */
    @ApiStatus.Internal
    @VisibleForTesting
    public static boolean crash(Occasion occasion, MinecraftServer server) {
        var checkpoints = OccasionCheckpoints.load(server);
        OccasionResumes.release(occasion);
        OccasionManager.drop(occasion);
        for (var checkpoint : checkpoints) {
            if (checkpoint.uuid().equals(occasion.uuid())) {
                OccasionResumes.add(checkpoint);
                return true;
            }
        }
        return false;
    }

    /**
     * Forgets every occasion and member. Atlantis calls this when the server stops, so that the occasions of one world
     * do not run in the next one.
     */
    public static void onServerStopped() {
        OCCASIONS.forEach(Occasion::forgetTeardown);
        OCCASIONS.clear();
        UUID_MAP.clear();
        PLAYER_MAP.clear();
        MOVED_LAST.clear();
        SENT_BACK.clear();
        OccasionResumes.clear();
        OccasionCheckpoints.onServerStopped();
    }

    /**
     * @return {@code true} if an occasion of a type runs
     */
    static boolean runsTyped() {
        return OCCASIONS.stream().anyMatch(occasion -> occasion.type() != null && occasion.active() && !occasion.waiting());
    }

    /**
     * Adds a copy of the data of each occasion of a type that runs or waits, or that completes and then repeats.
     *
     * @param type the key of the type
     * @param data the list to add to
     */
    static void collectData(String type, List<CompoundTag> data) {
        for (var occasion : OCCASIONS) {
            if ((occasion.active() || occasion.repeats()) && occasion.type() != null && type.equals(occasion.type().key())) {
                data.add(occasion.data().copy());
            }
        }
    }

    /**
     * Adds the checkpoint of each occasion of a type that runs.
     *
     * @param checkpoints the list to add to
     */
    static void collectCheckpoints(List<OccasionCheckpoint> checkpoints) {
        for (var occasion : OCCASIONS) {
            if (occasion.type() != null && occasion.active() && !occasion.waiting()) {
                checkpoints.add(occasion.snapshot());
            }
        }
    }

    /**
     * Unregisters the occasion and removes the player mapping of each of its members.
     *
     * @param occasion the occasion to remove
     */
    private static void remove(Occasion occasion) {
        OCCASIONS.remove(occasion);
        UUID_MAP.remove(occasion.uuid());
        occasion.forgetTeardown();

        for (var reference : occasion.membersDirect()) {
            OccasionManager.removePlayer(reference, occasion);
        }
    }

    /**
     * @param uuid the UUID of the occasion, not of a player
     */
    public static @Nullable Occasion getFor(UUID uuid) {
        return UUID_MAP.get(uuid);
    }

    /**
     * Gets the occasion that the player is a member of.
     *
     * @param reference the player
     * @return the occasion, or {@code null} when the player is not a member of one
     */
    public static @Nullable Occasion getFor(PlayerReference reference) {
        return PLAYER_MAP.get(reference);
    }

    /**
     * @return {@code true} if the player is a member of an occasion that is not completed
     */
    public static boolean isIn(PlayerReference reference) {
        var occasion = OccasionManager.getFor(reference);
        return occasion != null && occasion.active();
    }

    /**
     * Records that the player is a member of the occasion. It replaces an earlier occasion of the player.
     *
     * @param reference the player
     * @param occasion the occasion of the player
     */
    static void addPlayer(PlayerReference reference, Occasion occasion) {
        PLAYER_MAP.put(reference, occasion);
    }

    /**
     * Records that the player is a member of an occasion that was built again, unless they are in another occasion now.
     *
     * @param reference the player
     * @param occasion the occasion
     */
    static void addPlayerIfFree(PlayerReference reference, Occasion occasion) {
        PLAYER_MAP.putIfAbsent(reference, occasion);
    }

    /**
     * Removes the record of the occasion of the player, if it is this occasion. A later occasion of the player stays.
     *
     * @param reference the player
     * @param occasion the occasion that the player leaves
     */
    static void removePlayer(PlayerReference reference, Occasion occasion) {
        PLAYER_MAP.remove(reference, occasion);
        MOVED_LAST.remove(reference, occasion);
    }

    /**
     * Resumes the occasions that waited long enough with {@link OccasionResumes#tick()}, sends the members of discarded
     * occasions that did not resume back with {@link #sendBack()}, then ticks every occasion. Removes each
     * occasion that is completed and does not repeat, together with the player mappings of its members. An occasion that
     * throws does not stop the others. The exception is logged with its occasion.
     */
    static void tick() {
        OccasionResumes.tick();
        OccasionManager.sendBack();

        OccasionManager.forEachOccasion(occasion -> {
            if (occasion.tick()) {
                OccasionManager.remove(occasion);
            }
        });
    }

    /**
     * Runs the action for each occasion. An exception is logged with its occasion, and the action goes on with the next one.
     *
     * @param action the action
     */
    private static void forEachOccasion(Consumer<Occasion> action) {
        for (var occasion : OCCASIONS) {
            try {
                action.accept(occasion);
            } catch (RuntimeException | LinkageError e) {
                occasion.logFailure(e);
            }
        }
    }
}

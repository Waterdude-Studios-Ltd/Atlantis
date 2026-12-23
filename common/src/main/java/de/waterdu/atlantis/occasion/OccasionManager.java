package de.waterdu.atlantis.occasion;

import com.google.common.collect.Sets;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionResult;
import org.jetbrains.annotations.ApiStatus;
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
     * Passes the event to every occasion.
     *
     * @param payload the event payload
     */
    public static void handleEvent(EventPayload payload) {
        for (var occasion : OCCASIONS) {
            occasion.handleEvent(payload);
        }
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
            AddonContext.of(addon).record(() -> OccasionManager.discard(occasion));
        }

        return occasion;
    }

    /**
     * Stops an occasion at once, for example because the addon that built it is torn down. No callback runs, and the boss
     * bars of its current moment are hidden. At the next tick, the online members that the occasion moved go to their
     * recovery positions, unless an occasion moves them again by then, for example because the setup of a reload added
     * them. Offline members go there at their next login.
     *
     * @param occasion the occasion to stop
     */
    static void discard(Occasion occasion) {
        if (!OCCASIONS.contains(occasion)) {
            return;
        }

        for (var reference : occasion.membersDirect()) {
            if (OccasionManager.movingOccasion(reference) == occasion && reference.entity() != null) {
                SENT_BACK.putIfAbsent(reference, occasion.mark(reference));
            }
        }

        OCCASIONS.remove(occasion);
        UUID_MAP.remove(occasion.uuid(), occasion);

        for (var reference : occasion.membersDirect()) {
            OccasionManager.removePlayer(reference, occasion);
        }

        var moment = occasion.currentMoment();
        if (moment != null) {
            moment.reset();
        }
    }

    /**
     * Writes the mark of the player into its data at each save, so that the data tells where the player goes if the
     * occasion does not run at the next login. A player that no occasion moved gets no mark. An error is logged and never
     * stops the save of the player.
     *
     * @param reference the player
     * @param loaded the mark that the player object loaded and that no login used yet, or {@code null}
     * @param data the data of the player that is saved
     */
    @ApiStatus.Internal
    public static void saveMark(PlayerReference reference, @Nullable OccasionMark loaded, CompoundTag data) {
        try {
            var occasion = OccasionManager.movingOccasion(reference);
            var mark = occasion != null ? occasion.mark(reference) : SENT_BACK.getOrDefault(reference, loaded);
            if (mark != null) {
                mark.write(data);
            }
        } catch (RuntimeException e) {
            AtlantisLogger.error("Failed to save the occasion of " + reference.uuid() + " in the player data", e);
        }
    }

    /**
     * Finds the active occasion that moves the player. The occasion that the player joined last comes first, because a
     * player can also be a member of an occasion that does not move them, such as a queue.
     *
     * @param reference the player
     * @return the occasion, or {@code null} if no occasion moves the player
     */
    private static @Nullable Occasion movingOccasion(PlayerReference reference) {
        return OccasionManager.activeOccasion(reference, occasion -> occasion.moves(reference));
    }

    /**
     * Finds an active occasion of the player that passes a check. The occasion that the player joined last comes first, and
     * the others have no order.
     *
     * @param reference the player
     * @param check the check
     * @return the occasion, or {@code null} if no active occasion of the player passes
     */
    private static @Nullable Occasion activeOccasion(PlayerReference reference, Predicate<Occasion> check) {
        Predicate<Occasion> valid = occasion -> occasion.active() && occasion.isMember(reference) && check.test(occasion);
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
     * for the player, for example because the player was removed from a queue while offline and is still in a match.
     *
     * @param reference the player
     * @param loaded the mark from the player data, or {@code null} if it has none
     */
    static void recoverAtLogin(PlayerReference reference, @Nullable OccasionMark loaded) {
        SENT_BACK.remove(reference);
        var entry = OccasionRecovery.pop(reference);
        if (entry != null && entry.getA() < 0) {
            if (!OccasionManager.returnToOccasion(reference, loaded)) {
                OccasionRecovery.restore(reference, entry.getB());
            }

            return;
        }

        var mark = entry != null ? new OccasionMark(null, entry.getB()) : loaded;
        if (mark != null) {
            OccasionManager.recover(reference, mark);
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
            occasion.teleportToStart(reference);
        }

        return true;
    }

    /**
     * Applies a mark to an online player. A member of the occasion of the mark stays where they are. A member of another
     * occasion that moves them, for example because the addon built it again, goes to the start of its current moment.
     * Any other player goes to the recovery position. A recovery position alone also counts as an occasion that moves its
     * members: a player whom an addon adds to a queue with a recovery position before the login stays in the old arena.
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
            occasion.teleportToStart(reference);
            return;
        }

        var recovery = mark.recovery();
        OccasionRecovery.restore(reference, recovery != null ? recovery : ServerUtils.spawnPoint());
    }

    /**
     * Applies the marks of the players whose occasion was discarded since the last tick. A player who left meanwhile has
     * the mark in its data, and the next login applies it.
     */
    private static void sendBack() {
        for (var reference : List.copyOf(SENT_BACK.keySet())) {
            var mark = SENT_BACK.remove(reference);
            if (mark != null && reference.entity() != null) {
                OccasionManager.recover(reference, mark);
            }
        }
    }

    /**
     * Forgets every occasion and member. Atlantis calls this when the server stops, so that the occasions of one world
     * do not run in the next one.
     */
    public static void onServerStopped() {
        OCCASIONS.clear();
        UUID_MAP.clear();
        PLAYER_MAP.clear();
        SENT_BACK.clear();
    }

    /**
     * Unregisters the occasion and removes the player mapping of each of its members.
     *
     * @param occasion the occasion to remove
     */
    private static void remove(Occasion occasion) {
        OCCASIONS.remove(occasion);
        UUID_MAP.remove(occasion.uuid());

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
     * Removes the record of the occasion of the player, if it is this occasion. A later occasion of the player stays.
     *
     * @param reference the player
     * @param occasion the occasion that the player leaves
     */
    static void removePlayer(PlayerReference reference, Occasion occasion) {
        PLAYER_MAP.remove(reference, occasion);
    }

    /**
     * Sends the members of discarded occasions back with {@link #sendBack()}, then ticks every occasion. Removes each
     * occasion that is completed and does not repeat, together with the player mappings of its members.
     */
    static void tick() {
        OccasionManager.sendBack();

        OCCASIONS.removeIf(occasion -> {
            if (occasion.tick()) {
                UUID_MAP.remove(occasion.uuid());

                for (var reference : occasion.membersDirect()) {
                    OccasionManager.removePlayer(reference, occasion);
                }

                return true;
            }
            return false;
        });
    }
}

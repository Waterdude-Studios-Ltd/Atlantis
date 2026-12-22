package de.waterdu.atlantis.occasion;

import com.google.common.collect.Sets;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.java.collection.Pair;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.world.InteractionResult;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keeps track of all active occasions and their members. Ticks the occasions and forwards events to them.
 */
public final class OccasionManager {

    private static final OccasionListeners LISTENERS = new OccasionListeners();
    private static final Map<UEvent.Priority, Set<Key<?>>> REGISTERED_HANDLERS = new HashMap<>();
    private static final Set<Occasion> OCCASIONS = Sets.newConcurrentHashSet();
    private static final Map<UUID, Occasion> UUID_MAP = new ConcurrentHashMap<>();
    private static final Map<PlayerReference, Occasion> PLAYER_MAP = new ConcurrentHashMap<>();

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
     * Stops an occasion at once, for example because the addon that built it is torn down. Its members are not
     * teleported, and no callback runs. The boss bars of its current moment are hidden.
     *
     * @param occasion the occasion to stop
     */
    static void discard(Occasion occasion) {
        if (!OCCASIONS.remove(occasion)) {
            return;
        }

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
     * Stores the recovery positions of the members of every occasion with {@link #storeRecoveries}. The occasions end
     * with the server, but the members are saved where they are now, for example in an arena. Atlantis calls this when
     * the server starts to stop, after the {@link UEvent#SERVER_STOPPING} listeners, which can end occasions themselves.
     */
    public static void onServerStopping() {
        OccasionManager.storeRecoveries(OCCASIONS);
    }

    /**
     * Stores the recovery position of each member that an active occasion moves, with the index of the current moment.
     * The member goes there at the next login, unless they are then a member of an occasion at a moment with the same
     * index, for example because an addon built the occasion again after the start.
     *
     * @param occasions the occasions
     */
    @ApiStatus.Internal
    public static void storeRecoveries(Collection<Occasion> occasions) {
        var recoveries = new HashMap<PlayerReference, Pair<Integer, LevelPosition>>();
        for (var occasion : occasions) {
            if (!occasion.active()) {
                continue;
            }

            for (var member : occasion.membersDirect()) {
                if (occasion.moves(member)) {
                    recoveries.put(member, Pair.of(occasion.currentMoment.get(), occasion.recoveryPosition(member)));
                }
            }
        }

        OccasionRecovery.addAll(recoveries);
    }

    /**
     * Forgets every occasion and member. Atlantis calls this when the server stops, so that the occasions of one world
     * do not run in the next one.
     */
    public static void onServerStopped() {
        OCCASIONS.clear();
        UUID_MAP.clear();
        PLAYER_MAP.clear();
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
     * Ticks every occasion. Removes each occasion that is completed and does not repeat, together with the player
     * mappings of its members.
     */
    static void tick() {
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

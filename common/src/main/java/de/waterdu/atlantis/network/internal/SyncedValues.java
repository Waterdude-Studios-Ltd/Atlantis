package de.waterdu.atlantis.network.internal;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.BadFrameException;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.frame.HandlerFaults;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The synced values of the addons: their declarations, the values that the server holds, the {@link FrameKind#SYNC}
 * frames that carry changes to the clients, and the values that a client got. {@link Synced} is its public face.
 *
 * <h2>Wire format</h2>
 * Only the server sends {@link FrameKind#SYNC}. The server has no handler for it, so a {@code SYNC} frame from a client
 * is a bad frame. Its body is the number of values (VarInt, at least {@code 1}), then for each value its ID
 * {@code <addon id>:<name>} (string, at most {@link SyncedScan#MAX_ID_LENGTH} characters), the size of the value in
 * bytes (VarInt), and the value, encoded with the {@link RecordCodec} of its type. The size lets a client skip a value
 * that it does not know.
 *
 * <h2>Sends</h2>
 * A set marks the value, for a per-player value with the player, as changed. {@link #tick(MinecraftServer)} runs at the
 * end of each server tick and sends the changes of the tick to each player whose client has the channel and the addon
 * of the value, at most one {@code SYNC} message for each player, split only above the clientbound message cap. Each
 * connection keeps the encoded bytes of the last value that it sent for each value (a {@link Session}). A value whose
 * bytes are the bytes that the connection sent last is not sent, so a value that changed and changed back in one tick
 * sends nothing.
 * <p>
 * A new connection, and a connection after each {@code LOG_IN}, which a reconfiguration fires again, gets the full
 * state: on the first tick where the loader says that its client can get frames, every value of each addon that is on
 * for it, also a value that is the default value or that the connection sent before the reconfiguration. This tick is
 * the login tick for a client that has the channel at the login. A NeoForge client on a Fabric server registers the
 * channel only in the game, so it gets the full state on the first tick after its register comes. Values that the
 * server set before then are not lost, because the full state reads the values that the server holds then.
 *
 * <h2>Players</h2>
 * The per-player values of a player are kept by UUID, never with the player object. {@code LOG_OUT} removes them,
 * unless the player is reconfigured for a runtime dimension type. The connection that set them owns them, so a player
 * who disconnects during a reconfiguration loses them when the connection closes, and the close of another connection
 * of the same account does not remove them. A set for a player who left keeps nothing.
 *
 * <h2>Clients</h2>
 * A client keeps the values that it got as an attachment of its connection, so they go with the connection.
 * {@link Synced#local()} gives them only while their addon is on for the connection, and otherwise the default value.
 * The start of a configuration of the connection clears them ({@link #onConfigurationStart(ConnectionFrames)}),
 * because the client can get new registries or another server then. Until the first {@code SYNC} after the next login,
 * {@link Synced#local()} gives the default value, and that {@code SYNC} runs the listeners for each value again. A
 * {@link FrameKind#ADDONS_OFF} frame clears the values of the addons that it turns off in the same way
 * ({@link #forgetOnClient(ConnectionFrames, String)}).
 * {@link #receiveOnClient} drops, at the debug level, a value that the client does not know or whose addon is off for
 * the connection, and a value that it cannot decode. It applies the others, and runs the listeners of each value as
 * the addon that added them. A value that the schema of its addon has but that the addon did not declare yet is kept
 * until the declaration, with one warning. A set or a listener on a handle that its loaded addon does not have, such
 * as a handle of the code before a reload, does nothing and logs one warning for the handle. A throwable of a
 * listener, other than a {@link VirtualMachineError} that is not a {@link StackOverflowError}, is a fault of its
 * addon: it is logged with the {@link HandlerFaults} of the connection and does not count against anyone.
 *
 * <h2>Teardown</h2>
 * {@link #removeAddon(String)} removes the values of an addon with their server state and their listeners, the
 * listeners that the addon added to the values of other addons, what each open connection sent of them, and the values
 * of the addon that this client got. If the addon stays off, {@link Handshake} tells the clients, and
 * {@link #onAddonsChanged(ConnectionFrames, Set)} forgets what each connection sent.
 */
public final class SyncedValues {

    /**
     * The largest encoded value, in bytes. A larger value is not sent, and an error is logged for its addon.
     */
    public static final int MAX_VALUE_SIZE = AtlantisFrame.MAX_CLIENTBOUND_MESSAGE_SIZE - 4096;

    private static final int ENTRY_OVERHEAD = 3 * SyncedScan.MAX_ID_LENGTH + 2 * FrameWriter.MAX_VAR_INT_SIZE;
    private static final int MAX_BODY_SIZE = AtlantisFrame.MAX_CLIENTBOUND_MESSAGE_SIZE - FrameWriter.MAX_VAR_INT_SIZE;
    private static final int INITIAL_VALUE_CAPACITY = 64;

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final Object LOCK = new Object();
    private static final Map<String, Value> VALUES = new LinkedHashMap<>();
    private static final Set<Value> GLOBAL_CHANGES = new LinkedHashSet<>();
    private static final Map<UUID, PlayerValues> PLAYERS = new HashMap<>();
    private static final Set<String> WARNED = new HashSet<>();
    private static final Set<Synced<?>> STALE = Collections.newSetFromMap(new WeakHashMap<>());

    private static volatile @Nullable Supplier<@Nullable ConnectionFrames> clientConnection;
    private static volatile Predicate<String> clientEnabled = addonId -> false;

    /**
     * Prevents instantiation.
     */
    private SyncedValues() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Finds the addon that declares a synced value: the addon that makes the current call. The class that makes the call
     * must be of the same addon, because the scan finds the declarations in the code of the addon.
     *
     * @param name the name of the value
     * @return the ID of the addon
     * @throws IllegalArgumentException if no addon makes the call, or a class of another addon makes it, such as a class
     *     that holds the values of an addon and that another addon loads first
     */
    public static String callerAddon(String name) {
        var caller = AddonOwnership.callerAddon();
        if (caller == null) {
            throw new IllegalArgumentException("The synced value " + name + " is not declared by an addon. Declare it in the setup method of an addon.");
        }

        var type = SyncedValues.callerClass();
        var owner = type == null ? null : AddonOwnership.ownerOf(type);
        if (owner != null && !owner.equals(caller)) {
            throw new IllegalArgumentException("The class " + type.getName() + " of addon " + owner + " declares the synced value " + name + " while addon " + caller
                    + " runs. Declare a value of addon " + owner + " in its own setup method, and a value of addon " + caller + " in a class of addon " + caller + ".");
        }

        return caller;
    }

    /**
     * @return the first class on the stack that is not a class of the synced values
     */
    private static @Nullable Class<?> callerClass() {
        return WALKER.walk(frames -> frames.<Class<?>>map(StackWalker.StackFrame::getDeclaringClass)
                .filter(type -> type != SyncedValues.class && type != Synced.class)
                .findFirst()
                .orElse(null));
    }

    /**
     * Declares a synced value of its addon, which {@link #callerAddon(String)} found.
     *
     * @param synced the value
     * @throws IllegalArgumentException if the name is not valid, the type is not supported or the default value is not
     *     of the type, the scan of the addon did not find the declaration, or the addon already declared the name
     */
    public static void declare(Synced<?> synced) {
        var addonId = synced.addonId();
        var name = synced.name();
        if (!ResourceLocation.isValidPath(name) || synced.id().length() > SyncedScan.MAX_ID_LENGTH) {
            throw new IllegalArgumentException("The name \"" + name + "\" of a synced value of addon " + addonId + " is not a valid resource location path, "
                    + "or the ID " + synced.id() + " is longer than " + SyncedScan.MAX_ID_LENGTH + " characters.");
        }

        if (synced.type().isArray()) {
            throw new IllegalArgumentException("The synced value " + synced.id() + " has the array type " + synced.type().getTypeName()
                    + ". Arrays are not supported. Use a List in a record.");
        }

        var codec = SyncedValues.anyCodec(RecordCodec.ofValue(synced.type()));
        if (!synced.boxedType().isInstance(synced.defaultValue())) {
            throw new IllegalArgumentException("The default value of the synced value " + synced.id() + " is not a " + synced.type().getName() + ".");
        }

        SyncedValues.requireScanned(synced);
        synchronized (LOCK) {
            if (VALUES.containsKey(synced.id())) {
                throw new IllegalArgumentException("Addon " + addonId + " already declared the synced value " + name + ".");
            }

            var value = new Value(synced, codec);
            VALUES.put(synced.id(), value);
            GLOBAL_CHANGES.add(value);
        }

        SyncedValues.applyKept(synced);
    }

    /**
     * Sets the value of a player.
     *
     * @param synced the value
     * @param player the player
     * @param object the new value
     * @param <T> the type of the value
     * @throws IllegalArgumentException if the new value is not of the type of the value
     */
    public static <T> void set(Synced.PerPlayer<T> synced, ServerPlayer player, T object) {
        SyncedValues.requireInstance(synced, object);
        if (player.hasDisconnected()) {
            return;
        }

        var owner = SyncedValues.session(player);
        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            if (value == null) {
                SyncedValues.warnStale(synced, "set");
                return;
            }

            var state = PLAYERS.computeIfAbsent(player.getUUID(), uuid -> new PlayerValues(owner));
            if (state.owner == null) {
                state.owner = owner;
            }

            state.values.put(value, object);
            state.changes.add(value);
        }
    }

    /**
     * Sets the value for all players.
     *
     * @param synced the value
     * @param object the new value
     * @param <T> the type of the value
     * @throws IllegalArgumentException if the new value is not of the type of the value
     */
    public static <T> void set(Synced.Global<T> synced, T object) {
        SyncedValues.requireInstance(synced, object);
        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            if (value == null) {
                SyncedValues.warnStale(synced, "set");
                return;
            }

            value.global = object;
            GLOBAL_CHANGES.add(value);
        }
    }

    /**
     * Gives the value of a player that the server holds.
     *
     * @param synced the value
     * @param player the player
     * @return the value, or the default value if the server did not set one
     */
    public static Object get(Synced.PerPlayer<?> synced, ServerPlayer player) {
        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            return value == null ? synced.defaultValue() : SyncedValues.valueOf(PLAYERS.get(player.getUUID()), value);
        }
    }

    /**
     * Gives the global value that the server of this game holds.
     *
     * @param synced the value
     * @return the value, or the default value if the server did not set one
     * @throws IllegalStateException if this game is a client without a server of its own
     */
    public static Object get(Synced.Global<?> synced) {
        if (SyncedValues.isClient() && Mods.modLoader().server() == null) {
            throw new IllegalStateException("The " + synced + " cannot be read with get() here, because this client has no server of its own. "
                    + "Read the value of the client with local().");
        }

        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            return value == null ? synced.defaultValue() : value.global;
        }
    }

    /**
     * Gives the value of this client.
     *
     * @param synced the value
     * @return the value that the server sent last, or the default value if the client got none on its connection or the
     *     addon of the value is off for the connection
     * @throws IllegalStateException on a dedicated server
     */
    public static Object local(Synced<?> synced) {
        if (!SyncedValues.isClient()) {
            throw new IllegalStateException("The " + synced + " cannot be read with local() here, because a dedicated server has no client. "
                    + "Read the value of the server with " + (synced.isPerPlayer() ? "get(player)." : "get()."));
        }
        return SyncedValues.clientValue(synced);
    }

    /**
     * Adds a client listener to a value, owned by the calling addon. A listener for a value whose addon was torn down
     * is not kept.
     *
     * @param synced the value
     * @param listener gets each new value
     * @return the handle that removes the listener
     */
    public static Synced.Listener onChange(Synced<?> synced, Consumer<Object> listener) {
        var owner = AddonOwnership.callerAddon();
        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            if (value == null) {
                SyncedValues.warnStale(synced, "onChange");
                return () -> {};
            }

            var added = new Listener(value, owner, listener);
            value.listeners.add(added);
            return added;
        }
    }

    /**
     * Sends the changes of the tick to the players of a server. Atlantis calls it at the end of each server tick, on
     * the server thread.
     *
     * @param server the server that ticks
     */
    public static void tick(MinecraftServer server) {
        synchronized (LOCK) {
            if (VALUES.isEmpty()) {
                return;
            }
        }

        var players = server.getPlayerList().getPlayers();
        var viewers = new ArrayList<PlayerViewer>(players.size());
        for (var player : players) {
            viewers.add(new PlayerViewer(player));
        }

        SyncedValues.flush(viewers);
    }

    /**
     * Sends the changes since the last flush to viewers, and the full state to each viewer whose connection did not
     * get it yet. All viewers of one call must use the same registries.
     *
     * @param viewers the players and their clients
     */
    public static void flush(List<? extends Viewer> viewers) {
        List<Value> global;
        synchronized (LOCK) {
            global = List.copyOf(GLOBAL_CHANGES);
            GLOBAL_CHANGES.clear();
        }

        var encodings = new Encodings();
        for (var viewer : viewers) {
            SyncedValues.flush(viewer, global, encodings);
        }
    }

    /**
     * Applies the values of a {@code SYNC} frame that the server sent, on the client main thread, and runs their
     * listeners.
     *
     * @param connection the frame state of the connection
     * @param frame the frame
     * @param enabled tells if the messages and synced values of an addon are on for the connection
     * @throws BadFrameException if the frame cannot be read
     */
    public static void receiveOnClient(ConnectionFrames connection, FrameReader.Frame frame, Predicate<String> enabled) {
        var body = frame.body();
        int count = frame.read(VarInt::read);
        if (count <= 0 || count > body.readableBytes()) {
            throw new BadFrameException("The server sent a SYNC frame with " + count + " values");
        }

        var values = connection.attachment(ClientValues.class, ClientValues::new);
        for (var index = 0; index < count; index++) {
            var id = frame.read(buffer -> buffer.readUtf(SyncedScan.MAX_ID_LENGTH));
            int size = frame.read(VarInt::read);
            if (size < 0 || size > body.readableBytes()) {
                throw new BadFrameException("The server sent the synced value " + id + " with " + size + " bytes");
            }

            var bytes = new byte[size];
            body.readBytes(bytes);
            SyncedValues.apply(connection, values, id, bytes, body.registryAccess(), enabled);
        }

        frame.requireFullyRead();
    }

    /**
     * Installs the link of this client to the connection that it is in the game on. The client network calls it once.
     * On a dedicated server it is never called.
     *
     * @param connection gives the frame state of the connection of this client in the game, or {@code null} if there
     *     is none
     * @param enabled tells if the messages and synced values of an addon are on for that connection
     */
    public static void installClient(@Nullable Supplier<@Nullable ConnectionFrames> connection, Predicate<String> enabled) {
        clientConnection = connection;
        clientEnabled = enabled;
    }

    /**
     * Forgets the values that this client got on a connection, when a configuration of the connection starts. The
     * configuration can give the client new registries, so a value that holds an object of the old ones, such as an
     * enchanted stack, is no longer usable, and it can lead to another server behind a proxy. The server sends every
     * value again after the login. No listener runs.
     *
     * @param connection the frame state of the connection
     */
    public static void onConfigurationStart(ConnectionFrames connection) {
        var values = connection.attached(ClientValues.class);
        if (values != null) {
            values.values.clear();
            values.kept.clear();
        }
    }

    /**
     * Forgets the values of an addon that this client got on a connection, when the server tells that the addon is off
     * now. No listener runs, as at the start of a configuration. When the addon is on again, the server sends every
     * value again.
     *
     * @param connection the frame state of the connection
     * @param addonId the ID of the addon
     */
    public static void forgetOnClient(ConnectionFrames connection, String addonId) {
        SyncedValues.forget(connection.attached(ClientValues.class), addonId);
    }

    /**
     * Marks that a connection gets the full state again, and forgets what it sent of the addons that are off, because
     * its client forgets their values. {@link Handshake} calls it when it told the client which addons are off. The next
     * flush sends only the values that the client does not have.
     *
     * @param frames the frame state of the connection
     * @param off the IDs of the addons that are off
     */
    public static void onAddonsChanged(ConnectionFrames frames, Set<String> off) {
        var session = frames.attached(Session.class);
        if (session == null) {
            return;
        }

        session.sent.keySet().removeIf(id -> off.contains(SyncedValues.namespace(id)));
        session.ready = false;
    }

    /**
     * Marks that the connection of a player gets every value again, on the next tick where its client can get
     * frames, and makes the connection the owner of the values of the player. Atlantis calls it at {@code LOG_IN}, on
     * the server thread.
     *
     * @param player the player
     */
    public static void onPlayerLogin(ServerPlayer player) {
        var listener = player.connection;
        var frames = listener == null ? null : Frames.frames(listener);
        if (frames != null) {
            SyncedValues.login(frames, player.getUUID());
        }
    }

    /**
     * Marks that a connection gets every value again, forgets what it sent, and makes it the owner of the values of its
     * player, as a login does. A connection that logs in again was reconfigured, and its client forgot its values
     * ({@link #onConfigurationStart(ConnectionFrames)}).
     *
     * @param frames the frame state of the connection
     * @param player the UUID of the player of the connection
     */
    @VisibleForTesting
    public static void login(ConnectionFrames frames, UUID player) {
        var session = frames.attachment(Session.class, () -> new Session(player));
        session.ready = false;
        session.sent.clear();
        synchronized (LOCK) {
            var state = PLAYERS.get(player);
            if (state != null) {
                state.owner = session;
            }
        }
    }

    /**
     * Removes the values and changes of a player that logs out, unless the player is reconfigured. Atlantis calls it
     * at {@code LOG_OUT}, after the event, on the server thread.
     *
     * @param player the player
     */
    public static void onPlayerLogout(ServerPlayer player) {
        SyncedValues.logout(player.getUUID(), RuntimeDimensionTypes.isReconfiguring(player.getUUID()));
    }

    /**
     * Removes the values and changes of a player, unless the player is reconfigured.
     *
     * @param player the UUID of the player
     * @param reconfiguring {@code true} if the player is reconfigured
     */
    @VisibleForTesting
    public static void logout(UUID player, boolean reconfiguring) {
        if (reconfiguring) {
            return;
        }

        synchronized (LOCK) {
            PLAYERS.remove(player);
        }
    }

    /**
     * Removes the values of all players and the changes, sets each global value back to its default, and forgets the
     * open connections, because a connection can close then without handling its disconnection. Atlantis calls it when
     * the server stopped.
     */
    public static void onServerStopped() {
        synchronized (LOCK) {
            PLAYERS.clear();
            GLOBAL_CHANGES.clear();
            for (var value : VALUES.values()) {
                value.global = value.synced.defaultValue();
            }
        }

        Session.OPEN.clear();
    }

    /**
     * Removes the values of an addon with their server state and listeners, the listeners that the addon added to other
     * values, what each open connection sent of them, and the values of the addon that this client got. Atlantis calls
     * it at the teardown of the addon. Thus a value that the addon declares again goes to each client again, also when
     * it has the bytes that the connection sent before: the host client of an integrated server lost it.
     *
     * @param addonId the ID of the addon
     * @return the number of removed values and listeners
     */
    public static int removeAddon(String addonId) {
        int removed;
        synchronized (LOCK) {
            removed = SyncedValues.countOwnedBy(addonId);
            VALUES.values().removeIf(value -> value.addonId().equals(addonId));
            GLOBAL_CHANGES.removeIf(value -> value.addonId().equals(addonId));
            for (var state : PLAYERS.values()) {
                state.values.keySet().removeIf(value -> value.addonId().equals(addonId));
                state.changes.removeIf(value -> value.addonId().equals(addonId));
            }

            for (var value : VALUES.values()) {
                value.listeners.removeIf(listener -> addonId.equals(listener.owner()));
            }

            WARNED.removeIf(id -> SyncedValues.namespace(id).equals(addonId));
        }

        for (var session : Session.OPEN) {
            session.sent.keySet().removeIf(id -> SyncedValues.namespace(id).equals(addonId));
        }

        SyncedValues.forget(SyncedValues.clientValues(), addonId);
        return removed;
    }

    /**
     * @param addonId the ID of an addon
     * @return the number of values that the addon declared, plus the number of listeners that it added to any value
     */
    public static int countOwnedBy(String addonId) {
        synchronized (LOCK) {
            var count = 0;
            for (var value : VALUES.values()) {
                if (value.addonId().equals(addonId)) {
                    count++;
                }

                for (var listener : value.listeners) {
                    if (addonId.equals(listener.owner())) {
                        count++;
                    }
                }
            }

            return count;
        }
    }

    /**
     * @return the number of players that have values or changes
     */
    @VisibleForTesting
    public static int players() {
        synchronized (LOCK) {
            return PLAYERS.size();
        }
    }

    /**
     * Removes all values, players and changes, forgets the open connections, and removes the link of the client.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        synchronized (LOCK) {
            VALUES.clear();
            GLOBAL_CHANGES.clear();
            PLAYERS.clear();
            WARNED.clear();
            STALE.clear();
        }

        Session.OPEN.clear();

        clientConnection = null;
        clientEnabled = addonId -> false;
    }

    /**
     * Sends the changes, or the full state, to one viewer.
     *
     * @param viewer the player and its client
     * @param global the global values that changed since the last flush
     * @param encodings the encoded global values of this flush
     */
    private static void flush(Viewer viewer, List<Value> global, Encodings encodings) {
        var frames = viewer.frames();
        if (frames == null) {
            return;
        }

        var session = frames.attachment(Session.class, () -> new Session(viewer.uuid()));
        var full = !session.ready;
        if (!full && global.isEmpty() && !SyncedValues.hasChanges(viewer.uuid())) {
            return;
        }

        if (!viewer.hasAtlantis() || !viewer.canSend()) {
            session.ready = false;
            return;
        }

        var changes = new LinkedHashMap<Value, Object>();
        synchronized (LOCK) {
            var state = PLAYERS.get(viewer.uuid());
            Collection<Value> candidates = full ? VALUES.values() : SyncedValues.union(global, state);
            for (var value : candidates) {
                if (VALUES.get(value.id()) == value) {
                    changes.put(value, value.synced.isPerPlayer() ? SyncedValues.valueOf(state, value) : value.global);
                }
            }

            if (state != null) {
                state.changes.clear();
            }
        }

        session.ready = true;
        SyncedValues.send(viewer, session, changes, encodings);
    }

    /**
     * Encodes the changes that differ from what a client has, and sends them. A value that the connection never sent
     * goes, also when it is the default value: the client can hold an old value of an earlier connection in a listener,
     * or have another default. The changes go in as few {@code SYNC} messages as the message cap allows. After a send
     * that fails, the connection gets the full state again later.
     *
     * @param viewer the player and its client
     * @param session the send state of the connection
     * @param changes the values to send, by value
     * @param encodings the encoded global values of this flush
     */
    private static void send(Viewer viewer, Session session, Map<Value, Object> changes, Encodings encodings) {
        var access = viewer.registryAccess();
        var entries = new ArrayList<Entry>();
        for (var change : changes.entrySet()) {
            var value = change.getKey();
            if (!viewer.isEnabled(value.addonId())) {
                continue;
            }

            var bytes = value.synced.isPerPlayer() ? SyncedValues.encode(value, change.getValue(), access) : encodings.global(value, change.getValue(), access);
            if (bytes == null) {
                continue;
            }

            var known = session.sent.get(value.id());
            if (known == null || !Arrays.equals(bytes, known)) {
                entries.add(new Entry(value.id(), bytes));
            }
        }

        for (var message : SyncedValues.messages(entries)) {
            var frames = FrameWriter.write(FrameKind.SYNC, buffer -> SyncedValues.write(buffer, message), access, PacketFlow.CLIENTBOUND);
            if (!viewer.send(frames)) {
                session.ready = false;
                return;
            }

            for (var entry : message) {
                session.sent.put(entry.id(), entry.bytes());
            }
        }
    }

    /**
     * Splits entries into messages that each fit under the clientbound message cap.
     *
     * @param entries the entries
     * @return the entries of each message, none if there are no entries
     */
    private static List<List<Entry>> messages(List<Entry> entries) {
        var messages = new ArrayList<List<Entry>>();
        var current = new ArrayList<Entry>();
        var size = 0;
        for (var entry : entries) {
            var entrySize = entry.bytes().length + ENTRY_OVERHEAD;
            if (!current.isEmpty() && size + entrySize > MAX_BODY_SIZE) {
                messages.add(current);
                current = new ArrayList<>();
                size = 0;
            }

            current.add(entry);
            size += entrySize;
        }

        if (!current.isEmpty()) {
            messages.add(current);
        }

        return messages;
    }

    /**
     * Writes the body of a {@code SYNC} message.
     *
     * @param buffer the body
     * @param entries the values of the message
     */
    private static void write(RegistryFriendlyByteBuf buffer, List<Entry> entries) {
        VarInt.write(buffer, entries.size());
        for (var entry : entries) {
            buffer.writeUtf(entry.id(), SyncedScan.MAX_ID_LENGTH);
            VarInt.write(buffer, entry.bytes().length);
            buffer.writeBytes(entry.bytes());
        }
    }

    /**
     * Encodes a value. An error is logged for the addon of the value.
     *
     * @param value the declaration
     * @param object the value
     * @param access the registries of the connection
     * @return the bytes, or {@code null} if the value cannot be encoded or is larger than {@link #MAX_VALUE_SIZE}
     */
    private static byte @Nullable [] encode(Value value, Object object, RegistryAccess access) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(INITIAL_VALUE_CAPACITY, MAX_VALUE_SIZE), access);
        try {
            value.codec.encode(buffer, object);
            var bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return bytes;
        } catch (IndexOutOfBoundsException e) {
            var message = "Cannot send the synced value " + value.id() + ": it is larger than " + MAX_VALUE_SIZE + " bytes";
            TridentLogger.logFor(value.addonId(), Severity.ERROR, message, e);
            return null;
        } catch (RuntimeException e) {
            TridentLogger.logFor(value.addonId(), Severity.ERROR, "Cannot send the synced value " + value.id() + ": " + e.getMessage(), e);
            return null;
        } finally {
            buffer.release();
        }
    }

    /**
     * Applies one value of a {@code SYNC} frame on the client, and runs its listeners.
     *
     * @param connection the frame state of the connection
     * @param values the values that the client got on the connection
     * @param id the ID of the value
     * @param bytes the encoded value
     * @param access the registries of the connection
     * @param enabled tells if the messages and synced values of an addon are on for the connection
     */
    private static void apply(ConnectionFrames connection, ClientValues values, String id, byte[] bytes, RegistryAccess access, Predicate<String> enabled) {
        Value value;
        synchronized (LOCK) {
            value = VALUES.get(id);
        }

        if (value == null || !enabled.test(value.addonId())) {
            SyncedValues.drop(values, id, bytes, access, enabled);
            return;
        }

        Object object;
        try {
            object = SyncedValues.decode(value, bytes, access);
        } catch (DecoderException e) {
            AtlantisLogger.debug("Dropped the synced value {} from the server: {}", id, e.getMessage());
            return;
        }

        values.values.put(id, object);
        values.kept.remove(id);
        for (var listener : value.listeners) {
            SyncedValues.run(connection, value, listener, object);
        }
    }

    /**
     * Decodes a value that the server sent.
     *
     * @param value the declaration
     * @param bytes the encoded value
     * @param access the registries of the connection
     * @return the value
     * @throws DecoderException if the bytes do not hold a valid value, or bytes are left after it
     */
    private static Object decode(Value value, byte[] bytes, RegistryAccess access) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), access);
        var object = value.codec.decode(buffer, PacketFlow.CLIENTBOUND);
        if (buffer.isReadable()) {
            throw new DecoderException(buffer.readableBytes() + " bytes are left after the value");
        }

        return object;
    }

    /**
     * Runs a listener as its addon. A throwable of the listener is logged as a fault of the addon.
     *
     * @param connection the frame state of the connection
     * @param value the value
     * @param listener the listener
     * @param object the new value
     */
    private static void run(ConnectionFrames connection, Value value, Listener listener, Object object) {
        var owner = listener.owner();
        try {
            if (owner == null) {
                listener.consumer().accept(object);
            } else {
                AddonOwnership.runAs(owner, () -> listener.consumer().accept(object));
            }
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            MessageRegistry.handlerFailed(connection, owner == null ? value.addonId() : owner, "A listener of the synced value " + value.id() + " failed", e);
        }
    }

    /**
     * Drops a value that this client did not declare, or whose addon is off for the connection. A value that the schema
     * of the addon has, but that the addon did not declare yet, is kept until the addon declares it, with one warning:
     * the addon declares it too late, such as outside its setup method. While a change of the addon runs, or after a
     * change that failed, there is no warning, because the setup method did not run yet.
     *
     * @param values the values that the client got on the connection
     * @param id the ID of the value
     * @param bytes the encoded value
     * @param access the registries of the connection
     * @param enabled tells if the messages and synced values of an addon are on for the connection
     */
    private static void drop(ClientValues values, String id, byte[] bytes, RegistryAccess access, Predicate<String> enabled) {
        var addonId = SyncedValues.namespace(id);
        var scanned = enabled.test(addonId) ? AddonSchemas.syncedValues(addonId) : null;
        if (scanned == null || !scanned.containsKey(id.substring(addonId.length() + 1))) {
            AtlantisLogger.debug("Dropped the synced value {} from the server: this client does not have it, or its addon is off for the connection", id);
            return;
        }

        values.kept.put(id, new Kept(bytes, access));
        if (AddonReloader.state(addonId) != AddonReloader.State.LOADED) {
            return;
        }

        synchronized (LOCK) {
            if (WARNED.add(id)) {
                TridentLogger.warn("The server sent the synced value {} before addon {} declared it. It is kept until the declaration. Declare synced values in "
                        + "the setup method, in a field that is not final", id, addonId);
            }
        }
    }

    /**
     * Applies the value that this client kept for a value that was not declared yet when it came, as {@link #drop}
     * says. Its listeners do not run, because the declaration just made the value.
     *
     * @param synced the value that was declared
     */
    private static void applyKept(Synced<?> synced) {
        var values = SyncedValues.clientValues();
        var kept = values == null ? null : values.kept.remove(synced.id());
        if (kept == null) {
            return;
        }

        Value value;
        synchronized (LOCK) {
            value = VALUES.get(synced.id());
        }

        if (value == null) {
            return;
        }

        try {
            values.values.put(synced.id(), SyncedValues.decode(value, kept.bytes(), kept.access()));
        } catch (DecoderException e) {
            AtlantisLogger.debug("Dropped the kept synced value {}: {}", synced.id(), e.getMessage());
        }
    }

    /**
     * Logs once for each handle that a handle of a loaded addon is not declared, such as a handle of the code before a
     * reload, or a value that was declared outside the setup method. Call it while holding {@link #LOCK}.
     *
     * @param synced the handle
     * @param action what the handle was used for
     */
    private static void warnStale(Synced<?> synced, String action) {
        if (Trident.container(synced.addonId()) == null || !STALE.add(synced)) {
            return;
        }
        TridentLogger.warn("Did nothing for {} of the {}: addon {} does not have this declaration, such as a handle of the code before a reload. "
                + "Declare synced values in the setup method, in a field that is not final", action, synced, synced.addonId());
    }

    /**
     * Gives the value that the client got last since the last configuration of its connection. It gives the value only
     * while the addon is on for the connection.
     *
     * @param synced the value
     * @return the value, or the default value if the client got none on its connection or the addon of the value is
     *     off for the connection
     */
    private static Object clientValue(Synced<?> synced) {
        if (!clientEnabled.test(synced.addonId())) {
            return synced.defaultValue();
        }

        var values = SyncedValues.clientValues();
        var object = values == null ? null : values.values.get(synced.id());
        return object == null || !synced.boxedType().isInstance(object) ? synced.defaultValue() : object;
    }

    /**
     * @return the values that this client got on the connection that it is in the game on, or {@code null} if it has
     *     none
     */
    private static @Nullable ClientValues clientValues() {
        var link = clientConnection;
        var frames = link == null ? null : link.get();
        return frames == null ? null : frames.attached(ClientValues.class);
    }

    /**
     * Forgets the values of an addon.
     *
     * @param values the values that a client got on a connection, or {@code null} if it got none
     * @param addonId the ID of the addon
     */
    private static void forget(@Nullable ClientValues values, String addonId) {
        if (values != null) {
            values.values.keySet().removeIf(id -> SyncedValues.namespace(id).equals(addonId));
            values.kept.keySet().removeIf(id -> SyncedValues.namespace(id).equals(addonId));
        }
    }

    /**
     * Checks if this game is a client, also one with a server of its own. The setup methods of the addons run before
     * the client network is installed, so the loader decides then.
     *
     * @return {@code true} on a client, {@code false} on a dedicated server
     */
    private static boolean isClient() {
        return clientConnection != null || !Mods.modLoader().isDedicatedServer();
    }

    /**
     * Checks that the scan of the addon of a value found its declaration with the same kind and type.
     *
     * @param synced the value
     * @throws IllegalArgumentException if the scan of a loaded addon did not find the declaration
     */
    private static void requireScanned(Synced<?> synced) {
        var declared = AddonSchemas.syncedValues(synced.addonId());
        if (declared == null) {
            return;
        }

        var found = declared.get(synced.name());
        var type = synced.boxedType().getName();
        if (found != null && found.perPlayer() == synced.isPerPlayer() && found.type().equals(type)) {
            return;
        }

        throw new IllegalArgumentException("The " + synced + " of type " + type + " is not in the schema of addon " + synced.addonId() + ". "
                + SyncedScan.RULE + ".");
    }

    /**
     * Checks that a new value is of the type of a value.
     *
     * @param synced the value
     * @param object the new value
     * @throws IllegalArgumentException if the new value is {@code null} or not of the type
     */
    private static void requireInstance(Synced<?> synced, @Nullable Object object) {
        if (!synced.boxedType().isInstance(object)) {
            throw new IllegalArgumentException("A value of the " + synced + " must be a " + synced.type().getName() + ", not " + object + ".");
        }
    }

    /**
     * Gives the declaration of a value, if its addon was not torn down since. Call it while holding {@link #LOCK}.
     *
     * @param synced the value
     * @return the declaration, or {@code null} if the value is no longer declared
     */
    private static @Nullable Value live(Synced<?> synced) {
        var value = VALUES.get(synced.id());
        return value != null && value.synced == synced ? value : null;
    }

    /**
     * @param player the UUID of a player
     * @return {@code true} if the player has per-player values that changed since the last flush
     */
    private static boolean hasChanges(UUID player) {
        synchronized (LOCK) {
            var state = PLAYERS.get(player);
            return state != null && !state.changes.isEmpty();
        }
    }

    /**
     * Gives the global values and the per-player values of a player that changed. Call it while holding {@link #LOCK}.
     *
     * @param global the global values that changed
     * @param state the values of the player, or {@code null} if it has none
     * @return the values that changed
     */
    private static Collection<Value> union(List<Value> global, @Nullable PlayerValues state) {
        if (state == null || state.changes.isEmpty()) {
            return global;
        }

        var union = new LinkedHashSet<>(global);
        union.addAll(state.changes);
        return union;
    }

    /**
     * Gives the value of a player. Call it while holding {@link #LOCK}.
     *
     * @param state the values of the player, or {@code null} if it has none
     * @param value the declaration
     * @return the value, or the default value
     */
    private static Object valueOf(@Nullable PlayerValues state, Value value) {
        var object = state == null ? null : state.values.get(value);
        return object == null ? value.synced.defaultValue() : object;
    }

    /**
     * Gives the send state of the connection of a player, and makes it first if there is none.
     *
     * @param player the player
     * @return the state, or {@code null} if the player has no connection or the connection handled its disconnection
     */
    private static @Nullable Session session(ServerPlayer player) {
        var listener = player.connection;
        var frames = listener == null ? null : Frames.frames(listener);
        return frames == null ? null : frames.attachment(Session.class, () -> new Session(player.getUUID()));
    }

    /**
     * @param id the ID of a value
     * @return the ID of its addon
     */
    private static String namespace(String id) {
        var colon = id.indexOf(':');
        return colon < 0 ? "" : id.substring(0, colon);
    }

    /**
     * @param codec a codec
     * @return the codec as a codec of any value
     */
    @SuppressWarnings("unchecked")
    private static RecordCodec<Object> anyCodec(RecordCodec<?> codec) {
        return (RecordCodec<Object>) codec;
    }

    /**
     * A player and the client of the player, as a flush sees them.
     */
    public interface Viewer {

        /**
         * @return the UUID of the player
         */
        UUID uuid();

        /**
         * Checks if the client has Atlantis. A flush asks this before {@link #canSend()}, because a client without
         * Atlantis never gets a value, so a flush asks for it on each tick.
         *
         * @return {@code true} if the client answered the handshake
         */
        boolean hasAtlantis();

        /**
         * @return {@code true} if the loader says that the client can get frames
         */
        boolean canSend();

        /**
         * @param addonId the ID of an addon
         * @return {@code true} if the messages and synced values of the addon are on for the client
         */
        boolean isEnabled(String addonId);

        /**
         * @return the registries that the frames of the connection use
         */
        RegistryAccess registryAccess();

        /**
         * @return the frame state of the connection, or {@code null} after the connection handled its disconnection
         */
        @Nullable ConnectionFrames frames();

        /**
         * Sends frames to the client as one unit.
         *
         * @param frames the data of the frames
         * @return {@code true} if the frames were sent
         */
        boolean send(List<byte[]> frames);
    }

    /**
     * A player in the game, as a flush sees it. It asks the handshake once for the addons that are on for the player.
     */
    private static final class PlayerViewer implements Viewer {

        private final ServerPlayer player;
        private @Nullable Set<String> enabled;

        /**
         * Creates the viewer.
         *
         * @param player the player
         */
        PlayerViewer(ServerPlayer player) {
            this.player = player;
        }

        /**
         * @return the UUID of the player
         */
        @Override
        public UUID uuid() {
            return this.player.getUUID();
        }

        /**
         * @return {@code true} if the client answered the handshake of its last login
         */
        @Override
        public boolean hasAtlantis() {
            return Handshake.info(this.player.getUUID()).hasAtlantis();
        }

        /**
         * @return {@code true} if the connection is connected and the loader says that the client has the channel
         */
        @Override
        public boolean canSend() {
            var listener = this.player.connection;
            return listener != null && Frames.canSend(listener);
        }

        /**
         * @param addonId the ID of an addon
         * @return {@code true} if the client has the addon with the schema hash of this server, and the latest hello
         *     request of the connection advertised the addon
         */
        @Override
        public boolean isEnabled(String addonId) {
            var addons = this.enabled;
            if (addons == null) {
                addons = Handshake.enabledAddons(this.player.getUUID());
                this.enabled = addons;
            }

            return addons.contains(addonId);
        }

        /**
         * @return the registries of the server
         */
        @Override
        public RegistryAccess registryAccess() {
            return this.player.server.registryAccess();
        }

        /**
         * @return the frame state of the connection
         */
        @Override
        public @Nullable ConnectionFrames frames() {
            var listener = this.player.connection;
            return listener == null ? null : Frames.frames(listener);
        }

        /**
         * @param frames the data of the frames
         * @return {@code true} if the frames were sent
         */
        @Override
        public boolean send(List<byte[]> frames) {
            var listener = this.player.connection;
            return listener != null && Frames.send(listener, frames);
        }
    }

    /**
     * A declared synced value and its state on the server.
     */
    private static final class Value {

        private final Synced<?> synced;
        private final RecordCodec<Object> codec;
        private final List<Listener> listeners = new CopyOnWriteArrayList<>();
        private volatile Object global;

        /**
         * Creates the state of a value, with the default value as its global value.
         *
         * @param synced the value
         * @param codec the codec of its type
         */
        Value(Synced<?> synced, RecordCodec<Object> codec) {
            this.synced = synced;
            this.codec = codec;
            this.global = synced.defaultValue();
        }

        /**
         * @return the ID of the value
         */
        String id() {
            return this.synced.id();
        }

        /**
         * @return the ID of the addon of the value
         */
        String addonId() {
            return this.synced.addonId();
        }
    }

    /**
     * A client listener of a value, and its handle. Two listeners are never equal, so a handle removes only its own.
     */
    private static final class Listener implements Synced.Listener {

        private final Value value;
        private final @Nullable String owner;
        private final Consumer<Object> consumer;

        /**
         * Creates a listener.
         *
         * @param value the value that it listens to
         * @param owner the addon that added it, or {@code null} if no addon did
         * @param consumer gets each new value
         */
        Listener(Value value, @Nullable String owner, Consumer<Object> consumer) {
            this.value = value;
            this.owner = owner;
            this.consumer = consumer;
        }

        /**
         * @return the addon that added the listener, or {@code null} if no addon did
         */
        @Nullable String owner() {
            return this.owner;
        }

        /**
         * @return the consumer of the new values
         */
        Consumer<Object> consumer() {
            return this.consumer;
        }

        /**
         * Removes the listener from its value.
         */
        @Override
        public void remove() {
            this.value.listeners.remove(this);
        }
    }

    /**
     * A value that came before the client declared it.
     *
     * @param bytes the encoded value
     * @param access the registries of the connection
     */
    private record Kept(byte[] bytes, RegistryAccess access) {}

    /**
     * One value of a {@code SYNC} message.
     *
     * @param id the ID of the value
     * @param bytes the encoded value
     */
    private record Entry(String id, byte[] bytes) {}

    /**
     * The per-player values of one player, and the ones that changed since the last flush. Change it only while
     * holding {@link #LOCK}.
     */
    private static final class PlayerValues {

        private final Map<Value, Object> values = new HashMap<>();
        private final Set<Value> changes = new LinkedHashSet<>();
        private @Nullable Session owner;

        /**
         * Creates the values of a player.
         *
         * @param owner the send state of the connection that owns the values, or {@code null} if it has none
         */
        PlayerValues(@Nullable Session owner) {
            this.owner = owner;
        }
    }

    /**
     * The encoded global values of one flush, so that each is encoded once for all viewers.
     */
    private static final class Encodings {

        private final Map<Value, byte @Nullable []> global = new HashMap<>();

        /**
         * @param value the declaration
         * @param object the global value
         * @param access the registries of the connection
         * @return the encoded value, or {@code null} if it cannot be encoded
         */
        byte @Nullable [] global(Value value, Object object, RegistryAccess access) {
            if (!this.global.containsKey(value)) {
                this.global.put(value, SyncedValues.encode(value, object, access));
            }
            return this.global.get(value);
        }
    }

    /**
     * The send state of one server connection, an attachment of its {@link ConnectionFrames}: whether it got the full
     * state since its last login, and the bytes of the last value that it sent for each value. A flush uses the bytes
     * on the server thread, and the teardown of an addon removes the bytes of its values from each open connection.
     */
    static final class Session implements AutoCloseable {

        private static final Set<Session> OPEN = ConcurrentHashMap.newKeySet();

        private final UUID player;
        private final Map<String, byte[]> sent = new ConcurrentHashMap<>();
        private volatile boolean ready;

        /**
         * Creates the state of a connection, which is open until its close.
         *
         * @param player the UUID of the player of the connection
         */
        Session(UUID player) {
            this.player = player;
            OPEN.add(this);
        }

        /**
         * Removes the values of the player when the connection closes, if this connection owns them. A player who
         * disconnects during a reconfiguration thus loses them, because {@code LOG_OUT} does not fire again.
         */
        @Override
        public void close() {
            OPEN.remove(this);
            synchronized (LOCK) {
                PLAYERS.computeIfPresent(this.player, (uuid, state) -> state.owner == this ? null : state);
            }
        }
    }

    /**
     * The values that a client got on one connection, an attachment of its {@link ConnectionFrames}, by the ID of the
     * value.
     */
    static final class ClientValues {

        private final Map<String, Object> values = new ConcurrentHashMap<>();
        private final Map<String, Kept> kept = new ConcurrentHashMap<>();
    }
}

package de.waterdu.atlantis.network.internal;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.trident.TridentLogger;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The synced values of the Tines: their declarations, the values that the server holds, the {@link FrameKind#SYNC}
 * frames that carry changes to the clients, and the values that a client got. {@link Synced} is its public face.
 *
 * <h2>Wire format</h2>
 * Only the server sends {@link FrameKind#SYNC}. The server has no handler for it, so a {@code SYNC} frame from a client
 * is a bad frame. Its body is the number of values (VarInt, at least {@code 1}), then for each value its ID
 * {@code <tine id>:<name>} (string, at most {@link SyncedScan#MAX_ID_LENGTH} characters), the size of the value in
 * bytes (VarInt), and the value, encoded with the {@link RecordCodec} of its type. The size lets a client skip a value
 * that it does not know.
 *
 * <h2>Sends</h2>
 * A set marks the value, for a per-player value with the player, as changed. {@link #tick(MinecraftServer)} runs at the
 * end of each server tick and sends the changes of the tick to each player whose client has the channel and the Tine
 * of the value, at most one {@code SYNC} message for each player, split only above the clientbound message cap. Each
 * connection keeps the encoded bytes of the last value that it sent for each value (a {@link Session}), and a client
 * that got nothing has the default value. A value whose bytes are the bytes that the client has is not sent, so a value
 * that changed and changed back in one tick sends nothing.
 * <p>
 * A new connection, and a connection after each {@code LOG_IN}, which a reconfiguration fires again, gets the full
 * state: on the first tick where the loader says that its client can get frames, every value of each Tine that is on
 * for it that differs from what the client has. This tick is the login tick for a client that has the channel at the
 * login. A NeoForge client on a Fabric server registers the channel only in the game, so it gets the full state on the
 * first tick after its register comes. Values that the server set before then are not lost, because the full state
 * reads the values that the server holds then.
 *
 * <h2>Players</h2>
 * The per-player values of a player are kept by UUID, never with the player object. {@code LOG_OUT} removes them,
 * unless the player is reconfigured for a runtime dimension type. The connection that set them owns them, so a player
 * who disconnects during a reconfiguration loses them when the connection closes, and the close of another connection
 * of the same account does not remove them. A set for a player who left keeps nothing.
 *
 * <h2>Clients</h2>
 * A client keeps the values that it got as an attachment of its connection, so they go with the connection.
 * {@link #receiveOnClient} drops, at the debug level, a value that the client does not know or whose Tine is off for
 * the connection, and a value that it cannot decode, and applies the others. Then it runs the listeners of the value as
 * the Tine that added them. A throwable of a listener, other than a {@link VirtualMachineError} that is not a
 * {@link StackOverflowError}, is a fault of its Tine: it is logged with the {@link HandlerFaults} of the connection and
 * does not count against anyone.
 *
 * <h2>Teardown</h2>
 * {@link #removeTine(String)} removes the values of a Tine with their server state and their listeners, the listeners
 * that the Tine added to the values of other Tines, and the values of the Tine that this client got.
 */
public final class SyncedValues {

    /**
     * The largest encoded value, in bytes. A larger value is not sent, and an error is logged for its Tine.
     */
    public static final int MAX_VALUE_SIZE = AtlantisFrame.MAX_CLIENTBOUND_MESSAGE_SIZE - 4096;

    private static final int ENTRY_OVERHEAD = 3 * SyncedScan.MAX_ID_LENGTH + 2 * FrameWriter.MAX_VAR_INT_SIZE;
    private static final int MAX_BODY_SIZE = AtlantisFrame.MAX_CLIENTBOUND_MESSAGE_SIZE - FrameWriter.MAX_VAR_INT_SIZE;
    private static final int INITIAL_VALUE_CAPACITY = 64;

    private static final Object LOCK = new Object();
    private static final Map<String, Value> VALUES = new LinkedHashMap<>();
    private static final Set<Value> GLOBAL_CHANGES = new LinkedHashSet<>();
    private static final Map<UUID, PlayerValues> PLAYERS = new HashMap<>();

    private static volatile @Nullable Supplier<@Nullable ConnectionFrames> clientConnection;

    /**
     * Prevents instantiation.
     */
    private SyncedValues() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Declares a synced value of the calling Tine.
     *
     * @param synced the value
     * @throws IllegalArgumentException if another Tine or no Tine makes the call, the name is not valid, the type is
     *     not supported or the default value is not of the type, the scan of the Tine did not find the declaration, or
     *     the Tine already declared the name
     */
    public static void declare(Synced<?> synced) {
        var tineId = synced.tineId();
        var name = synced.name();
        var caller = TineOwnership.callerTine();
        if (!tineId.equals(caller)) {
            var who = caller == null ? "No Tine" : "Tine " + caller;
            throw new IllegalArgumentException(who + " cannot declare the synced value " + name + " of Tine " + tineId + ".");
        }

        if (!ResourceLocation.isValidPath(name) || synced.id().length() > SyncedScan.MAX_ID_LENGTH) {
            throw new IllegalArgumentException("The name \"" + name + "\" of a synced value of Tine " + tineId + " is not a valid resource location path, "
                    + "or the ID " + synced.id() + " is longer than " + SyncedScan.MAX_ID_LENGTH + " characters.");
        }

        var codec = SyncedValues.anyCodec(RecordCodec.ofValue(synced.type()));
        if (!synced.boxedType().isInstance(synced.defaultValue())) {
            throw new IllegalArgumentException("The default value of the synced value " + synced.id() + " is not a " + synced.type().getName() + ".");
        }

        SyncedValues.requireScanned(synced);
        synchronized (LOCK) {
            if (VALUES.containsKey(synced.id())) {
                throw new IllegalArgumentException("Tine " + tineId + " already declared the synced value " + name + ".");
            }

            var value = new Value(synced, codec);
            VALUES.put(synced.id(), value);
            GLOBAL_CHANGES.add(value);
        }
    }

    /**
     * Sets the value of a player.
     *
     * @param synced the value
     * @param player the player
     * @param object the new value
     * @param <T> the type of the value
     * @throws IllegalStateException if the value is global
     * @throws IllegalArgumentException if the new value is not of the type of the value
     */
    public static <T> void set(Synced<T> synced, ServerPlayer player, T object) {
        if (!synced.isPerPlayer()) {
            throw new IllegalStateException("The synced value " + synced.id() + " is global: set it with set(value).");
        }

        SyncedValues.requireInstance(synced, object);
        if (player.hasDisconnected()) {
            return;
        }

        var owner = SyncedValues.session(player);
        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            if (value == null) {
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
     * @throws IllegalStateException if the value is per player
     * @throws IllegalArgumentException if the new value is not of the type of the value
     */
    public static <T> void set(Synced<T> synced, T object) {
        if (synced.isPerPlayer()) {
            throw new IllegalStateException("The synced value " + synced.id() + " is per player: set it with set(player, value).");
        }

        SyncedValues.requireInstance(synced, object);
        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            if (value == null) {
                return;
            }

            value.global = object;
            GLOBAL_CHANGES.add(value);
        }
    }

    /**
     * Gives the value of a player that the server holds, or the global value.
     *
     * @param synced the value
     * @param player the player
     * @return the value, or the default value if the server did not set one
     */
    public static Object get(Synced<?> synced, ServerPlayer player) {
        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            if (value == null) {
                return synced.defaultValue();
            }

            if (!synced.isPerPlayer()) {
                return value.global;
            }

            var state = PLAYERS.get(player.getUUID());
            var object = state == null ? null : state.values.get(value);
            return object == null ? synced.defaultValue() : object;
        }
    }

    /**
     * Gives the value on the side that asks: on a client the value that the server sent last, and on the server thread
     * or a dedicated server the global value that the server holds.
     *
     * @param synced the value
     * @return the value
     * @throws IllegalStateException if the server asks for a value that is per player
     */
    public static Object get(Synced<?> synced) {
        if (SyncedValues.isClientCall()) {
            return SyncedValues.clientValue(synced);
        }

        if (synced.isPerPlayer()) {
            throw new IllegalStateException("The synced value " + synced.id() + " is per player: on the server, get it with get(player).");
        }

        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            return value == null ? synced.defaultValue() : value.global;
        }
    }

    /**
     * Adds a client listener to a value, owned by the calling Tine. A listener for a value whose Tine was torn down is
     * not kept.
     *
     * @param synced the value
     * @param listener gets each new value
     */
    public static void onChange(Synced<?> synced, Consumer<Object> listener) {
        var owner = TineOwnership.callerTine();
        synchronized (LOCK) {
            var value = SyncedValues.live(synced);
            if (value == null) {
                AtlantisLogger.debug("Did not add a listener to the {}, whose Tine was torn down", synced);
                return;
            }

            value.listeners.add(new Listener(owner, listener));
        }
    }

    /**
     * Sends the changes of the tick to the players of a server. Atlantis calls it at the end of each server tick, on
     * the server thread.
     *
     * @param server the server that ticks
     */
    public static void tick(MinecraftServer server) {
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
     * @param enabled tells if the messages and synced values of a Tine are on for the connection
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
     * On a dedicated server it is never called, so {@link Synced#get()} always gives the value of the server there.
     *
     * @param connection gives the frame state of the connection of this client in the game, or {@code null} if there
     *     is none
     */
    public static void installClient(@Nullable Supplier<@Nullable ConnectionFrames> connection) {
        clientConnection = connection;
    }

    /**
     * Marks that the connection of a player gets the full state again, on the next tick where its client can get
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
     * Marks that a connection gets the full state again, and makes it the owner of the values of its player, as a
     * login does.
     *
     * @param frames the frame state of the connection
     * @param player the UUID of the player of the connection
     */
    @VisibleForTesting
    public static void login(ConnectionFrames frames, UUID player) {
        var session = frames.attachment(Session.class, () -> new Session(player));
        session.ready = false;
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
     * Removes the values of all players and the changes, and sets each global value back to its default. Atlantis
     * calls it when the server stopped.
     */
    public static void onServerStopped() {
        synchronized (LOCK) {
            PLAYERS.clear();
            GLOBAL_CHANGES.clear();
            for (var value : VALUES.values()) {
                value.global = value.synced.defaultValue();
            }
        }
    }

    /**
     * Removes the values of a Tine with their server state and listeners, the listeners that the Tine added to other
     * values, and the values of the Tine that this client got. Atlantis calls it at the teardown of the Tine.
     *
     * @param tineId the ID of the Tine
     * @return the number of removed values and listeners
     */
    public static int removeTine(String tineId) {
        int removed;
        synchronized (LOCK) {
            removed = SyncedValues.countOwnedBy(tineId);
            VALUES.values().removeIf(value -> value.tineId().equals(tineId));
            GLOBAL_CHANGES.removeIf(value -> value.tineId().equals(tineId));
            for (var state : PLAYERS.values()) {
                state.values.keySet().removeIf(value -> value.tineId().equals(tineId));
                state.changes.removeIf(value -> value.tineId().equals(tineId));
            }

            for (var value : VALUES.values()) {
                value.listeners.removeIf(listener -> tineId.equals(listener.owner()));
            }
        }

        var values = SyncedValues.clientValues();
        if (values != null) {
            values.values.keySet().removeIf(id -> SyncedValues.namespace(id).equals(tineId));
        }

        return removed;
    }

    /**
     * @param tineId the ID of a Tine
     * @return the number of values that the Tine declared, plus the number of listeners that it added to any value
     */
    public static int countOwnedBy(String tineId) {
        synchronized (LOCK) {
            var count = 0;
            for (var value : VALUES.values()) {
                if (value.tineId().equals(tineId)) {
                    count++;
                }

                for (var listener : value.listeners) {
                    if (tineId.equals(listener.owner())) {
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
     * Removes all values, players and changes, and the link of the client.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        synchronized (LOCK) {
            VALUES.clear();
            GLOBAL_CHANGES.clear();
            PLAYERS.clear();
        }

        clientConnection = null;
    }

    /**
     * Sends the changes, or the full state, to one viewer.
     *
     * @param viewer the player and its client
     * @param global the global values that changed since the last flush
     * @param encodings the encoded global and default values of this flush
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

        if (!viewer.canSend()) {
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
     * Encodes the changes that differ from what a client has, and sends them in as few {@code SYNC} messages as the
     * message cap allows. After a send that fails, the connection gets the full state again later.
     *
     * @param viewer the player and its client
     * @param session the send state of the connection
     * @param changes the values to send, by value
     * @param encodings the encoded global and default values of this flush
     */
    private static void send(Viewer viewer, Session session, Map<Value, Object> changes, Encodings encodings) {
        var access = viewer.registryAccess();
        var entries = new ArrayList<Entry>();
        for (var change : changes.entrySet()) {
            var value = change.getKey();
            if (!viewer.isEnabled(value.tineId())) {
                continue;
            }

            var bytes = value.synced.isPerPlayer() ? SyncedValues.encode(value, change.getValue(), access) : encodings.global(value, change.getValue(), access);
            if (bytes == null) {
                continue;
            }

            var known = session.sent.get(value.id());
            if (known == null) {
                known = encodings.defaultOf(value, access);
            }

            if (!Arrays.equals(bytes, known)) {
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
     * Encodes a value. An error is logged for the Tine of the value.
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
            TridentLogger.logFor(value.tineId(), Severity.ERROR, message, e);
            return null;
        } catch (RuntimeException e) {
            TridentLogger.logFor(value.tineId(), Severity.ERROR, "Cannot send the synced value " + value.id() + ": " + e.getMessage(), e);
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
     * @param enabled tells if the messages and synced values of a Tine are on for the connection
     */
    private static void apply(ConnectionFrames connection, ClientValues values, String id, byte[] bytes, RegistryAccess access, Predicate<String> enabled) {
        Value value;
        synchronized (LOCK) {
            value = VALUES.get(id);
        }

        if (value == null || !enabled.test(value.tineId())) {
            AtlantisLogger.debug("Dropped the synced value {} from the server: this client does not have it, or its Tine is off for the connection", id);
            return;
        }

        Object object;
        var buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), access);
        try {
            object = value.codec.decode(buffer, PacketFlow.CLIENTBOUND);
            if (buffer.isReadable()) {
                throw new DecoderException(buffer.readableBytes() + " bytes are left after the value");
            }
        } catch (DecoderException e) {
            AtlantisLogger.debug("Dropped the synced value {} from the server: {}", id, e.getMessage());
            return;
        }

        values.values.put(id, object);
        for (var listener : value.listeners) {
            SyncedValues.run(connection, value, listener, object);
        }
    }

    /**
     * Runs a listener as its Tine. A throwable of the listener is logged as a fault of the Tine.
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
                TineOwnership.runAs(owner, () -> listener.consumer().accept(object));
            }
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            MessageRegistry.handlerFailed(connection, owner == null ? value.tineId() : owner, "A listener of the synced value " + value.id() + " failed", e);
        }
    }

    /**
     * Gives the value that the client got last.
     *
     * @param synced the value
     * @return the value, or the default value if the client got none on its connection
     */
    private static Object clientValue(Synced<?> synced) {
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
     * Checks if a call of {@link Synced#get()} reads the value of the client: a client is installed, and the call does
     * not come from the thread of a server, such as the integrated server.
     *
     * @return {@code true} for the client value
     */
    private static boolean isClientCall() {
        if (clientConnection == null) {
            return false;
        }

        var server = Mods.modLoader().server();
        return server == null || !server.isSameThread();
    }

    /**
     * Checks that the scan of the Tine of a value found its declaration with the same kind and type.
     *
     * @param synced the value
     * @throws IllegalArgumentException if the scan of a loaded Tine did not find the declaration
     */
    private static void requireScanned(Synced<?> synced) {
        var declared = TineSchemas.syncedValues(synced.tineId());
        if (declared == null) {
            return;
        }

        var found = declared.get(synced.name());
        var type = synced.boxedType().getName();
        if (found != null && found.perPlayer() == synced.isPerPlayer() && found.type().equals(type)) {
            return;
        }

        var kind = synced.isPerPlayer() ? "perPlayer" : "global";
        throw new IllegalArgumentException("The " + synced + " of type " + type + " is not in the schema of Tine " + synced.tineId()
                + ". Declare it in the code of the Tine with a constant name and a class literal, such as Synced." + kind + "(\"" + synced.tineId()
                + "\", \"" + synced.name() + "\", " + synced.type().getSimpleName() + ".class, ...).");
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
     * Gives the declaration of a value, if its Tine was not torn down since. Call it while holding {@link #LOCK}.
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
     * @return the ID of its Tine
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
         * @return {@code true} if the loader says that the client can get frames
         */
        boolean canSend();

        /**
         * @param tineId the ID of a Tine
         * @return {@code true} if the messages and synced values of the Tine are on for the client
         */
        boolean isEnabled(String tineId);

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
     * A player in the game, as a flush sees it. It asks the handshake once for the Tines that are on for the player.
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
         * @return {@code true} if the connection is connected and the loader says that the client has the channel
         */
        @Override
        public boolean canSend() {
            var listener = this.player.connection;
            return listener != null && Frames.canSend(listener);
        }

        /**
         * @param tineId the ID of a Tine
         * @return {@code true} if the client has the Tine with the schema hash of this server
         */
        @Override
        public boolean isEnabled(String tineId) {
            var tines = this.enabled;
            if (tines == null) {
                tines = Handshake.enabledTines(this.player.getUUID());
                this.enabled = tines;
            }

            return tines.contains(tineId);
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
         * @return the ID of the Tine of the value
         */
        String tineId() {
            return this.synced.tineId();
        }
    }

    /**
     * A client listener of a value.
     *
     * @param owner the Tine that added it, or {@code null} if no Tine did
     * @param consumer gets each new value
     */
    private record Listener(@Nullable String owner, Consumer<Object> consumer) {
    }

    /**
     * One value of a {@code SYNC} message.
     *
     * @param id the ID of the value
     * @param bytes the encoded value
     */
    private record Entry(String id, byte[] bytes) {
    }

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
     * The encoded global and default values of one flush, so that each is encoded once for all viewers.
     */
    private static final class Encodings {

        private final Map<Value, byte @Nullable []> global = new HashMap<>();
        private final Map<Value, byte @Nullable []> defaults = new HashMap<>();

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

        /**
         * @param value the declaration
         * @param access the registries of the connection
         * @return the encoded default value, or {@code null} if it cannot be encoded
         */
        byte @Nullable [] defaultOf(Value value, RegistryAccess access) {
            if (!this.defaults.containsKey(value)) {
                this.defaults.put(value, SyncedValues.encode(value, value.synced.defaultValue(), access));
            }
            return this.defaults.get(value);
        }
    }

    /**
     * The send state of one server connection, an attachment of its {@link ConnectionFrames}: whether it got the full
     * state since its last login, and the bytes of the last value that it sent for each value. Only the server thread
     * uses the bytes.
     */
    static final class Session implements AutoCloseable {

        private final UUID player;
        private final Map<String, byte[]> sent = new HashMap<>();
        private volatile boolean ready;

        /**
         * Creates the state of a connection.
         *
         * @param player the UUID of the player of the connection
         */
        Session(UUID player) {
            this.player = player;
        }

        /**
         * Removes the values of the player when the connection closes, if this connection owns them. A player who
         * disconnects during a reconfiguration thus loses them, because {@code LOG_OUT} does not fire again.
         */
        @Override
        public void close() {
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
    }
}

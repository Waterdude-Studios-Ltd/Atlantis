package de.waterdu.atlantis.network.internal;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.reflect.TypeToken;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.AddonRequest;
import de.waterdu.atlantis.network.AddonRequestException;
import de.waterdu.atlantis.network.AddonRequestException.Reason;
import de.waterdu.atlantis.network.internal.decode.OverworkException;
import de.waterdu.atlantis.network.internal.decode.WorkRate;
import de.waterdu.atlantis.network.internal.frame.BadFrameException;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameRate;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.frame.HandlerFaults;
import de.waterdu.atlantis.network.internal.frame.ReceiveRate;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The message and request handlers of the addons, and the sends and dispatch of {@link FrameKind#MESSAGE},
 * {@link FrameKind#REQUEST} and {@link FrameKind#REPLY} frames. {@code Network} is its public face.
 *
 * <h2>Wire format</h2>
 * Each body is read with {@link FrameReader.Frame#read} and {@link RecordCodec#decode}:
 * <ul>
 *     <li>{@link FrameKind#MESSAGE}: the message ID (string, at most {@link #MAX_ID_LENGTH} characters), then the
 *     record.</li>
 *     <li>{@link FrameKind#REQUEST}, from a client only: the number of the request (VarInt, at least {@code 1}), the
 *     message ID, then the record.</li>
 *     <li>{@link FrameKind#REPLY}, from the server only: the number of the request (VarInt), a status byte, then the
 *     reply value for {@link #REPLY_OK}, or the message of the failure (string, at most
 *     {@link #MAX_FAILURE_LENGTH} characters) for {@link #REPLY_REFUSED}, {@link #REPLY_NOT_HANDLED} and
 *     {@link #REPLY_UNKNOWN}.</li>
 * </ul>
 *
 * <h2>Checks</h2>
 * A message or request is a bad frame of the peer when its ID is of an addon that the handshake never advertised to the
 * connection, when the addon has no message with the ID, when its body cannot be read, or when a message comes as a
 * request or a request as a message. A message of an advertised addon whose messages are off for the connection, such
 * as after a hello that came too late or an unload of the addon, is dropped without counting, and such a request gets
 * a failed reply at once. A message whose addon has no handler for it, such as while the addon reloads, is dropped
 * without counting, and such a request gets a failed reply. On the server, a message or request that comes while the
 * game listener of the player does not accept messages, such as between {@code switchToConfig} and the
 * acknowledgement of the client, is dropped without counting and without a reply. The client fails its requests
 * itself when its configuration starts ({@link Requests#onConfigurationStart()}), and drops a reply that comes later.
 *
 * <h2>Threads and owners</h2>
 * {@link Frames} runs the dispatch on the server thread or the client main thread. Each handler runs there as its
 * addon, with {@link AddonOwnership#runAs(String, Runnable)}. A throwable of a handler, other than a
 * {@link VirtualMachineError} that is not a {@link StackOverflowError}, is the fault of its addon, never of the peer:
 * it is logged through {@link TridentLogger#logFor} with the {@link HandlerFaults} of the connection. A failed request
 * handler sends a failed reply that names only the request, so that no detail of the server reaches the client. Only
 * the message and the {@link Reason} of an {@link AddonRequestException} go to the client, as the addon gives them.
 * Each other failure after the handler started has {@link Reason#UNKNOWN}, because the handler possibly did its work, and
 * each failure before it has {@link Reason#NOT_HANDLED}.
 *
 * <h2>Teardown</h2>
 * {@link #removeAddon(String)} removes the handlers of an addon, fails the requests of the addon that wait for a reply
 * on a client, and sends a failed reply for each request of the addon that a server handler did not answer yet.
 */
public final class MessageRegistry {

    /**
     * The longest message ID on the wire, in characters.
     */
    public static final int MAX_ID_LENGTH = 256;

    /**
     * The longest message of a failed reply on the wire, in characters. A longer message is cut.
     */
    public static final int MAX_FAILURE_LENGTH = 256;

    /**
     * The status byte of a reply that holds the value.
     */
    public static final byte REPLY_OK = 0;

    /**
     * The status byte of a reply that holds the message of a failure with {@link Reason#REFUSED}.
     */
    public static final byte REPLY_REFUSED = 1;

    /**
     * The status byte of a reply that holds the message of a failure with {@link Reason#NOT_HANDLED}.
     */
    public static final byte REPLY_NOT_HANDLED = 2;

    /**
     * The status byte of a reply that holds the message of a failure with {@link Reason#UNKNOWN}.
     */
    public static final byte REPLY_UNKNOWN = 3;

    /**
     * The most requests of one connection that server handlers answer later at one time. While that many wait, each
     * request gets a failed reply with {@link Reason#NOT_HANDLED}, and no handler runs for it, also not a handler
     * that would reply at once.
     */
    public static final int MAX_WAITING = 64;

    private static final int EXPIRE_INTERVAL_TICKS = 20;

    private static final Map<String, ServerHandler> SERVER = new ConcurrentHashMap<>();
    private static final Map<String, ClientHandler> CLIENT = new ConcurrentHashMap<>();
    private static final Map<Class<?>, MessageType> TYPES = new ConcurrentHashMap<>();

    private static volatile @Nullable Supplier<@Nullable Peer> serverOfClient;

    /**
     * Prevents instantiation.
     */
    private MessageRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Sets the server handlers of {@link FrameKind#MESSAGE} and {@link FrameKind#REQUEST}. Atlantis calls it once at
     * init.
     */
    public static void register() {
        Frames.handleOnServer(FrameKind.MESSAGE, MessageRegistry::onServerFrame);
        Frames.handleOnServer(FrameKind.REQUEST, MessageRegistry::onServerFrame);
    }

    /**
     * Installs the link of this client to its server. The client network calls it once. On a dedicated server it is
     * never called, so the sends of a client do nothing there.
     *
     * @param server gives the server that this client is in the game on, or {@code null} if there is none
     */
    public static void installClient(Supplier<@Nullable Peer> server) {
        serverOfClient = server;
    }

    /**
     * Gives the message type of a record class: its addon, its ID, its codec, and for a request the codec of its reply.
     * The type is cached until the teardown of its addon.
     *
     * @param clazz the record class
     * @return the message type
     * @throws IllegalArgumentException if the class is not a record that implements {@link AddonMessage}, is not a
     *     message record that the scan of a loaded addon found, has an ID that is not valid or too long, has a
     *     component type that is not supported, or is an {@link AddonRequest} that does not give a supported reply type
     */
    public static MessageType type(Class<?> clazz) {
        var known = TYPES.get(clazz);
        if (known != null) {
            return known;
        }

        if (!clazz.isRecord() || !AddonMessage.class.isAssignableFrom(clazz)) {
            throw new IllegalArgumentException(clazz.getName() + " is not a record that implements AddonMessage.");
        }

        var addonId = AddonOwnership.ownerOf(clazz);
        var container = addonId == null ? null : Trident.container(addonId);
        if (addonId == null || container == null) {
            throw new IllegalArgumentException(clazz.getName() + " is not a class of a loaded addon.");
        }

        if (!container.messageTypes().contains(clazz.getName())) {
            throw new IllegalArgumentException("The scan of addon " + addonId + " did not find " + clazz.getName() + " as a message record. "
                    + "A record must implement AddonMessage itself, or through an interface of its own addon.");
        }

        var id = MessageSchema.id(addonId, clazz.asSubclass(AddonMessage.class));
        if (id.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException("The ID " + id + " of " + clazz.getName() + " is longer than " + MAX_ID_LENGTH + " characters.");
        }

        var codec = MessageRegistry.anyCodec(RecordCodec.of(clazz.asSubclass(Record.class)));
        var reply = AddonRequest.class.isAssignableFrom(clazz) ? MessageRegistry.anyCodec(RecordCodec.ofValue(MessageRegistry.replyType(clazz))) : null;
        var created = new MessageType(clazz, addonId, id, codec, reply);
        var existing = TYPES.putIfAbsent(clazz, created);
        if (existing != null) {
            return existing;
        }

        AddonContext.recordForOwnerOf(clazz, () -> TYPES.remove(clazz, created));
        return created;
    }

    /**
     * Finds the reply type of a request class, also through interfaces between the class and {@link AddonRequest}, as
     * the annotation processor does.
     *
     * @param clazz the request class
     * @return the reply type
     * @throws IllegalArgumentException if the class uses {@link AddonRequest} as a raw type, or its reply type is a
     *     type variable
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Type replyType(Class<?> clazz) {
        var supertype = TypeToken.of(clazz).getSupertype((Class) AddonRequest.class).getType();
        var reply = supertype instanceof ParameterizedType parameterized ? parameterized.getActualTypeArguments()[0] : null;
        if (reply == null || reply instanceof TypeVariable<?>) {
            throw new IllegalArgumentException("Request " + clazz.getName() + " must give the type of its reply, such as AddonRequest<Integer>.");
        }

        return reply;
    }

    /**
     * Sets the server handler of a message or request type. The calling addon must own the type. A second handler for
     * the type replaces the first, and the replacement is logged.
     *
     * @param clazz the record class
     * @param handler gets the player and the message, and returns the reply of a request, or a
     *     {@link CompletionStage} of it. For a message it returns {@code null}.
     * @param request {@code true} for a request type, {@code false} for a message type
     * @throws IllegalArgumentException if the type is not valid, the calling addon does not own it, or it is a
     *     request and {@code request} is {@code false}, or the other way round
     */
    public static void onServer(Class<?> clazz, BiFunction<ServerPlayer, Object, ?> handler, boolean request) {
        var type = MessageRegistry.type(clazz);
        MessageRegistry.requireCallerOwns(type);
        if (type.isRequest() != request) {
            throw new IllegalArgumentException(clazz.getName() + (request ? " is not an AddonRequest: handle it with onServer." : " is an AddonRequest: handle it with onRequest."));
        }

        if (SERVER.put(type.id(), new ServerHandler(type, handler)) != null) {
            TridentLogger.warn("The server handler of {} of addon {} replaced its handler before", type.id(), type.addonId());
        }
    }

    /**
     * Sets the client handler of a message type. The calling addon must own the type. A second handler for the type
     * replaces the first, and the replacement is logged.
     *
     * @param clazz the record class
     * @param handler gets the message
     * @throws IllegalArgumentException if the type is not valid, the calling addon does not own it, or it is a request
     */
    public static void onClient(Class<?> clazz, Consumer<Object> handler) {
        var type = MessageRegistry.type(clazz);
        MessageRegistry.requireCallerOwns(type);
        if (type.isRequest()) {
            throw new IllegalArgumentException(clazz.getName() + " is an AddonRequest, which only the server handles.");
        }

        if (CLIENT.put(type.id(), new ClientHandler(type, handler)) != null) {
            TridentLogger.warn("The client handler of {} of addon {} replaced its handler before", type.id(), type.addonId());
        }
    }

    /**
     * Sends a message to the client of a player.
     *
     * @param player the player
     * @param message the message
     * @return {@code true} if the message was sent, {@code false} if the client does not have the channel, the
     *     messages of the addon are off for it, or the player object is of before a reconfiguration
     * @throws IllegalArgumentException if the message type is not valid or is a request, or the message is larger
     *     than the clientbound message cap
     */
    public static boolean toClient(ServerPlayer player, Object message) {
        var type = MessageRegistry.messageType(message);
        var listener = player.connection;
        if (listener == null || Frames.isSwitched(listener) || !Handshake.isEnabled(player.getUUID(), type.addonId()) || !Frames.canSend(listener)) {
            return false;
        }

        Handshake.beforeMessage(listener, type.addonId());
        var peer = new PlayerPeer(listener);
        return peer.send(MessageRegistry.write(FrameKind.MESSAGE, 0, type, message, peer.registryAccess(), PacketFlow.CLIENTBOUND));
    }

    /**
     * Sends a message to the client of each player for whom the messages of its addon are on. The message is encoded
     * once.
     *
     * @param message the message
     * @return the number of players that it went to
     * @throws IllegalArgumentException if the message type is not valid or is a request, or the message is larger
     *     than the clientbound message cap
     */
    public static int toClients(Object message) {
        var type = MessageRegistry.messageType(message);
        var server = Mods.modLoader().server();
        if (server == null) {
            return 0;
        }

        var frames = MessageRegistry.write(FrameKind.MESSAGE, 0, type, message, server.registryAccess(), PacketFlow.CLIENTBOUND);
        var sent = 0;
        for (var player : server.getPlayerList().getPlayers()) {
            var listener = player.connection;
            if (listener == null || !Handshake.isEnabled(player.getUUID(), type.addonId())) {
                continue;
            }

            Handshake.beforeMessage(listener, type.addonId());
            if (Frames.send(listener, frames)) {
                sent++;
            }
        }

        return sent;
    }

    /**
     * Sends a message from this client to its server.
     *
     * @param message the message
     * @return {@code true} if the message was sent, {@code false} on a dedicated server, when this client is not in
     *     the game, the server does not have the channel, the messages of the addon are off for the server, or the
     *     message would go above the rate of {@link FrameRate}
     * @throws IllegalArgumentException if the message type is not valid or is a request, or the message is larger
     *     than the serverbound message cap
     */
    public static boolean toServer(Object message) {
        var type = MessageRegistry.messageType(message);
        var peer = MessageRegistry.serverOfClient();
        if (peer == null || !peer.isEnabled(type.addonId())) {
            return false;
        }

        return peer.send(MessageRegistry.write(FrameKind.MESSAGE, 0, type, message, peer.registryAccess(), PacketFlow.SERVERBOUND));
    }

    /**
     * Checks if the messages of an addon are on for the server of this client.
     *
     * @param addonId the ID of the addon
     * @return {@code true} if this client is in the game, its connection is open, and the messages of the addon are on for
     *     the server
     */
    public static boolean serverHasAddon(String addonId) {
        var peer = MessageRegistry.serverOfClient();
        return peer != null && peer.isConnected() && peer.isEnabled(addonId);
    }

    /**
     * Sends a request from this client to its server.
     *
     * @param request the request
     * @return the future of the reply. It fails with {@link AddonRequestException} at once on a dedicated server, when
     *     this client is not in the game or the messages of the addon are off for the server, and later when the
     *     handler on the server fails, the request times out after {@link Requests#TIMEOUT}, the connection closes or
     *     goes back into configuration, or the addon is torn down.
     * @throws IllegalArgumentException if the request type is not valid or is not a request, or the request is larger
     *     than the serverbound message cap
     */
    public static CompletableFuture<Object> request(Object request) {
        var type = MessageRegistry.type(request.getClass());
        if (!type.isRequest()) {
            throw new IllegalArgumentException(type.type().getName() + " is not an AddonRequest: send it with toServer.");
        }

        var future = new CompletableFuture<Object>();
        var peer = MessageRegistry.serverOfClient();
        if (peer == null || !peer.isEnabled(type.addonId())) {
            future.completeExceptionally(new AddonRequestException("The server does not have addon " + type.addonId() + " with the messages of this client", Reason.NOT_HANDLED));
            return future;
        }

        var frames = peer.frames();
        if (frames == null) {
            future.completeExceptionally(new AddonRequestException("The connection to the server closed", Reason.NOT_HANDLED));
            return future;
        }

        var requests = frames.attachment(Requests.class, peer::newRequests);
        var number = requests.add(new Requests.Pending(type.addonId(), type.id(), type.reply(), future, System.nanoTime()));
        if (number == 0) {
            return future;
        }

        List<byte[]> data;
        try {
            data = MessageRegistry.write(FrameKind.REQUEST, number, type, request, peer.registryAccess(), PacketFlow.SERVERBOUND);
        } catch (RuntimeException e) {
            requests.remove(number);
            throw e;
        }

        if (!peer.send(data)) {
            requests.fail(number, "The request could not be sent: the server does not have the channel, or this client sent too much in a short time");
        }

        return future;
    }

    /**
     * Writes a message or request as frames.
     *
     * @param kind {@link FrameKind#MESSAGE} or {@link FrameKind#REQUEST}
     * @param number the number of a request, which a message does not use
     * @param type the message type
     * @param message the message
     * @param access the registries of the connection
     * @param flow the direction of the frames
     * @return the data of the frames
     * @throws IllegalArgumentException if the message cannot be encoded or is larger than the message cap
     */
    public static List<byte[]> write(FrameKind kind, int number, MessageType type, Object message, RegistryAccess access, PacketFlow flow) {
        return FrameWriter.write(kind, buffer -> {
            if (kind == FrameKind.REQUEST) {
                VarInt.write(buffer, number);
            }

            buffer.writeUtf(type.id(), MAX_ID_LENGTH);
            type.codec().encode(buffer, message);
        }, access, flow);
    }

    /**
     * Dispatches a message or request that a client sent, on the server thread. It runs the handler of the message as
     * its addon. For a request it sends the reply, at once or when the {@link CompletionStage} of the handler
     * completes. While {@link #MAX_WAITING} requests of the connection wait, it runs no request handler and answers
     * {@link Reason#NOT_HANDLED}, so that the client can send the request again. A frame that comes while the
     * connection does not accept messages of the game, such as between {@code switchToConfig} and the acknowledgement
     * of the client, is dropped without a reply and without counting, as vanilla drops the packets of the game then. A
     * message that the {@link WorkRate} of the player refuses, or whose decode takes too long, is dropped without
     * counting too, and a request gets {@link Reason#NOT_HANDLED}.
     *
     * @param player the player of the connection
     * @param connection the frame state of the connection
     * @param frame the frame
     * @param peer the client of the player
     * @throws BadFrameException if the frame is bad, as the class Javadoc says
     * @throws io.netty.handler.codec.DecoderException if the record cannot be decoded
     */
    public static void receiveOnServer(ServerPlayer player, ConnectionFrames connection, FrameReader.Frame frame, Peer peer) {
        if (!peer.isConnected()) {
            AtlantisLogger.debug("Dropped a {} frame from {}: the connection does not accept messages of the game", frame.kind(), peer.name());
            return;
        }

        var request = frame.kind() == FrameKind.REQUEST;
        var number = request ? frame.read(VarInt::read) : 0;
        if (request && number <= 0) {
            throw new BadFrameException("A request from " + peer.name() + " has the number " + number);
        }

        var id = frame.read(MessageRegistry::readId);
        var addonId = MessageRegistry.namespace(id);
        if (!MessageRegistry.isKnown(id, addonId, frame.kind(), peer)) {
            AtlantisLogger.debug("Dropped the {} {} from {}: the messages of addon {} are off for the connection", frame.kind(), id, peer.name(), addonId);
            if (request) {
                MessageRegistry.sendFailure(peer, number, Reason.NOT_HANDLED, "The messages of addon " + addonId + " are off for this client");
            }

            return;
        }

        var handler = SERVER.get(id);
        if (handler == null) {
            AtlantisLogger.debug("Dropped the {} {} from {}: addon {} has no server handler for it", frame.kind(), id, peer.name(), addonId);
            if (request) {
                MessageRegistry.sendFailure(peer, number, Reason.NOT_HANDLED, "Addon " + addonId + " has no handler for " + id);
            }

            return;
        }

        var type = handler.type();
        if (type.isRequest() != request) {
            throw new BadFrameException(peer.name() + " sent " + id + " as a " + frame.kind() + " frame");
        }

        var waiting = request ? connection.attached(Waiting.class) : null;
        if (waiting != null && waiting.isFull()) {
            MessageRegistry.sendFailure(peer, number, Reason.NOT_HANDLED, "The server has too many requests of this client that wait");
            return;
        }

        Object message;
        try {
            message = type.codec().decode(frame.body(), ReceiveRate.workOf(connection, player.getUUID()), System.nanoTime());
        } catch (OverworkException e) {
            MessageRegistry.dropped(peer, id, ReceiveRate.workOf(connection, player.getUUID()), e);
            if (request) {
                MessageRegistry.sendFailure(peer, number, Reason.NOT_HANDLED, e.getMessage());
            }

            return;
        }

        frame.requireFullyRead();

        Object result;
        try {
            result = AddonOwnership.runAs(addonId, () -> handler.function().apply(player, message));
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            if (request) {
                MessageRegistry.requestFailed(peer, connection, type, number, e);
            } else {
                MessageRegistry.handlerFailed(connection, addonId, "The server handler of " + id + " failed for " + peer.name(), e);
            }

            return;
        }

        if (!request) {
            return;
        }

        if (result instanceof CompletionStage<?> stage) {
            MessageRegistry.replyLater(peer, connection, type, number, stage);
        } else {
            MessageRegistry.reply(peer, connection, type, number, result);
        }
    }

    /**
     * Logs a message that was dropped because of the limits of its decode: one warn line for each player and minute, and
     * otherwise at the debug level.
     *
     * @param peer the client
     * @param id the ID of the message, whose namespace is the addon
     * @param rate the time limit of the player
     * @param problem why the message was dropped
     */
    private static void dropped(Peer peer, String id, WorkRate rate, OverworkException problem) {
        var before = rate.recordDrop(System.nanoTime());
        if (before < 0) {
            AtlantisLogger.debug("Dropped the message {} from {}: {}", id, peer.name(), problem.getMessage());
            return;
        }

        AtlantisLogger.warn("Dropped the message {} from {}: {} {} Messages dropped since the last such line: {}.", id, peer.name(),
            problem.getMessage(), problem.advice(), before);
    }

    /**
     * Dispatches a message or reply that the server sent, on the client main thread. It runs the handler of a message
     * as its addon, and completes the future of the request of a reply.
     *
     * @param peer the server
     * @param connection the frame state of the connection
     * @param frame the frame
     * @throws BadFrameException if the frame is bad, as the class Javadoc says
     * @throws io.netty.handler.codec.DecoderException if the record or the reply cannot be decoded
     */
    public static void receiveOnClient(Peer peer, ConnectionFrames connection, FrameReader.Frame frame) {
        if (frame.kind() == FrameKind.REPLY) {
            MessageRegistry.receiveReply(connection, frame);
            return;
        }

        if (frame.kind() != FrameKind.MESSAGE) {
            throw new BadFrameException("The server sent a " + frame.kind() + " frame to the message handler of the client");
        }

        var id = frame.read(MessageRegistry::readId);
        var addonId = MessageRegistry.namespace(id);
        if (!MessageRegistry.isKnown(id, addonId, frame.kind(), peer)) {
            AtlantisLogger.debug("Dropped the message {} from the server: the messages of addon {} are off for the connection", id, addonId);
            return;
        }

        var handler = CLIENT.get(id);
        if (handler == null) {
            AtlantisLogger.debug("Dropped the message {} from the server: addon {} has no client handler for it", id, addonId);
            return;
        }

        var message = handler.type().codec().decode(frame.body(), frame.flow());
        frame.requireFullyRead();

        try {
            AddonOwnership.runAs(addonId, () -> handler.function().accept(message));
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            MessageRegistry.handlerFailed(connection, addonId, "The client handler of " + id + " failed", e);
        }
    }

    /**
     * Removes the handlers of an addon, fails the requests of the addon that wait for a reply on this client, and sends
     * a failed reply for each request of the addon that a server handler did not answer yet. Atlantis calls it at the
     * teardown of the addon.
     *
     * @param addonId the ID of the addon
     * @return the number of removed handlers
     */
    public static int removeAddon(String addonId) {
        var removed = MessageRegistry.countOwnedBy(addonId);
        SERVER.values().removeIf(handler -> handler.type().addonId().equals(addonId));
        CLIENT.values().removeIf(handler -> handler.type().addonId().equals(addonId));
        TYPES.values().removeIf(type -> type.addonId().equals(addonId));
        Requests.failAddon(addonId);
        Waiting.failAddon(addonId);
        return removed;
    }

    /**
     * @param addonId the ID of an addon
     * @return the number of handlers of the addon
     */
    public static int countOwnedBy(String addonId) {
        var count = 0;
        for (var handler : SERVER.values()) {
            if (handler.type().addonId().equals(addonId)) {
                count++;
            }
        }

        for (var handler : CLIENT.values()) {
            if (handler.type().addonId().equals(addonId)) {
                count++;
            }
        }

        return count;
    }

    /**
     * Forgets the requests that server handlers did not answer yet. Atlantis calls it when the server stopped, because
     * a connection can close then without handling its disconnection.
     */
    public static void onServerStopped() {
        Waiting.closeAll();
    }

    /**
     * Forgets, once a second, the requests that server handlers did not answer within {@link Requests#TIMEOUT}. Their
     * clients failed them already. The server tick calls it.
     *
     * @param server the server that ticks
     */
    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % EXPIRE_INTERVAL_TICKS == 0) {
            MessageRegistry.expireWaiting(System.nanoTime());
        }
    }

    /**
     * Forgets the requests that server handlers did not answer within {@link Requests#TIMEOUT}, as
     * {@link #tick(MinecraftServer)} does.
     *
     * @param nowNanos the time in nanoseconds, from the origin of {@link System#nanoTime()}
     */
    @VisibleForTesting
    public static void expireWaiting(long nowNanos) {
        Waiting.expireAll(nowNanos);
    }

    /**
     * Removes the server handler of a type, if it has one.
     *
     * @param clazz the record class
     */
    @VisibleForTesting
    public static void removeServerHandler(Class<?> clazz) {
        SERVER.values().removeIf(handler -> handler.type().type() == clazz);
    }

    /**
     * Removes all handlers, types and requests, and the link of the client.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        SERVER.clear();
        CLIENT.clear();
        TYPES.clear();
        serverOfClient = null;
        Requests.resetForTesting();
        Waiting.closeAll();
    }

    /**
     * Handles a message or request frame that a client sent: finds the player of the connection, and dispatches the
     * frame.
     *
     * @param listener the server listener of the connection
     * @param connection the frame state of the connection
     * @param frame the frame
     * @throws BadFrameException if the frame came in the configuration phase, or is bad
     */
    private static void onServerFrame(ServerCommonPacketListenerImpl listener, ConnectionFrames connection, FrameReader.Frame frame) {
        if (!(listener instanceof ServerGamePacketListenerImpl game)) {
            throw new BadFrameException(listener.getOwner().getName() + " sent a " + frame.kind() + " frame in the configuration phase");
        }

        MessageRegistry.receiveOnServer(game.player, connection, frame, new PlayerPeer(game));
    }

    /**
     * Completes the future of the request of a reply. A reply whose request no longer waits, for example because it
     * timed out, is dropped.
     *
     * @param connection the frame state of the connection
     * @param frame the reply
     * @throws BadFrameException if the reply cannot be read or has an unknown status
     */
    private static void receiveReply(ConnectionFrames connection, FrameReader.Frame frame) {
        var number = frame.read(VarInt::read);
        var status = frame.read(RegistryFriendlyByteBuf::readByte);
        var requests = connection.attached(Requests.class);
        var pending = requests == null ? null : requests.remove(number);
        if (pending == null) {
            AtlantisLogger.debug("Dropped the reply to request {}, which no longer waits", number);
            return;
        }

        Object value;
        try {
            var reason = switch (status) {
                case REPLY_OK -> null;
                case REPLY_REFUSED -> Reason.REFUSED;
                case REPLY_NOT_HANDLED -> Reason.NOT_HANDLED;
                case REPLY_UNKNOWN -> Reason.UNKNOWN;
                default -> throw new BadFrameException("The reply to " + pending.id() + " has the unknown status " + status);
            };
            if (reason != null) {
                var message = frame.read(buffer -> buffer.readUtf(MAX_FAILURE_LENGTH));
                frame.requireFullyRead();
                pending.future().completeExceptionally(new AddonRequestException(message, reason));
                return;
            }

            value = pending.reply().decode(frame.body(), frame.flow());
            frame.requireFullyRead();
        } catch (RuntimeException e) {
            pending.future().completeExceptionally(new AddonRequestException("The reply to " + pending.id() + " cannot be read", Reason.UNKNOWN));
            throw e;
        }

        AddonOwnership.runAs(pending.addonId(), () -> pending.future().complete(value));
    }

    /**
     * Sends the reply to a request when the stage of its handler completes, on the thread of the handlers. Until then
     * the request waits in the {@link Waiting} of the connection, so that the teardown of its addon can fail it. The
     * stage keeps only the {@link Answer}, which drops the connection when it is claimed or closed.
     *
     * @param peer the client
     * @param connection the frame state of the connection
     * @param type the request type
     * @param number the number of the request
     * @param stage the stage of the reply
     */
    private static void replyLater(Peer peer, ConnectionFrames connection, MessageType type, int number, CompletionStage<?> stage) {
        var waiting = connection.attachment(Waiting.class, Waiting::new);
        var answer = new Answer(new Target(peer, connection, waiting, type, number), System.nanoTime());
        if (!waiting.add(answer)) {
            return;
        }

        stage.whenComplete((value, error) -> MessageRegistry.complete(answer, value, error));
    }

    /**
     * Sends the reply of a request whose stage completed, on the thread of the handlers, if the request still waits.
     *
     * @param answer the request
     * @param value the value of the stage, if it did not fail
     * @param error the error of the stage, or {@code null} if it did not fail
     */
    private static void complete(Answer answer, @Nullable Object value, @Nullable Throwable error) {
        var target = answer.claim();
        if (target == null) {
            return;
        }

        target.waiting().remove(answer);
        target.peer().execute(() -> {
            if (error == null) {
                MessageRegistry.reply(target.peer(), target.connection(), target.type(), target.number(), value);
                return;
            }

            var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
            MessageRegistry.requestFailed(target.peer(), target.connection(), target.type(), target.number(), cause);
        });
    }

    /**
     * Sends the reply value of a request. A value that is {@code null} or cannot be encoded sends a failed reply.
     *
     * @param peer the client
     * @param connection the frame state of the connection
     * @param type the request type
     * @param number the number of the request
     * @param value the value that the handler gave
     */
    private static void reply(Peer peer, ConnectionFrames connection, MessageType type, int number, @Nullable Object value) {
        if (value == null) {
            MessageRegistry.sendFailure(peer, number, Reason.UNKNOWN, "The handler of " + type.id() + " gave no reply");
            return;
        }

        var reply = type.reply();
        List<byte[]> frames;
        try {
            frames = FrameWriter.write(FrameKind.REPLY, buffer -> {
                VarInt.write(buffer, number);
                buffer.writeByte(REPLY_OK);
                reply.encode(buffer, value);
            }, peer.registryAccess(), PacketFlow.CLIENTBOUND);
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            MessageRegistry.handlerFailed(connection, type.addonId(), "The reply of " + type.id() + " to " + peer.name() + " cannot be sent", e);
            MessageRegistry.sendFailure(peer, number, Reason.UNKNOWN, "The server could not send the reply to " + type.id());
            return;
        }

        peer.send(frames);
    }

    /**
     * Sends a failed reply.
     *
     * @param peer the client
     * @param number the number of the request
     * @param reason what the failure tells about the request
     * @param message why the request failed, cut to {@link #MAX_FAILURE_LENGTH} characters
     */
    private static void sendFailure(Peer peer, int number, Reason reason, String message) {
        var status = switch (reason) {
            case REFUSED -> REPLY_REFUSED;
            case NOT_HANDLED -> REPLY_NOT_HANDLED;
            case UNKNOWN -> REPLY_UNKNOWN;
        };
        var cut = message.length() > MAX_FAILURE_LENGTH ? message.substring(0, MAX_FAILURE_LENGTH) : message;
        peer.send(FrameWriter.write(FrameKind.REPLY, buffer -> {
            VarInt.write(buffer, number);
            buffer.writeByte(status);
            buffer.writeUtf(cut, MAX_FAILURE_LENGTH);
        }, peer.registryAccess(), PacketFlow.CLIENTBOUND));
    }

    /**
     * Sends the failed reply of a request whose handler or stage failed, and logs the failure. An
     * {@link AddonRequestException} is the reason of the addon, not a fault, so it is logged at the debug level.
     *
     * @param peer the client
     * @param connection the frame state of the connection
     * @param type the request type
     * @param number the number of the request
     * @param error the error of the handler
     */
    private static void requestFailed(Peer peer, ConnectionFrames connection, MessageType type, int number, Throwable error) {
        var message = "The server handler of " + type.id() + " failed for " + peer.name();
        if (error instanceof AddonRequestException) {
            AtlantisLogger.debug("{}: {}", message, HandlerFaults.describe(error));
        } else {
            MessageRegistry.handlerFailed(connection, type.addonId(), message, error);
        }

        MessageRegistry.sendFailure(peer, number, MessageRegistry.failureReason(error), MessageRegistry.failureMessage(type.id(), error));
    }

    /**
     * Gives the reason of a failed reply. Only an {@link AddonRequestException} tells that a handler did not do its work.
     *
     * @param error the error of the handler
     * @return the reason
     */
    private static Reason failureReason(Throwable error) {
        return error instanceof AddonRequestException failure ? failure.reason() : Reason.UNKNOWN;
    }

    /**
     * Gives the message of a failed reply. The message of an {@link AddonRequestException} is the reason that the addon
     * shows the player, so it goes as it is. Any other error can hold details of the server, such as a database host,
     * a file path or a token, so only the ID goes, and the error stays in the server log.
     *
     * @param id the message ID of the request
     * @param error the error of the handler
     * @return the message of the failed reply
     */
    private static String failureMessage(String id, Throwable error) {
        if (error instanceof AddonRequestException reason && reason.getMessage() != null) {
            return reason.getMessage();
        }
        return "The handler of " + id + " failed";
    }

    /**
     * Logs a fault of the handler of an addon at the warn level, through {@link TridentLogger#logFor}, if the
     * {@link HandlerFaults} of the connection allow it, and otherwise at the debug level without its stack.
     *
     * @param connection the frame state of the connection
     * @param addonId the ID of the addon
     * @param message what failed
     * @param error the error of the handler
     */
    static void handlerFailed(ConnectionFrames connection, String addonId, String message, Throwable error) {
        var skipped = connection.handlerFaults().record(System.nanoTime() / 1_000_000);
        if (skipped < 0) {
            TridentLogger.debug("[{}] {}: {}", addonId, message, HandlerFaults.describe(error));
            return;
        }

        var line = switch (skipped) {
            case 0 -> message;
            case 1 -> message + ". 1 more fault of handlers on this connection since the last warn line was logged only at the debug level";
            default -> message + ". " + skipped + " more faults of handlers on this connection since the last warn line were logged only at the debug level";
        };
        TridentLogger.logFor(addonId, Severity.WARN, line, error);
    }

    /**
     * Checks the ID of a message that a peer sent.
     *
     * @param id the message ID
     * @param addonId the ID of the addon of the message, the namespace of the message ID
     * @param kind the kind of the frame
     * @param peer the peer
     * @return {@code true} if the messages of the addon are on for the peer and the addon has a message with the ID,
     *     {@code false} if the messages of the addon are off for the peer, but the handshake advertised the addon to
     *     it, such as after a hello that came too late or an unload of the addon
     * @throws BadFrameException if the handshake never advertised the addon to the peer, or the addon has no message
     *     with the ID
     */
    private static boolean isKnown(String id, String addonId, FrameKind kind, Peer peer) {
        if (!peer.isEnabled(addonId)) {
            if (peer.wasAdvertised(addonId)) {
                return false;
            }

            throw new BadFrameException(peer.name() + " sent the " + kind + " " + id + ", whose addon is not on for the connection");
        }

        if (!AddonSchemas.messageIds(addonId).contains(id)) {
            throw new BadFrameException(peer.name() + " sent the unknown " + kind + " " + id);
        }

        return true;
    }

    /**
     * @param id a message ID
     * @return the namespace of the ID, which is the ID of its addon, or an empty string if the ID has none
     */
    private static String namespace(String id) {
        var colon = id.indexOf(':');
        return colon < 0 ? "" : id.substring(0, colon);
    }

    /**
     * @param buffer the body of a frame
     * @return the message ID at the read position
     */
    private static String readId(RegistryFriendlyByteBuf buffer) {
        return buffer.readUtf(MAX_ID_LENGTH);
    }

    /**
     * Gives the message type of a message that is not a request.
     *
     * @param message the message
     * @return the message type
     * @throws IllegalArgumentException if the type is not valid or is a request
     */
    private static MessageType messageType(Object message) {
        var type = MessageRegistry.type(message.getClass());
        if (type.isRequest()) {
            throw new IllegalArgumentException(type.type().getName() + " is an AddonRequest: send it with request.");
        }
        return type;
    }

    /**
     * @return the server that this client is in the game on, or {@code null} on a dedicated server or out of the game
     */
    private static @Nullable Peer serverOfClient() {
        var link = serverOfClient;
        return link == null ? null : link.get();
    }

    /**
     * Checks that the calling addon owns a message type.
     *
     * @param type the message type
     * @throws IllegalArgumentException if no addon or another addon makes the call
     */
    private static void requireCallerOwns(MessageType type) {
        var caller = AddonOwnership.callerAddon();
        if (!type.addonId().equals(caller)) {
            var who = caller == null ? "No addon" : "Addon " + caller;
            throw new IllegalArgumentException(who + " cannot handle " + type.type().getName() + ", which is a message of addon " + type.addonId() + ".");
        }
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
     * A message type.
     *
     * @param type the record class
     * @param addonId the ID of the addon that owns the record
     * @param id the message ID
     * @param codec the codec of the record
     * @param reply the codec of the reply of a request, or {@code null} for a message
     */
    public record MessageType(Class<?> type, String addonId, String id, RecordCodec<Object> codec, @Nullable RecordCodec<Object> reply) {

        /**
         * @return {@code true} if the type is an {@link AddonRequest}
         */
        public boolean isRequest() {
            return this.reply != null;
        }

        /**
         * @return the codec of the reply
         * @throws IllegalStateException if the type is not a request
         */
        @Override
        public RecordCodec<Object> reply() {
            if (this.reply == null) {
                throw new IllegalStateException(this.type.getName() + " is not a request");
            }
            return this.reply;
        }
    }

    /**
     * The server handler of a message or request type.
     *
     * @param type the message type
     * @param function gets the player and the message, and returns the reply of a request
     */
    private record ServerHandler(MessageType type, BiFunction<ServerPlayer, Object, ?> function) {}

    /**
     * The client handler of a message type.
     *
     * @param type the message type
     * @param function gets the message
     */
    private record ClientHandler(MessageType type, Consumer<Object> function) {}

    /**
     * The client of a player in the game.
     *
     * @param listener the game listener of the player
     */
    private record PlayerPeer(ServerGamePacketListenerImpl listener) implements Peer {

        /**
         * @return the name of the player
         */
        @Override
        public String name() {
            return this.listener.getOwner().getName();
        }

        /**
         * @param addonId the ID of the addon
         * @return {@code true} if the client of the player has the addon with the schema hash of this server, and the
         *     latest hello request of the connection advertised the addon
         */
        @Override
        public boolean isEnabled(String addonId) {
            return Handshake.isEnabled(this.listener.player.getUUID(), addonId);
        }

        /**
         * @return the registries of the server
         */
        @Override
        public RegistryAccess registryAccess() {
            return this.server().registryAccess();
        }

        /**
         * @param frames the data of the frames
         * @return {@code true} if the frames were sent
         */
        @Override
        public boolean send(List<byte[]> frames) {
            return Frames.send(this.listener, frames);
        }

        /**
         * @param task the task to run on the server thread
         */
        @Override
        public void execute(Runnable task) {
            Frames.onServerThread(this.server(), task);
        }

        /**
         * @return {@code true} while the connection accepts packets
         */
        @Override
        public boolean isConnected() {
            return this.listener.isAcceptingMessages();
        }

        /**
         * @param addonId the ID of the addon
         * @return {@code true} if a hello request of the connection advertised the addon to the client
         */
        @Override
        public boolean wasAdvertised(String addonId) {
            return Handshake.advertised(Frames.frames(this.listener)).contains(addonId);
        }

        /**
         * @return the frame state of the connection
         */
        @Override
        public @Nullable ConnectionFrames frames() {
            return Frames.frames(this.listener);
        }

        /**
         * @return a table that keeps the connection and the server
         */
        @Override
        public Requests newRequests() {
            var connection = ((MixinServerCommonPacketListenerImpl) (Object) this.listener).atlantis$getConnection();
            var server = this.server();
            return new Requests(connection::isConnected, task -> Frames.onServerThread(server, task));
        }

        /**
         * @return the server of the connection
         */
        private MinecraftServer server() {
            return ((MixinServerCommonPacketListenerImpl) (Object) this.listener).atlantis$getServer();
        }
    }

    /**
     * What a request that a server handler answers later needs for its reply.
     *
     * @param peer the client
     * @param connection the frame state of the connection
     * @param waiting the requests of the connection that wait
     * @param type the request type
     * @param number the number of the request
     */
    private record Target(Peer peer, ConnectionFrames connection, Waiting waiting, MessageType type, int number) {}

    /**
     * A request that a server handler answers later. The stage of the handler keeps it until the stage completes, so it
     * gives up its {@link Target} when it is claimed: after the reply, the teardown of its addon, its expiry or the
     * close of the connection, nothing that the stage keeps holds the player.
     */
    private static final class Answer {

        private final AtomicReference<@Nullable Target> target;
        private final long createdNanos;

        /**
         * Creates the answer.
         *
         * @param target what the reply needs
         * @param createdNanos when the request came, in nanoseconds from the origin of {@link System#nanoTime()}
         */
        Answer(Target target, long createdNanos) {
            this.target = new AtomicReference<>(target);
            this.createdNanos = createdNanos;
        }

        /**
         * @return what the reply needs, or {@code null} if the answer is claimed
         */
        @Nullable Target target() {
            return this.target.get();
        }

        /**
         * Claims the answer, so that it is sent once, and drops what the reply needs.
         *
         * @return what the reply needs the first time, {@code null} after that
         */
        @Nullable Target claim() {
            return this.target.getAndSet(null);
        }
    }

    /**
     * The requests of one connection that server handlers answer later, an attachment of the {@link ConnectionFrames}
     * of the connection. The connection closes it when it handles its disconnection, so no request keeps a player who
     * left. It holds at most {@link #MAX_WAITING} requests, and forgets a request after {@link Requests#TIMEOUT}.
     */
    static final class Waiting implements AutoCloseable {

        private static final Set<Waiting> OPEN = ConcurrentHashMap.newKeySet();

        private final Set<Answer> answers = ConcurrentHashMap.newKeySet();
        private volatile boolean closed;

        /**
         * Creates the requests of a connection.
         */
        Waiting() {
            OPEN.add(this);
        }

        /**
         * Sends a failed reply for each request of an addon in each open connection.
         *
         * @param addonId the ID of the addon
         */
        static void failAddon(String addonId) {
            for (var waiting : List.copyOf(OPEN)) {
                for (var answer : List.copyOf(waiting.answers)) {
                    var target = answer.target();
                    if (target == null || !target.type().addonId().equals(addonId)) {
                        continue;
                    }

                    var claimed = answer.claim();
                    waiting.answers.remove(answer);
                    if (claimed != null) {
                        MessageRegistry.sendFailure(claimed.peer(), claimed.number(), Reason.UNKNOWN, "Addon " + addonId + " was unloaded");
                    }
                }
            }
        }

        /**
         * Forgets each request of each open connection that waited longer than {@link Requests#TIMEOUT}. Its client
         * failed it already, so no reply is sent.
         *
         * @param nowNanos the time in nanoseconds, from the origin of {@link System#nanoTime()}
         */
        static void expireAll(long nowNanos) {
            for (var waiting : List.copyOf(OPEN)) {
                waiting.answers.removeIf(answer -> nowNanos - answer.createdNanos >= Requests.TIMEOUT.toNanos() && answer.claim() != null);
            }
        }

        /**
         * Closes the requests of each connection.
         */
        static void closeAll() {
            for (var waiting : List.copyOf(OPEN)) {
                waiting.close();
            }
        }

        /**
         * @return {@code true} if the connection has {@link #MAX_WAITING} requests that wait
         */
        boolean isFull() {
            return this.answers.size() >= MAX_WAITING;
        }

        /**
         * Adds a request.
         *
         * @param answer the request
         * @return {@code true} if it was added, {@code false} if the connection closed
         */
        boolean add(Answer answer) {
            if (this.closed) {
                answer.claim();
                return false;
            }

            this.answers.add(answer);
            if (this.closed) {
                this.answers.remove(answer);
                answer.claim();
                return false;
            }

            return true;
        }

        /**
         * Removes a request that got its reply.
         *
         * @param answer the request
         */
        void remove(Answer answer) {
            this.answers.remove(answer);
        }

        /**
         * Forgets the requests, so that no reply is sent for them.
         */
        @Override
        public void close() {
            this.closed = true;
            for (var answer : this.answers) {
                answer.claim();
            }

            this.answers.clear();
            OPEN.remove(this);
        }
    }
}

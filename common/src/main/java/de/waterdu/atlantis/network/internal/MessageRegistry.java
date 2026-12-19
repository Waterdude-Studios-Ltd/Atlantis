package de.waterdu.atlantis.network.internal;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.reflect.TypeToken;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.AtlantisLogger.Severity;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.network.TineRequest;
import de.waterdu.atlantis.network.TineRequestException;
import de.waterdu.atlantis.trident.TineContext;
import de.waterdu.atlantis.trident.TineOwnership;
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
 * The message and request handlers of the Tines, and the sends and dispatch of {@link FrameKind#MESSAGE},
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
 *     {@link #MAX_FAILURE_LENGTH} characters) for {@link #REPLY_FAILED}.</li>
 * </ul>
 *
 * <h2>Checks</h2>
 * A message or request is a bad frame of the peer when its ID is of a Tine that the handshake never advertised to the
 * connection, when the Tine has no message with the ID, when its body cannot be read, or when a message comes as a
 * request or a request as a message. A message of an advertised Tine whose messages are off for the connection, such
 * as after a hello that came too late or an unload of the Tine, is dropped without counting, and such a request gets
 * a failed reply at once. A message
 * whose Tine has no handler for it, such as while the Tine reloads, is dropped without counting, and such a request
 * gets a failed reply.
 *
 * <h2>Threads and owners</h2>
 * {@link Frames} runs the dispatch on the server thread or the client main thread. Each handler runs there as its
 * Tine, with {@link TineOwnership#runAs(String, Runnable)}. A throwable of a handler, other than a
 * {@link VirtualMachineError} that is not a {@link StackOverflowError}, is the fault of its Tine, never of the peer: it
 * is logged through {@link TridentLogger#logFor} with the {@link HandlerFaults} of the connection. A failed request
 * handler sends a failed reply that names only the request, so that no detail of the server reaches the client. Only
 * the message of a {@link TineRequestException} goes to the client, as the reason that the Tine gives.
 *
 * <h2>Teardown</h2>
 * {@link #removeTine(String)} removes the handlers of a Tine, fails the requests of the Tine that wait for a reply on
 * a client, and sends a failed reply for each request of the Tine that a server handler did not answer yet.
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
     * The status byte of a reply that holds the message of a failure.
     */
    public static final byte REPLY_FAILED = 1;

    /**
     * The most requests of one connection that server handlers answer later at one time. A request past it gets a
     * failed reply at once.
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
     * Gives the message type of a record class: its Tine, its ID, its codec, and for a request the codec of its reply.
     * The type is cached until the teardown of its Tine.
     *
     * @param clazz the record class
     * @return the message type
     * @throws IllegalArgumentException if the class is not a record that implements {@link TineMessage}, is not a
     *     message record that the scan of a loaded Tine found, has an ID that is not valid or too long, has a component
     *     type that is not supported, or is a {@link TineRequest} that does not give a supported reply type
     */
    public static MessageType type(Class<?> clazz) {
        var known = TYPES.get(clazz);
        if (known != null) {
            return known;
        }

        if (!clazz.isRecord() || !TineMessage.class.isAssignableFrom(clazz)) {
            throw new IllegalArgumentException(clazz.getName() + " is not a record that implements TineMessage.");
        }

        var tineId = TineOwnership.ownerOf(clazz);
        var container = tineId == null ? null : Trident.container(tineId);
        if (tineId == null || container == null) {
            throw new IllegalArgumentException(clazz.getName() + " is not a class of a loaded Tine.");
        }

        if (!container.messageTypes().contains(clazz.getName())) {
            throw new IllegalArgumentException("The scan of Tine " + tineId + " did not find " + clazz.getName() + " as a message record. "
                    + "A record must implement TineMessage itself, or through an interface of its own Tine.");
        }

        var id = MessageSchema.id(tineId, clazz.asSubclass(TineMessage.class));
        if (id.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException("The ID " + id + " of " + clazz.getName() + " is longer than " + MAX_ID_LENGTH + " characters.");
        }

        var codec = MessageRegistry.anyCodec(RecordCodec.of(clazz.asSubclass(Record.class)));
        var reply = TineRequest.class.isAssignableFrom(clazz) ? MessageRegistry.anyCodec(RecordCodec.ofValue(MessageRegistry.replyType(clazz))) : null;
        var created = new MessageType(clazz, tineId, id, codec, reply);
        var existing = TYPES.putIfAbsent(clazz, created);
        if (existing != null) {
            return existing;
        }

        TineContext.recordForOwnerOf(clazz, () -> TYPES.remove(clazz, created));
        return created;
    }

    /**
     * Finds the reply type of a request class, also through interfaces between the class and {@link TineRequest}, as
     * the annotation processor does.
     *
     * @param clazz the request class
     * @return the reply type
     * @throws IllegalArgumentException if the class uses {@link TineRequest} as a raw type, or its reply type is a type
     *     variable
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Type replyType(Class<?> clazz) {
        var supertype = TypeToken.of(clazz).getSupertype((Class) TineRequest.class).getType();
        var reply = supertype instanceof ParameterizedType parameterized ? parameterized.getActualTypeArguments()[0] : null;
        if (reply == null || reply instanceof TypeVariable<?>) {
            throw new IllegalArgumentException("Request " + clazz.getName() + " must give the type of its reply, such as TineRequest<Integer>.");
        }

        return reply;
    }

    /**
     * Sets the server handler of a message or request type. The calling Tine must own the type. A second handler for
     * the type replaces the first, and the replacement is logged.
     *
     * @param clazz the record class
     * @param handler gets the player and the message, and returns the reply of a request, or a
     *     {@link CompletionStage} of it. For a message it returns {@code null}.
     * @param request {@code true} for a request type, {@code false} for a message type
     * @throws IllegalArgumentException if the type is not valid, the calling Tine does not own it, or it is a
     *     request and {@code request} is {@code false}, or the other way round
     */
    public static void onServer(Class<?> clazz, BiFunction<ServerPlayer, Object, ?> handler, boolean request) {
        var type = MessageRegistry.type(clazz);
        MessageRegistry.requireCallerOwns(type);
        if (type.isRequest() != request) {
            throw new IllegalArgumentException(clazz.getName() + (request ? " is not a TineRequest: handle it with onServer." : " is a TineRequest: handle it with onRequest."));
        }

        if (SERVER.put(type.id(), new ServerHandler(type, handler)) != null) {
            TridentLogger.warn("The server handler of {} of Tine {} replaced its handler before", type.id(), type.tineId());
        }
    }

    /**
     * Sets the client handler of a message type. The calling Tine must own the type. A second handler for the type
     * replaces the first, and the replacement is logged.
     *
     * @param clazz the record class
     * @param handler gets the message
     * @throws IllegalArgumentException if the type is not valid, the calling Tine does not own it, or it is a request
     */
    public static void onClient(Class<?> clazz, Consumer<Object> handler) {
        var type = MessageRegistry.type(clazz);
        MessageRegistry.requireCallerOwns(type);
        if (type.isRequest()) {
            throw new IllegalArgumentException(clazz.getName() + " is a TineRequest, which only the server handles.");
        }

        if (CLIENT.put(type.id(), new ClientHandler(type, handler)) != null) {
            TridentLogger.warn("The client handler of {} of Tine {} replaced its handler before", type.id(), type.tineId());
        }
    }

    /**
     * Sends a message to the client of a player.
     *
     * @param player the player
     * @param message the message
     * @return {@code true} if the message was sent, {@code false} if the client does not have the channel or the
     *     messages of the Tine are off for it
     * @throws IllegalArgumentException if the message type is not valid or is a request, or the message is larger
     *     than the clientbound message cap
     */
    public static boolean toClient(ServerPlayer player, Object message) {
        var type = MessageRegistry.messageType(message);
        var listener = player.connection;
        if (listener == null || !Handshake.info(player.getUUID()).hasTine(type.tineId()) || !Frames.canSend(listener)) {
            return false;
        }

        var peer = new PlayerPeer(listener);
        return peer.send(MessageRegistry.write(FrameKind.MESSAGE, 0, type, message, peer.registryAccess(), PacketFlow.CLIENTBOUND));
    }

    /**
     * Sends a message to the client of each player for whom the messages of its Tine are on. The message is encoded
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
            if (listener != null && Handshake.info(player.getUUID()).hasTine(type.tineId()) && Frames.send(listener, frames)) {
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
     *     the game, the server does not have the channel, or the messages of the Tine are off for the server
     * @throws IllegalArgumentException if the message type is not valid or is a request, or the message is larger
     *     than the serverbound message cap
     */
    public static boolean toServer(Object message) {
        var type = MessageRegistry.messageType(message);
        var peer = MessageRegistry.serverOfClient();
        if (peer == null || !peer.isEnabled(type.tineId())) {
            return false;
        }

        return peer.send(MessageRegistry.write(FrameKind.MESSAGE, 0, type, message, peer.registryAccess(), PacketFlow.SERVERBOUND));
    }

    /**
     * Sends a request from this client to its server.
     *
     * @param request the request
     * @return the future of the reply. It fails with {@link TineRequestException} at once on a dedicated server, when
     *     this client is not in the game or the messages of the Tine are off for the server, and later when the
     *     handler on the server fails, the request times out after {@link Requests#TIMEOUT}, the connection closes or
     *     the Tine is torn down.
     * @throws IllegalArgumentException if the request type is not valid or is not a request, or the request is larger
     *     than the serverbound message cap
     */
    public static CompletableFuture<Object> request(Object request) {
        var type = MessageRegistry.type(request.getClass());
        if (!type.isRequest()) {
            throw new IllegalArgumentException(type.type().getName() + " is not a TineRequest: send it with toServer.");
        }

        var future = new CompletableFuture<Object>();
        var peer = MessageRegistry.serverOfClient();
        if (peer == null || !peer.isEnabled(type.tineId())) {
            future.completeExceptionally(new TineRequestException("The server does not have Tine " + type.tineId() + " with the messages of this client"));
            return future;
        }

        var frames = peer.frames();
        if (frames == null) {
            future.completeExceptionally(new TineRequestException("The connection to the server closed"));
            return future;
        }

        var requests = frames.attachment(Requests.class, peer::newRequests);
        var number = requests.add(new Requests.Pending(type.tineId(), type.id(), type.reply(), future, System.nanoTime()));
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
            requests.fail(number, "The request could not be sent: the server does not have the channel, or this client sent more than " + FrameRate.FRAMES_PER_SECOND + " frames each second");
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
     * its Tine. For a request it sends the reply, at once or when the {@link CompletionStage} of the handler completes.
     *
     * @param player the player of the connection
     * @param connection the frame state of the connection
     * @param frame the frame
     * @param peer the client of the player
     * @throws BadFrameException if the frame is bad, as the class Javadoc says
     * @throws io.netty.handler.codec.DecoderException if the record cannot be decoded
     */
    public static void receiveOnServer(ServerPlayer player, ConnectionFrames connection, FrameReader.Frame frame, Peer peer) {
        var request = frame.kind() == FrameKind.REQUEST;
        var number = request ? frame.read(VarInt::read) : 0;
        if (request && number <= 0) {
            throw new BadFrameException("A request from " + peer.name() + " has the number " + number);
        }

        var id = frame.read(MessageRegistry::readId);
        var tineId = MessageRegistry.namespace(id);
        if (!MessageRegistry.isKnown(id, tineId, frame.kind(), peer)) {
            AtlantisLogger.debug("Dropped the {} {} from {}: the messages of Tine {} are off for the connection", frame.kind(), id, peer.name(), tineId);
            if (request) {
                MessageRegistry.sendFailure(peer, number, "The messages of Tine " + tineId + " are off for this client");
            }

            return;
        }

        var handler = SERVER.get(id);
        if (handler == null) {
            AtlantisLogger.debug("Dropped the {} {} from {}: Tine {} has no server handler for it", frame.kind(), id, peer.name(), tineId);
            if (request) {
                MessageRegistry.sendFailure(peer, number, "Tine " + tineId + " has no handler for " + id);
            }

            return;
        }

        var type = handler.type();
        if (type.isRequest() != request) {
            throw new BadFrameException(peer.name() + " sent " + id + " as a " + frame.kind() + " frame");
        }

        var message = type.codec().decode(frame.body(), frame.flow());
        frame.requireFullyRead();

        Object result;
        try {
            result = TineOwnership.runAs(tineId, () -> handler.function().apply(player, message));
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            MessageRegistry.handlerFailed(connection, tineId, "The server handler of " + id + " failed for " + peer.name(), e);
            if (request) {
                MessageRegistry.sendFailure(peer, number, MessageRegistry.failureMessage(id, e));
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
     * Dispatches a message or reply that the server sent, on the client main thread. It runs the handler of a message
     * as its Tine, and completes the future of the request of a reply.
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
        var tineId = MessageRegistry.namespace(id);
        if (!MessageRegistry.isKnown(id, tineId, frame.kind(), peer)) {
            AtlantisLogger.debug("Dropped the message {} from the server: the messages of Tine {} are off for the connection", id, tineId);
            return;
        }

        var handler = CLIENT.get(id);
        if (handler == null) {
            AtlantisLogger.debug("Dropped the message {} from the server: Tine {} has no client handler for it", id, tineId);
            return;
        }

        var message = handler.type().codec().decode(frame.body(), frame.flow());
        frame.requireFullyRead();

        try {
            TineOwnership.runAs(tineId, () -> handler.function().accept(message));
        } catch (Throwable e) {
            Frames.rethrowIfFatal(e);
            MessageRegistry.handlerFailed(connection, tineId, "The client handler of " + id + " failed", e);
        }
    }

    /**
     * Removes the handlers of a Tine, fails the requests of the Tine that wait for a reply on this client, and sends
     * a failed reply for each request of the Tine that a server handler did not answer yet. Atlantis calls it at the
     * teardown of the Tine.
     *
     * @param tineId the ID of the Tine
     * @return the number of removed handlers
     */
    public static int removeTine(String tineId) {
        var removed = MessageRegistry.countOwnedBy(tineId);
        SERVER.values().removeIf(handler -> handler.type().tineId().equals(tineId));
        CLIENT.values().removeIf(handler -> handler.type().tineId().equals(tineId));
        TYPES.values().removeIf(type -> type.tineId().equals(tineId));
        Requests.failTine(tineId);
        Waiting.failTine(tineId);
        return removed;
    }

    /**
     * @param tineId the ID of a Tine
     * @return the number of handlers of the Tine
     */
    public static int countOwnedBy(String tineId) {
        var count = 0;
        for (var handler : SERVER.values()) {
            if (handler.type().tineId().equals(tineId)) {
                count++;
            }
        }

        for (var handler : CLIENT.values()) {
            if (handler.type().tineId().equals(tineId)) {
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
            Waiting.expireAll(System.nanoTime());
        }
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
            if (status == REPLY_FAILED) {
                var message = frame.read(buffer -> buffer.readUtf(MAX_FAILURE_LENGTH));
                frame.requireFullyRead();
                pending.future().completeExceptionally(new TineRequestException(message));
                return;
            }

            if (status != REPLY_OK) {
                throw new BadFrameException("The reply to " + pending.id() + " has the unknown status " + status);
            }

            value = pending.reply().decode(frame.body(), frame.flow());
            frame.requireFullyRead();
        } catch (RuntimeException e) {
            pending.future().completeExceptionally(new TineRequestException("The reply to " + pending.id() + " cannot be read"));
            throw e;
        }

        TineOwnership.runAs(pending.tineId(), () -> pending.future().complete(value));
    }

    /**
     * Sends the reply to a request when the stage of its handler completes, on the thread of the handlers. Until then
     * the request waits in the {@link Waiting} of the connection, so that the teardown of its Tine can fail it. A
     * connection with {@link #MAX_WAITING} requests that wait gets a failed reply at once. The stage keeps only the
     * {@link Answer}, which drops the connection when it is claimed or closed.
     *
     * @param peer the client
     * @param connection the frame state of the connection
     * @param type the request type
     * @param number the number of the request
     * @param stage the stage of the reply
     */
    private static void replyLater(Peer peer, ConnectionFrames connection, MessageType type, int number, CompletionStage<?> stage) {
        var waiting = connection.attachment(Waiting.class, Waiting::new);
        if (waiting.isFull()) {
            MessageRegistry.sendFailure(peer, number, "The server has too many requests of this client that wait");
            return;
        }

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
            MessageRegistry.handlerFailed(target.connection(), target.type().tineId(), "The server handler of " + target.type().id() + " failed for " + target.peer().name(), cause);
            MessageRegistry.sendFailure(target.peer(), target.number(), MessageRegistry.failureMessage(target.type().id(), cause));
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
            MessageRegistry.sendFailure(peer, number, "The handler of " + type.id() + " gave no reply");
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
            MessageRegistry.handlerFailed(connection, type.tineId(), "The reply of " + type.id() + " to " + peer.name() + " cannot be sent", e);
            MessageRegistry.sendFailure(peer, number, "The server could not send the reply to " + type.id());
            return;
        }

        peer.send(frames);
    }

    /**
     * Sends a failed reply.
     *
     * @param peer the client
     * @param number the number of the request
     * @param message why the request failed, cut to {@link #MAX_FAILURE_LENGTH} characters
     */
    private static void sendFailure(Peer peer, int number, String message) {
        var cut = message.length() > MAX_FAILURE_LENGTH ? message.substring(0, MAX_FAILURE_LENGTH) : message;
        peer.send(FrameWriter.write(FrameKind.REPLY, buffer -> {
            VarInt.write(buffer, number);
            buffer.writeByte(REPLY_FAILED);
            buffer.writeUtf(cut, MAX_FAILURE_LENGTH);
        }, peer.registryAccess(), PacketFlow.CLIENTBOUND));
    }

    /**
     * Gives the message of a failed reply. The message of a {@link TineRequestException} is the reason that the Tine
     * shows the player, so it goes as it is. Any other error can hold details of the server, such as a database host,
     * a file path or a token, so only the ID goes, and the error stays in the server log.
     *
     * @param id the message ID of the request
     * @param error the error of the handler
     * @return the message of the failed reply
     */
    private static String failureMessage(String id, Throwable error) {
        if (error instanceof TineRequestException reason && reason.getMessage() != null) {
            return reason.getMessage();
        }
        return "The handler of " + id + " failed";
    }

    /**
     * Logs a fault of the handler of a Tine at the warn level, through {@link TridentLogger#logFor}, if the
     * {@link HandlerFaults} of the connection allow it, and otherwise at the debug level without its stack. A
     * {@link TineRequestException} is the reason of the Tine, not a fault, so it is logged at the debug level.
     *
     * @param connection the frame state of the connection
     * @param tineId the ID of the Tine
     * @param message what failed
     * @param error the error of the handler
     */
    private static void handlerFailed(ConnectionFrames connection, String tineId, String message, Throwable error) {
        if (error instanceof TineRequestException) {
            AtlantisLogger.debug("{}: {}", message, error.getMessage());
            return;
        }

        var skipped = connection.handlerFaults().record(System.nanoTime() / 1_000_000);
        if (skipped < 0) {
            TridentLogger.debug("[{}] {}: {}", tineId, message, HandlerFaults.describe(error));
            return;
        }

        var line = switch (skipped) {
            case 0 -> message;
            case 1 -> message + ". 1 more fault of handlers on this connection since the last warn line was logged only at the debug level";
            default -> message + ". " + skipped + " more faults of handlers on this connection since the last warn line were logged only at the debug level";
        };
        TridentLogger.logFor(tineId, Severity.WARN, line, error);
    }

    /**
     * Checks the ID of a message that a peer sent.
     *
     * @param id the message ID
     * @param tineId the ID of the Tine of the message, the namespace of the message ID
     * @param kind the kind of the frame
     * @param peer the peer
     * @return {@code true} if the messages of the Tine are on for the peer and the Tine has a message with the ID,
     *     {@code false} if the messages of the Tine are off for the peer, but the handshake advertised the Tine to it,
     *     such as after a hello that came too late or an unload of the Tine
     * @throws BadFrameException if the handshake never advertised the Tine to the peer, or the Tine has no message
     *     with the ID
     */
    private static boolean isKnown(String id, String tineId, FrameKind kind, Peer peer) {
        if (!peer.isEnabled(tineId)) {
            if (peer.wasAdvertised(tineId)) {
                return false;
            }

            throw new BadFrameException(peer.name() + " sent the " + kind + " " + id + ", whose Tine is not on for the connection");
        }

        if (!TineSchemas.messageIds(tineId).contains(id)) {
            throw new BadFrameException(peer.name() + " sent the unknown " + kind + " " + id);
        }

        return true;
    }

    /**
     * @param id a message ID
     * @return the namespace of the ID, which is the ID of its Tine, or an empty string if the ID has none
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
            throw new IllegalArgumentException(type.type().getName() + " is a TineRequest: send it with request.");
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
     * Checks that the calling Tine owns a message type.
     *
     * @param type the message type
     * @throws IllegalArgumentException if no Tine or another Tine makes the call
     */
    private static void requireCallerOwns(MessageType type) {
        var caller = TineOwnership.callerTine();
        if (!type.tineId().equals(caller)) {
            var who = caller == null ? "No Tine" : "Tine " + caller;
            throw new IllegalArgumentException(who + " cannot handle " + type.type().getName() + ", which is a message of Tine " + type.tineId() + ".");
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
     * @param tineId the ID of the Tine that owns the record
     * @param id the message ID
     * @param codec the codec of the record
     * @param reply the codec of the reply of a request, or {@code null} for a message
     */
    public record MessageType(Class<?> type, String tineId, String id, RecordCodec<Object> codec, @Nullable RecordCodec<Object> reply) {

        /**
         * @return {@code true} if the type is a {@link TineRequest}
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
    private record ServerHandler(MessageType type, BiFunction<ServerPlayer, Object, ?> function) {
    }

    /**
     * The client handler of a message type.
     *
     * @param type the message type
     * @param function gets the message
     */
    private record ClientHandler(MessageType type, Consumer<Object> function) {
    }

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
         * @param tineId the ID of the Tine
         * @return {@code true} if the client of the player has the Tine with the schema hash of this server
         */
        @Override
        public boolean isEnabled(String tineId) {
            return Handshake.info(this.listener.player.getUUID()).hasTine(tineId);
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
         * @param tineId the ID of the Tine
         * @return {@code true} if a hello request of the connection advertised the Tine to the client
         */
        @Override
        public boolean wasAdvertised(String tineId) {
            return Handshake.advertised(Frames.frames(this.listener)).contains(tineId);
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
    private record Target(Peer peer, ConnectionFrames connection, Waiting waiting, MessageType type, int number) {
    }

    /**
     * A request that a server handler answers later. The stage of the handler keeps it until the stage completes, so it
     * gives up its {@link Target} when it is claimed: after the reply, the teardown of its Tine, its expiry or the close
     * of the connection, nothing that the stage keeps holds the player.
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
         * Sends a failed reply for each request of a Tine in each open connection.
         *
         * @param tineId the ID of the Tine
         */
        static void failTine(String tineId) {
            for (var waiting : List.copyOf(OPEN)) {
                for (var answer : List.copyOf(waiting.answers)) {
                    var target = answer.target();
                    if (target == null || !target.type().tineId().equals(tineId)) {
                        continue;
                    }

                    var claimed = answer.claim();
                    waiting.answers.remove(answer);
                    if (claimed != null) {
                        MessageRegistry.sendFailure(claimed.peer(), claimed.number(), "Tine " + tineId + " was unloaded");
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

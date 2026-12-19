package de.waterdu.atlantis.network;

import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerPlayer;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * The network of Atlantis between a server and its clients, over the optional channel {@code atlantis:main}. A Tine
 * sends {@link TineMessage} records between its server part and its client part, and a client part sends
 * {@link TineRequest} records that get a reply from the server.
 *
 * <h2>When messages go</h2>
 * The messages of a Tine go between the server and a client only when both have the Tine with the same message
 * records, the same schema hash, and the same {@link #PROTOCOL}. Otherwise a send returns {@code false} and sends
 * nothing: a vanilla client, a client without the Tine, or a server without Atlantis never sees a message. A client of
 * the other loader can get messages only after it told the server that it has the channel. Before that a send to it
 * returns {@code false}, and nothing is queued.
 *
 * <h2>Handlers</h2>
 * A Tine handles only its own message records. A server handler runs on the server thread, and a client handler on
 * the client main thread, each as its Tine. An exception of a handler is logged for its Tine, and the message is
 * dropped. A request handler returns the reply, or a {@link CompletionStage} of it. An exception of the handler fails
 * the request on the client with a message that names only the request, because the text of an exception can hold
 * details of the server. To give the player a reason, throw {@link TineRequestException}, or fail the stage with it:
 * its message goes to the client. The teardown of a Tine removes its handlers.
 *
 * <h2>Rate</h2>
 * A client sends at most 200 frames at once and 100 frames each second after that. A message or request that fits in
 * one frame is one frame, and a large one is one frame for each 32 KiB. A send above the limit returns {@code false},
 * or fails the request, and the server drops frames that come above it.
 *
 * <h2>Requests</h2>
 * A request waits up to 30 seconds for its reply. It fails with {@link TineRequestException} when the handler fails,
 * when it times out, when the connection closes, or when its Tine is torn down on either side.
 */
public final class Network {

    /**
     * The version of the Atlantis protocol on the channel. The server and the client send it in their hellos. If the
     * two versions are not equal, no Tine messages go between them.
     */
    public static final int PROTOCOL = 1;

    /**
     * Prevents instantiation.
     */
    private Network() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Sends a message to the client of a player. Call it on the server.
     *
     * @param player the player
     * @param message the message, which is not a {@link TineRequest}
     * @return {@code true} if the message was sent, {@code false} if the client does not have the channel or the
     *     messages of the Tine are off for it
     * @throws IllegalArgumentException if the message is not a record of a loaded Tine, is a request, or is larger
     *     than 8 MiB
     */
    public static boolean toClient(ServerPlayer player, TineMessage message) {
        return MessageRegistry.toClient(player, message);
    }

    /**
     * Sends a message to the client of each player for whom the messages of its Tine are on. Call it on the server
     * thread.
     *
     * @param message the message, which is not a {@link TineRequest}
     * @return the number of players that the message went to
     * @throws IllegalArgumentException if the message is not a record of a loaded Tine, is a request, or is larger
     *     than 8 MiB
     */
    public static int toClients(TineMessage message) {
        return MessageRegistry.toClients(message);
    }

    /**
     * Sends a message from this client to its server. Call it on a client.
     *
     * @param message the message, which is not a {@link TineRequest}
     * @return {@code true} if the message was sent, {@code false} if this client is not in the game, the server does
     *     not have the channel or the Tine with the same messages, this client sent more than 100 frames each second
     *     (see the class Javadoc), and always on a dedicated server
     * @throws IllegalArgumentException if the message is not a record of a loaded Tine, is a request, or is larger
     *     than 1 MiB
     */
    public static boolean toServer(TineMessage message) {
        return MessageRegistry.toServer(message);
    }

    /**
     * Sets the server handler of a message type of the calling Tine. A second handler for the type replaces the first,
     * and the replacement is logged.
     *
     * @param type the message record class
     * @param handler gets the player who sent the message and the message, on the server thread
     * @param <T> the message type
     * @throws IllegalArgumentException if the type is not a message record of the calling Tine, or is a request
     */
    @SuppressWarnings("unchecked")
    public static <T extends TineMessage> void onServer(Class<T> type, BiConsumer<ServerPlayer, T> handler) {
        MessageRegistry.onServer(type, (player, message) -> {
            handler.accept(player, (T) message);
            return null;
        }, false);
    }

    /**
     * Sets the client handler of a message type of the calling Tine. A second handler for the type replaces the first,
     * and the replacement is logged.
     *
     * @param type the message record class
     * @param handler gets the message, on the client main thread
     * @param <T> the message type
     * @throws IllegalArgumentException if the type is not a message record of the calling Tine, or is a request
     */
    @SuppressWarnings("unchecked")
    public static <T extends TineMessage> void onClient(Class<T> type, Consumer<T> handler) {
        MessageRegistry.onClient(type, message -> handler.accept((T) message));
    }

    /**
     * Sets the server handler of a request type of the calling Tine. A second handler for the type replaces the first,
     * and the replacement is logged.
     *
     * @param type the request record class
     * @param handler gets the player who sent the request and the request, on the server thread, and returns the
     *     reply, of type {@code R}, or a {@link CompletionStage} of it. A {@code null} reply fails the request. A
     *     {@link TineRequestException} of the handler or the stage fails the request with its message; any other
     *     exception fails it with a message that names only the request, and is logged on the server: with its stack
     *     at the warn level at most once a minute for each connection, and otherwise at the debug level.
     * @param <R> the type of the reply
     * @param <T> the request type
     * @throws IllegalArgumentException if the type is not a request record of the calling Tine, or does not give a
     *     supported reply type
     */
    @SuppressWarnings("unchecked")
    public static <R, T extends TineRequest<R>> void onRequest(Class<T> type, BiFunction<ServerPlayer, T, ?> handler) {
        MessageRegistry.onServer(type, (player, request) -> handler.apply(player, (T) request), true);
    }

    /**
     * Sends a request from this client to its server. Call it on a client.
     *
     * @param request the request
     * @param <R> the type of the reply
     * @return the future of the reply, which completes on the client main thread. It fails with
     *     {@link TineRequestException} at once if this client is not in the game, the server does not have the Tine
     *     with the same messages, this client sent more than 100 frames each second (see the class Javadoc), or on a
     *     dedicated server.
     * @throws IllegalArgumentException if the request is not a record of a loaded Tine, or is larger than 1 MiB
     */
    @SuppressWarnings("unchecked")
    public static <R> CompletableFuture<R> request(TineRequest<R> request) {
        return (CompletableFuture<R>) (CompletableFuture<?>) MessageRegistry.request(request);
    }
}

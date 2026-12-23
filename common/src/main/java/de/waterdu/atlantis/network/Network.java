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
 * The network of Atlantis between a server and its clients, over the optional channel {@code atlantis:main}. An addon
 * sends {@link AddonMessage} records between its server part and its client part, and a client part sends
 * {@link AddonRequest} records that get a reply from the server.
 *
 * <h2>When messages go</h2>
 * The messages of an addon go between the server and a client only when both have the addon with the same message
 * records, the same schema hash, and the same {@link #PROTOCOL}. Otherwise a send returns {@code false} and sends
 * nothing: a vanilla client, a client without the addon, or a server without Atlantis never sees a message. A client of
 * the other loader can get messages only after it told the server that it has the channel. Before that a send to it
 * returns {@code false}, and nothing is queued.
 *
 * <h2>Handlers</h2>
 * An addon handles only its own message records. A server handler runs on the server thread, and a client handler on
 * the client main thread, each as its addon. An exception of a handler is logged for its addon, and the message is
 * dropped. A request handler returns the reply ({@link #onRequest(Class, BiFunction)}) or a {@link CompletionStage} of
 * it ({@link #onRequestAsync(Class, BiFunction)}). An exception of the handler fails the request on the client with a
 * message that names only the request, because the text of an exception can hold details of the server. To give the
 * player a reason, throw {@link AddonRequestException}, or fail the stage with it: its message goes to the client. The
 * teardown of an addon removes its handlers.
 *
 * <h2>Rate</h2>
 * The messages and requests of all addons of a client share two limits, because the server reads them on its thread:
 * <ul>
 *     <li>Bytes: at most 1.25 MiB at once, and 256 KiB each second after that. So one message of the largest size, 1 MiB,
 *     can go at any time when the client sent little in the last seconds, also right after the join, and the next one
 *     about 4 seconds later.</li>
 *     <li>Frames: at most 200 at once, and 100 each second after that. A message or request that fits in one frame is one
 *     frame, and a large one is one frame for each 32 KiB.</li>
 * </ul>
 * A send above a limit sends nothing and returns {@code false}, or fails the request: send it again later. The limits
 * go on when the client leaves and joins again. {@code true} means that the message was sent, not that the server
 * handled it: the server drops frames that come above its own, higher limits, without a sign to the client, and
 * disconnects a client that stays above them. A client of this version stays below them by itself. The messages of the
 * server to a client have no rate.
 *
 * <h2>Requests</h2>
 * A request waits up to 30 seconds for its reply. It fails with {@link AddonRequestException} when the handler fails,
 * when it times out, when the connection closes, when the server reconfigures the player, such as before the player
 * enters a level with a runtime dimension type, or when its addon is torn down on either side.
 * {@link AddonRequestException#reason()} tells if the handler ran. After a timeout, a closed connection or a
 * reconfiguration, the client cannot know it. So a request that must not run two times, such as a purchase, carries an
 * ID that the server remembers, or the client reads the result from a synced value before it sends the request again.
 */
public final class Network {

    /**
     * The version of the Atlantis protocol on the channel. The server and the client send it in their hellos. If the
     * two versions are not equal, no addon messages go between them.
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
     * @param message the message, which is not an {@link AddonRequest}
     * @return {@code true} if the message was sent, {@code false} if the client does not have the channel, the
     *     messages of the addon are off for it, or the player is an old object of a player who was reconfigured since
     * @throws IllegalArgumentException if the message is not a record of a loaded addon, is a request, or is larger
     *     than 8 MiB
     */
    public static boolean toClient(ServerPlayer player, AddonMessage message) {
        return MessageRegistry.toClient(player, message);
    }

    /**
     * Sends a message to the client of each player for whom the messages of its addon are on. Call it on the server
     * thread.
     *
     * @param message the message, which is not an {@link AddonRequest}
     * @return the number of players that the message went to
     * @throws IllegalArgumentException if the message is not a record of a loaded addon, is a request, or is larger
     *     than 8 MiB
     */
    public static int toClients(AddonMessage message) {
        return MessageRegistry.toClients(message);
    }

    /**
     * Sends a message from this client to its server. Call it on a client.
     *
     * @param message the message, which is not an {@link AddonRequest}
     * @return {@code true} if the message was sent, which does not say that the server handled it, {@code false} if
     *     this client is not in the game, the server does not have the channel or the addon with the same messages, the
     *     message would go above the rate of the client (see the class Javadoc), and always on a dedicated server.
     *     {@link #serverHasAddon(String)} tells if a later try can work.
     * @throws IllegalArgumentException if the message is not a record of a loaded addon, is a request, or is larger
     *     than 1 MiB
     */
    public static boolean toServer(AddonMessage message) {
        return MessageRegistry.toServer(message);
    }

    /**
     * Checks if the server of this client has an addon with the same messages, so that its messages can go. After
     * {@link #toServer(AddonMessage)} returned {@code false} or a request failed with
     * {@link AddonRequestException.Reason#NOT_HANDLED}, it tells if a later try can work: {@code true} means that the
     * client is above its rate or the channel is not ready yet, and {@code false} means that no message of the addon goes
     * until the client joins again, or until the server loads the addon again after an unload. The server tells its
     * clients about both at the end of the tick. Call it on a client.
     *
     * @param addonId the ID of the addon
     * @return {@code true} if this client is in the game with an open connection and the server has the addon with the same
     *     messages, and always {@code false} on a dedicated server
     */
    public static boolean serverHasAddon(String addonId) {
        return MessageRegistry.serverHasAddon(addonId);
    }

    /**
     * Sets the server handler of a message type of the calling addon. A second handler for the type replaces the first,
     * and the replacement is logged.
     *
     * @param type the message record class
     * @param handler gets the player who sent the message and the message, on the server thread
     * @param <T> the message type
     * @throws IllegalArgumentException if the type is not a message record of the calling addon, or is a request
     */
    @SuppressWarnings("unchecked")
    public static <T extends AddonMessage> void onServer(Class<T> type, BiConsumer<ServerPlayer, T> handler) {
        MessageRegistry.onServer(type, (player, message) -> {
            handler.accept(player, (T) message);
            return null;
        }, false);
    }

    /**
     * Sets the client handler of a message type of the calling addon. A second handler for the type replaces the first,
     * and the replacement is logged.
     *
     * @param type the message record class
     * @param handler gets the message, on the client main thread
     * @param <T> the message type
     * @throws IllegalArgumentException if the type is not a message record of the calling addon, or is a request
     */
    @SuppressWarnings("unchecked")
    public static <T extends AddonMessage> void onClient(Class<T> type, Consumer<T> handler) {
        MessageRegistry.onClient(type, message -> handler.accept((T) message));
    }

    /**
     * Sets the server handler of a request type of the calling addon, which gives the reply at once. A second handler
     * for the type replaces the first, and the replacement is logged. A handler that waits for something, such as a
     * database, uses {@link #onRequestAsync(Class, BiFunction)}.
     *
     * @param type the request record class
     * @param handler gets the player who sent the request and the request, on the server thread, and returns the
     *     reply. A {@code null} reply fails the request. An {@link AddonRequestException} of the handler fails the
     *     request with its message; any other exception fails it with a message that names only the request, and is
     *     logged on the server: with its stack at the warn level at most once a minute for each connection, and
     *     otherwise at the debug level.
     * @param <R> the type of the reply
     * @param <T> the request type
     * @throws IllegalArgumentException if the type is not a request record of the calling addon, or does not give a
     *     supported reply type
     */
    @SuppressWarnings("unchecked")
    public static <R, T extends AddonRequest<R>> void onRequest(Class<T> type, BiFunction<ServerPlayer, T, ? extends R> handler) {
        MessageRegistry.onServer(type, (player, request) -> handler.apply(player, (T) request), true);
    }

    /**
     * Sets the server handler of a request type of the calling addon, which gives the reply later. It replaces a handler
     * of {@link #onRequest(Class, BiFunction)} for the type, and the other way around.
     *
     * @param type the request record class
     * @param handler gets the player who sent the request and the request, on the server thread, and returns the stage
     *     of the reply. The reply goes when the stage completes, on any thread. A {@code null} stage or reply fails the
     *     request. An exception of the handler or the stage fails it as in {@link #onRequest(Class, BiFunction)}.
     * @param <R> the type of the reply
     * @param <T> the request type
     * @throws IllegalArgumentException if the type is not a request record of the calling addon, or does not give a
     *     supported reply type
     */
    @SuppressWarnings("unchecked")
    public static <R, T extends AddonRequest<R>> void onRequestAsync(Class<T> type, BiFunction<ServerPlayer, T, ? extends CompletionStage<? extends R>> handler) {
        MessageRegistry.onServer(type, (player, request) -> handler.apply(player, (T) request), true);
    }

    /**
     * Sends a request from this client to its server. Call it on a client.
     *
     * @param request the request
     * @param <R> the type of the reply
     * @return the future of the reply. It completes on the client main thread, or on the calling thread if the request
     *     cannot be sent. It fails with {@link AddonRequestException} at once if this client is not in the game, the
     *     server does not have the addon with the same messages, the request would go above the rate of the client
     *     (see the class Javadoc), or on a dedicated server.
     * @throws IllegalArgumentException if the request is not a record of a loaded addon, or is larger than 1 MiB
     */
    @SuppressWarnings("unchecked")
    public static <R> CompletableFuture<R> request(AddonRequest<R> request) {
        return (CompletableFuture<R>) (CompletableFuture<?>) MessageRegistry.request(request);
    }
}

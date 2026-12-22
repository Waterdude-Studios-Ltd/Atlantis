package de.waterdu.atlantis.network;

import java.io.Serial;

/**
 * Tells why an {@link AddonRequest} got no reply. {@link #reason()} tells the client if the handler on the server ran,
 * and so if the client can send the request again.
 * <p>
 * A request handler on the server throws it, or fails its stage with it, to give the player a reason: its message and
 * its {@link Reason} go to the client as they are, so the message must hold nothing that the player may not see. Any
 * other exception of a handler goes to the client only as "The handler of {@code <id>} failed", with
 * {@link Reason#UNKNOWN}, and stays in the server log: with its stack at the warn level at most once a minute for each
 * connection, and otherwise in one line at the debug level. The stack trace never goes to the client.
 */
public final class AddonRequestException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Reason reason;

    /**
     * Creates the exception of a handler that refuses a request, with {@link Reason#REFUSED}. A handler throws it only
     * before it changed anything.
     *
     * @param message why the handler refuses the request
     */
    public AddonRequestException(String message) {
        this(message, Reason.REFUSED);
    }

    /**
     * Creates the exception. A handler uses this for a reason other than {@link Reason#REFUSED}: {@link Reason#UNKNOWN}
     * when it already changed something, or when a service that it called did not answer, and
     * {@link Reason#NOT_HANDLED} when it changed nothing and the same request can work later.
     *
     * @param message why the request got no reply
     * @param reason what the failure tells about the request
     */
    public AddonRequestException(String message, Reason reason) {
        super(message);
        this.reason = reason;
    }

    /**
     * @return what the failure tells about the request
     */
    public Reason reason() {
        return this.reason;
    }

    /**
     * What a failure tells about the request.
     */
    public enum Reason {

        /**
         * The handler refused the request and gave the message for the player, such as "You have no points yet." The
         * same request gets the same answer until something changes. A handler gives this only if it changed nothing.
         */
        REFUSED,

        /**
         * Nothing happened on the server, so the request can go again. This client could not send it (above the rate, no
         * channel, not in the game), or the server has no handler for it or the messages of its addon off.
         * {@link Network#serverHasAddon(String)} tells if it can work later. A handler can give this too, such as while it
         * is busy, but only if it changed nothing.
         */
        NOT_HANDLED,

        /**
         * The handler possibly ran and did its work, but the client got no result: the request timed out, the
         * connection closed, the server reconfigured the player, the addon was unloaded, or the handler failed. A
         * handler gives this for each failure after it changed something. Do not send a request again that must not run
         * two times, such as a purchase, unless the server can recognize it.
         */
        UNKNOWN
    }
}

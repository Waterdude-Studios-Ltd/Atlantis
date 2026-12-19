package de.waterdu.atlantis.network;

import java.io.Serial;

/**
 * Tells why an {@link AddonRequest} got no reply: the handler on the server failed, the request timed out, the
 * connection closed, or the addon was unloaded.
 * <p>
 * A request handler on the server throws it, or fails its stage with it, to give the player a reason: its message
 * goes to the client as it is, so it must hold nothing that the player may not see. Any other exception of a handler
 * goes to the client only as "The handler of {@code <id>} failed", and stays in the server log: with its stack at the
 * warn level at most once a minute for each connection, and otherwise in one line at the debug level. The stack trace
 * never goes to the client.
 */
public final class AddonRequestException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message why the request got no reply
     */
    public AddonRequestException(String message) {
        super(message);
    }
}

package de.waterdu.atlantis.network;

import java.io.Serial;

/**
 * Tells why a {@link TineRequest} got no reply: the handler on the server failed, the request timed out, the
 * connection closed, or the Tine was unloaded. The server sends only the message of a failure, never its stack trace.
 */
public final class TineRequestException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message why the request got no reply
     */
    public TineRequestException(String message) {
        super(message);
    }
}

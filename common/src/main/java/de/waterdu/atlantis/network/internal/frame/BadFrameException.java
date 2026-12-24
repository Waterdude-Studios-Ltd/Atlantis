package de.waterdu.atlantis.network.internal.frame;

/**
 * Tells that an {@link AtlantisFrame} from the peer is not valid: an unknown kind, a malformed part header, parts
 * that pass a cap or do not agree, a frame that is too large, or a body with bytes that a decode did not read. The
 * receiver drops the frame and counts it with {@link BadFrames}.
 */
public final class BadFrameException extends RuntimeException {

    /**
     * Creates the exception.
     *
     * @param message what is wrong with the frame
     */
    public BadFrameException(String message) {
        super(message);
    }

    /**
     * Creates the exception.
     *
     * @param message what is wrong with the frame
     * @param cause the error that found the problem
     */
    public BadFrameException(String message, Throwable cause) {
        super(message, cause);
    }
}

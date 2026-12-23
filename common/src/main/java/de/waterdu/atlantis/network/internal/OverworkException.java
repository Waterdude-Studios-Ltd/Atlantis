package de.waterdu.atlantis.network.internal;

import io.netty.handler.codec.DecoderException;

/**
 * Stops the decode of a serverbound message that takes too long or could do so, or refuses it before it starts, because
 * the server already spent the time of its player ({@link WorkRate}). The message is dropped. It is not a bad frame,
 * because an honest client cannot know how fast the server is. The message of the exception goes to the client.
 */
final class OverworkException extends DecoderException {

    private final String advice;

    /**
     * Creates the exception.
     *
     * @param message the detail message
     * @param advice what helps the owner of the server or the author of the addon, for the log
     */
    OverworkException(String message, String advice) {
        super(message);
        this.advice = advice;
    }

    /**
     * @return what helps the owner of the server or the author of the addon, for the log
     */
    String advice() {
        return this.advice;
    }
}

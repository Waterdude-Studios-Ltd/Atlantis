package de.waterdu.atlantis.network.internal.decode;

import io.netty.handler.codec.DecoderException;

/**
 * Stops the decode of a serverbound message or packet that takes too long or could do so, or refuses it before it starts,
 * because the server already spent the time of its player ({@link WorkRate}). A message is dropped. It is not a bad frame,
 * because an honest client cannot know how fast the server is. The message of the exception goes to the client. For the
 * packets of vanilla, see {@link ItemPackets}.
 */
public final class OverworkException extends DecoderException {

    private final String advice;

    private final boolean beforeStart;

    /**
     * Creates the exception.
     *
     * @param message the detail message
     * @param advice what helps the owner of the server or the author of the addon, for the log
     * @param beforeStart {@code true} if the decode did not start
     */
    OverworkException(String message, String advice, boolean beforeStart) {
        super(message);
        this.advice = advice;
        this.beforeStart = beforeStart;
    }

    /**
     * @return {@code true} if the decode did not start, because of what the player sent before. {@code false} if the
     *     content itself is above a limit.
     */
    boolean isBeforeStart() {
        return this.beforeStart;
    }

    /**
     * @return what helps the owner of the server or the author of the addon, for the log
     */
    public String advice() {
        return this.advice;
    }
}

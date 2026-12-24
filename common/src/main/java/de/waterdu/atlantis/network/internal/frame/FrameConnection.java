package de.waterdu.atlantis.network.internal.frame;

import org.jspecify.annotations.Nullable;

/**
 * Gives the {@link ConnectionFrames} of a {@code Connection}. {@code MixinConnection} adds it to each connection, on
 * the server and on the client. Cast a connection to this interface to use it.
 */
public interface FrameConnection {

    /**
     * Gives the frame state of the connection, and makes it first if there is none.
     *
     * @return the state, or {@code null} after the connection handled its disconnection
     */
    @Nullable ConnectionFrames atlantis$frames();

    /**
     * Gives the frame state of the connection, if it has one. It never makes a state.
     *
     * @return the state, or {@code null} if the connection has none or handled its disconnection
     */
    @Nullable ConnectionFrames atlantis$existingFrames();
}

package de.waterdu.atlantis.network;

import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.network.Connection;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Makes connections that hold a frame state, as the connection mixin does in the game. Unit tests run without mixins.
 */
public final class TestConnections {

    /**
     * Prevents instantiation.
     */
    private TestConnections() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * @param frames the frame state of the connection
     * @return a mock connection that is a {@link FrameConnection} with the frame state
     */
    public static Connection of(ConnectionFrames frames) {
        var connection = mock(Connection.class, withSettings().extraInterfaces(FrameConnection.class));
        when(((FrameConnection) connection).atlantis$frames()).thenReturn(frames);
        when(((FrameConnection) connection).atlantis$existingFrames()).thenReturn(frames);
        return connection;
    }
}

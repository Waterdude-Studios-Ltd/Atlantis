package de.waterdu.atlantis.network;

import de.waterdu.atlantis.util.java.ExceptionUtils;

/**
 * The network of Atlantis between a server and its clients, over the optional channel {@code atlantis:main}.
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
}

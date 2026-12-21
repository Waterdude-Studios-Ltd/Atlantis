package de.waterdu.tridentclient.client;

import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;

/**
 * A client class of the client part fixture addon, listed in its {@code META-INF/atlantis/client-classes.txt}. A
 * dedicated server must not scan, define, own or bootstrap it, so its entrypoint must never run there.
 */
@Bootstrapped
public final class ClientThing {

    /**
     * The system property that the entrypoint sets.
     */
    public static final String BOOTSTRAPPED = "atlantis.test.client_part_bootstrapped";

    /**
     * Prevents instantiation.
     */
    private ClientThing() {}

    /**
     * Sets {@value #BOOTSTRAPPED}.
     */
    @Entrypoint
    static void enter() {
        System.setProperty(BOOTSTRAPPED, "true");
    }

    /**
     * A nested client class.
     */
    public static final class Part {

        /**
         * Prevents instantiation.
         */
        private Part() {}
    }
}

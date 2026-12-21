package de.waterdu.tridentclient.client;

import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;

/**
 * A client class of the client part fixture addon, listed in its {@code META-INF/atlantis/client-classes.txt}. A
 * dedicated server must not scan, define, own or bootstrap it, so its entrypoint and its client entry point must never
 * run there.
 */
@Bootstrapped
public final class ClientThing {

    /**
     * The system property that the entrypoint sets.
     */
    public static final String BOOTSTRAPPED = "atlantis.test.client_part_bootstrapped";

    /**
     * The system property that the client entry point sets.
     */
    public static final String CLIENT = "atlantis.test.client_part_client";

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
     * Sets {@value #CLIENT}.
     */
    @Addon.Client
    static void client() {
        System.setProperty(CLIENT, "true");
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

package de.waterdu.tridentclient;

import de.waterdu.atlantis.trident.Addon;

/**
 * The main class of the client part fixture addon. Its setup method marks that the part of the addon that a dedicated
 * server has runs.
 */
@Addon
public final class ClientAddon {

    /**
     * The system property that the setup method sets.
     */
    public static final String SETUP = "atlantis.test.client_part_setup";

    /**
     * Prevents instantiation.
     */
    private ClientAddon() {}

    /**
     * Sets {@value #SETUP}.
     */
    @Addon.Setup
    static void setup() {
        System.setProperty(SETUP, "true");
    }
}

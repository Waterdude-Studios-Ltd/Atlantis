package de.waterdu.tridentfixture;

import de.waterdu.atlantis.client.ClientMods;

/**
 * A shared class that names the client API of Atlantis, so Trident must refuse each generation that has it.
 */
public final class TridentFixtureHud {

    /**
     * Prevents instantiation.
     */
    private TridentFixtureHud() {}

    /**
     * Uses the client API.
     */
    public static void listen() {
        ClientMods.client();
    }
}

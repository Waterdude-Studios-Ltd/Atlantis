package de.waterdu.tridentearly.client;

/**
 * A client class of the early fixture addon, which the GameTest runs load as the dev addon from folders. Its
 * {@code META-INF/atlantis/client-classes.txt} lists it, so a dedicated server must not find it in the folder.
 */
public final class EarlyClientThing {

    /**
     * Prevents instantiation.
     */
    private EarlyClientThing() {}
}

package de.waterdu.atlantis.client;

/**
 * The {@link ClientDelegate} of Fabric. {@link AtlantisFabricClient} installs it. The behavior is in the default
 * methods of {@link ClientDelegate}; this class only connects what Fabric needs.
 */
public final class FabricClientDelegate implements ClientDelegate {

    /**
     * Creates the delegate.
     */
    public FabricClientDelegate() {
        super();
    }
}

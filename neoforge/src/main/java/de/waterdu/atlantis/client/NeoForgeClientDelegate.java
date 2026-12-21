package de.waterdu.atlantis.client;

/**
 * The {@link ClientDelegate} of NeoForge. {@link AtlantisNeoForgeClient} installs it. The behavior is in the default
 * methods of {@link ClientDelegate}; this class only connects what NeoForge needs.
 */
public final class NeoForgeClientDelegate implements ClientDelegate {

    /**
     * Creates the delegate.
     */
    public NeoForgeClientDelegate() {
        super();
    }
}

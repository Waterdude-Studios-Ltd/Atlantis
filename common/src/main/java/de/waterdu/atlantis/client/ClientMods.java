package de.waterdu.atlantis.client;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

/**
 * Gives the client delegate, which holds the parts of the mod loader that are only on a client. It is in the client
 * package, so a dedicated server never loads it.
 */
public final class ClientMods {

    private static final String NO_CLIENT = "ClientMods.client() is only available on a client after Atlantis' client setup.";
    private static volatile @Nullable ClientDelegate client;

    private ClientMods() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the client delegate. Use it only in client code, such as the {@link Addon.Client} method of an addon and
     * the code that it calls. It is not available during {@link Addon.Setup}, because on both loaders the client setup
     * of Atlantis runs after the setup methods of the addons.
     *
     * @return the client delegate
     * @throws IllegalStateException on a dedicated server, and on a client before the client entry point of Atlantis
     *     ran
     */
    public static ClientDelegate client() {
        var delegate = client;
        if (delegate == null) {
            throw new IllegalStateException(NO_CLIENT);
        }
        return delegate;
    }

    /**
     * Installs the client delegate. Only {@link AtlantisClient#start(ClientDelegate)} calls it, once on a client.
     *
     * @param delegate the client delegate of the loader
     * @throws IllegalStateException if a client delegate is installed already
     */
    static synchronized void install(ClientDelegate delegate) {
        if (client != null) {
            throw new IllegalStateException("Atlantis' client setup already ran.");
        }
        client = delegate;
    }

    /**
     * Removes the client delegate.
     */
    @VisibleForTesting
    static synchronized void resetForTesting() {
        client = null;
    }
}

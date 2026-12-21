package de.waterdu.atlantis.client;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;

/**
 * Gives client code the parts of the mod loader that are only on a client. Get it with {@link Mods#client()}. The
 * client entry point of each loader installs its implementation with {@link AtlantisClient#start(ClientDelegate)}. The
 * behavior is in the default methods; an implementation only connects what its loader needs.
 * <p>
 * A dedicated server loads this interface, because the bootstrap reads the methods of {@link Mods}, whose signatures
 * name it, but it never links or initializes it. Thus it must have no client-only supertype. Client-only types in its
 * method signatures and bodies are fine, because the server never links it.
 */
public interface ClientDelegate {

    /**
     * Gets the event for the key, to listen to it or to emit it. The events have the same behavior, ownership and
     * teardown as the events of {@link de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate#event(Key)}.
     *
     * @param key the key of the event
     * @param <P> the type of the payload of the event
     * @return the event
     */
    default <P extends EventPayload> UEvent<P> event(Key<UEvent<P>> key) {
        return ListenerEvent.of(key);
    }
}

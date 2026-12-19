package de.waterdu.atlantis.network;

/**
 * Marks a message that gets a reply. The reply has a type that an {@link AddonMessage} component can have.
 *
 * @param <R> the type of the reply
 */
public interface AddonRequest<R> extends AddonMessage {
}

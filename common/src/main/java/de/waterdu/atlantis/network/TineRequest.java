package de.waterdu.atlantis.network;

/**
 * Marks a message that gets a reply. The reply has a type that a {@link TineMessage} component can have.
 *
 * @param <R> the type of the reply
 */
public interface TineRequest<R> extends TineMessage {
}

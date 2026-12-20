package de.waterdu.joincheck.network;

import de.waterdu.atlantis.network.AddonMessage;

/**
 * The answer of the client to {@link JoinPing}, from the client to the server.
 *
 * @param nonce the number of the ping
 */
public record JoinPong(long nonce) implements AddonMessage {
}

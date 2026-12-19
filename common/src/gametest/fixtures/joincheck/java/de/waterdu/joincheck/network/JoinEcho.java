package de.waterdu.joincheck.network;

import de.waterdu.atlantis.network.AddonRequest;

/**
 * The request of a join check, from the client to the server. The server replies with the nonce plus 1.
 *
 * @param nonce the number of the ping
 */
public record JoinEcho(long nonce) implements AddonRequest<Long> {
}

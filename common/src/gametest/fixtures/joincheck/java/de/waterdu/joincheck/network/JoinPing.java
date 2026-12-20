package de.waterdu.joincheck.network;

import de.waterdu.atlantis.network.AddonMessage;

/**
 * The first message of a join check, from the server to the client.
 *
 * @param nonce the number that the client sends back in its pong and its echo request
 */
public record JoinPing(long nonce) implements AddonMessage {
}

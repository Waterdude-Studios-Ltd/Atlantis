package de.waterdu.joincheck.network;

import de.waterdu.atlantis.network.AddonMessage;

/**
 * The last message of a join check, from the server to the client: the server passed all its steps.
 */
public record JoinDone() implements AddonMessage {
}

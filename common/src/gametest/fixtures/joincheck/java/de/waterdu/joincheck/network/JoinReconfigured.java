package de.waterdu.joincheck.network;

import de.waterdu.atlantis.network.AddonMessage;

/**
 * The message of a reconfigure cell, from the server to the client, after the reconfiguration and before the server
 * sets the synced value to 9. The client then reads the value that it kept through the reconfiguration.
 */
public record JoinReconfigured() implements AddonMessage {
}

package de.waterdu.joincheck.network;

import de.waterdu.atlantis.network.AddonMessage;

/**
 * The message of a reconfigure cell, from the server to the client, after the reconfiguration and the first tick after
 * it, whose end sends the synced values again, and before the server sets the synced value to 9. The client then reads
 * the value that came again.
 */
public record JoinReconfigured() implements AddonMessage {}

package de.waterdu.robot.network;

import de.waterdu.atlantis.network.AddonRequest;

/**
 * Asks the server for a reply after some ticks. Packets keep their order, so when the reply arrives, the server handled all
 * that the client did before, and the client has every answer to it. A click on a page that still runs holds the reply.
 *
 * @param millis the shortest time until the reply, for a rule of the game that counts time. {@code 0} waits only for the
 *     ticks.
 */
public record Settle(long millis) implements AddonRequest<Boolean> {}

package de.waterdu.tridentearly.network;

import de.waterdu.atlantis.network.TineMessage;

/**
 * A message of the early fixture Tine, so that the network GameTests have a message record of a loaded Tine.
 *
 * @param number a number
 * @param text a text
 */
public record EarlyPing(int number, String text) implements TineMessage {
}

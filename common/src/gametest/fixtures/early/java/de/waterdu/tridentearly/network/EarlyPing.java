package de.waterdu.tridentearly.network;

import de.waterdu.atlantis.network.AddonMessage;

/**
 * A message of the early fixture addon, so that the network GameTests have a message record of a loaded addon.
 *
 * @param number a number
 * @param text a text
 */
public record EarlyPing(int number, String text) implements AddonMessage {
}

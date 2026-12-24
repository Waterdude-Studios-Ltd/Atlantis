package de.waterdu.atlantis.network;

import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.handshake.Handshake;

import java.util.Map;
import java.util.Objects;

/**
 * What the client of a player told the server in its hello, when the player joined: its Atlantis version, its
 * protocol version and its addons. Get it with {@code player.client()}. A client without Atlantis, such as a vanilla
 * client, gives {@link #NONE}.
 * <p>
 * The info is what the client claims, and the server cannot check it: a modified client can send any info. Use it to
 * decide what to send to the client, not for security decisions, such as what the player may do.
 *
 * @param atlantisVersion the Atlantis version of the client, or an empty string if the client has no Atlantis
 * @param protocol the protocol version of the client, or {@code 0} if the client has no Atlantis
 * @param addons the addons of the client that have messages, by their ID
 */
public record ClientInfo(String atlantisVersion, int protocol, Map<String, AddonInfo> addons) {

    /**
     * The info of a client without Atlantis, or of a client that did not answer the hello in time.
     */
    public static final ClientInfo NONE = new ClientInfo("", 0, Map.of());

    /**
     * Creates the info with an immutable copy of the addons.
     *
     * @param atlantisVersion the Atlantis version of the client, or an empty string if the client has no Atlantis
     * @param protocol the protocol version of the client, or {@code 0} if the client has no Atlantis
     * @param addons the addons of the client that have messages, by their ID
     */
    public ClientInfo {
        Objects.requireNonNull(atlantisVersion, "atlantisVersion");
        addons = Map.copyOf(addons);
    }

    /**
     * Checks if the client has Atlantis and answered the hello.
     *
     * @return {@code true} if the client has Atlantis
     */
    public boolean hasAtlantis() {
        return this.protocol > 0;
    }

    /**
     * Checks if the messages of an addon can go between the server and this client: the client has the addon, the
     * schema hash of its messages is the hash on this server, the addon is set up on this server, and the client has the
     * protocol version of this server.
     * For an addon that the server loaded after the player joined, the sends still return {@code false} until the
     * player joins again, because the client turns on only the addons that the server had at the join.
     *
     * @param id the ID of the addon
     * @return {@code true} if the client has the addon with the same messages as the server
     */
    public boolean hasAddon(String id) {
        if (this.protocol != Network.PROTOCOL || Handshake.isOff(id)) {
            return false;
        }

        var addon = this.addons.get(id);
        var hash = AddonSchemas.current().get(id);
        return addon != null && hash != null && addon.schemaHash() == hash;
    }

    /**
     * An addon of a client.
     *
     * @param version the version of the addon on the client
     * @param schemaHash the schema hash of the messages of the addon on the client
     */
    public record AddonInfo(String version, long schemaHash) {

        /**
         * Creates the info of an addon.
         *
         * @param version the version of the addon on the client
         * @param schemaHash the schema hash of the messages of the addon on the client
         */
        public AddonInfo {
            Objects.requireNonNull(version, "version");
        }
    }
}

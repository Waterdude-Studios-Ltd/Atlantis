package de.waterdu.atlantis.network;

import de.waterdu.atlantis.network.internal.TineSchemas;

import java.util.Map;
import java.util.Objects;

/**
 * What the client of a player told the server in its hello, when the player joined: its Atlantis version, its
 * protocol version and its Tines. Get it with {@code player.client()}. A client without Atlantis, such as a vanilla
 * client, gives {@link #NONE}.
 *
 * @param atlantisVersion the Atlantis version of the client, or an empty string if the client has no Atlantis
 * @param protocol the protocol version of the client, or {@code 0} if the client has no Atlantis
 * @param tines the Tines of the client that have messages, by their ID
 */
public record ClientInfo(String atlantisVersion, int protocol, Map<String, TineInfo> tines) {

    /**
     * The info of a client without Atlantis, or of a client that did not answer the hello in time.
     */
    public static final ClientInfo NONE = new ClientInfo("", 0, Map.of());

    /**
     * Creates the info with an immutable copy of the Tines.
     *
     * @param atlantisVersion the Atlantis version of the client, or an empty string if the client has no Atlantis
     * @param protocol the protocol version of the client, or {@code 0} if the client has no Atlantis
     * @param tines the Tines of the client that have messages, by their ID
     */
    public ClientInfo {
        Objects.requireNonNull(atlantisVersion, "atlantisVersion");
        tines = Map.copyOf(tines);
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
     * Checks if the messages of a Tine can go between the server and this client: the client has the Tine, the
     * schema hash of its messages is the hash on this server, and the client has the protocol version of this server.
     *
     * @param id the ID of the Tine
     * @return {@code true} if the client has the Tine with the same messages as the server
     */
    public boolean hasTine(String id) {
        if (this.protocol != Network.PROTOCOL) {
            return false;
        }

        var tine = this.tines.get(id);
        var hash = TineSchemas.current().get(id);
        return tine != null && hash != null && tine.schemaHash() == hash;
    }

    /**
     * A Tine of a client.
     *
     * @param version the version of the Tine on the client
     * @param schemaHash the schema hash of the messages of the Tine on the client
     */
    public record TineInfo(String version, long schemaHash) {

        /**
         * Creates the info of a Tine.
         *
         * @param version the version of the Tine on the client
         * @param schemaHash the schema hash of the messages of the Tine on the client
         */
        public TineInfo {
            Objects.requireNonNull(version, "version");
        }
    }
}

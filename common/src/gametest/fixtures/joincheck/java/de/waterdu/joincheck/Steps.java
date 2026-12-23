package de.waterdu.joincheck;

import de.waterdu.atlantis.util.java.ExceptionUtils;

/**
 * The names of the steps in the verdict files. The join check runner reads them, so they never change.
 */
public final class Steps {

    /**
     * Server: the client has the addon, and the server sent {@code JoinPing} to it.
     */
    public static final String HANDSHAKE = "handshake";

    /**
     * Server: {@code JoinPong} came from the client with the nonce of the ping.
     */
    public static final String TO_SERVER = "to_server";

    /**
     * Server: {@code JoinEcho} came from the client with the nonce of the ping, and the server replied.
     */
    public static final String REQUEST = "request";

    /**
     * Server: the server set the synced value to 7.
     */
    public static final String SYNCED_SET = "synced_set";

    /**
     * Server: the reconfiguration put the player into the runtime level.
     */
    public static final String RECONFIGURE = "reconfigure";

    /**
     * Server: after the reconfiguration, the client info of the player still has the addon.
     */
    public static final String CLIENT_KEPT = "client_kept";

    /**
     * Server: the synced value kept 7 through the reconfiguration, and the server set it to 9. Client: 7 came from the
     * server again after the reconfiguration, the client read it when {@code JoinReconfigured} came, and then 9 came.
     */
    public static final String SYNCED_AFTER_RECONFIGURE = "synced_after_reconfigure";

    /**
     * Server: before the crash, the player is a member of an occasion and stands in its arena.
     */
    public static final String ARENA = "arena";

    /**
     * Server: the save before the crash holds the player in the arena, with the mark of the occasion.
     */
    public static final String ARENA_SAVED = "arena_saved";

    /**
     * Server: after the crash, the saved player is still the one of that save, in the arena and with the mark of the occasion.
     */
    public static final String ARENA_KEPT = "arena_kept";

    /**
     * Server: after the crash, the player who logged in stands at the recovery position. In a crash cell their occasion waits
     * for the other member, and in a reopen cell they are in no occasion.
     */
    public static final String RECOVERED = "recovered";

    /**
     * Server: after the crash, the occasion with a type goes on from its checkpoint, without another start.
     */
    public static final String RESUMED = "resumed";

    /**
     * Server: after the reconfiguration, the host of the reopened world is in the runtime level and has exactly the items and
     * the experience that the server gave them before it.
     */
    public static final String HOST_KEPT = "host_kept";

    /**
     * Server: the integrated server of single player has the static Atlantis level {@code atlantis:example}, which the
     * join check runner turns on in {@code atlantis.aon}.
     */
    public static final String STATIC_LEVEL = "static_level";

    /**
     * Server: a client without Atlantis joined.
     */
    public static final String VANILLA_JOINED = "vanilla_joined";

    /**
     * Client: this client is in the game on a server with the brand {@code vanilla}.
     */
    public static final String JOINED = "joined";

    /**
     * Server and client: Atlantis sent no frame to the peer without Atlantis.
     */
    public static final String NOTHING_SENT = "nothing_sent";

    /**
     * Server and client: the peer stayed connected for the hold time, from the join for a peer without Atlantis, and
     * from {@code JoinDone} for a peer with Atlantis.
     */
    public static final String HELD = "held";

    /**
     * Client: {@code JoinPing} came from the server.
     */
    public static final String TO_CLIENT = "to_client";

    /**
     * Client: the reply to {@code JoinEcho} is the nonce plus 1.
     */
    public static final String REQUEST_REPLY = "request_reply";

    /**
     * Client: the first synced value from the server is 0, and it came before the ping.
     */
    public static final String SYNCED_DEFAULT = "synced_default";

    /**
     * Client: the synced value 7 came from the server.
     */
    public static final String SYNCED_VALUE = "synced_value";

    /**
     * Server: while the addon is off, a message to the client is refused, the client selects another hotbar slot when it saw
     * the off state, and after the addon is on again, a message goes out. Client: while the addon is off, {@code
     * Network.serverHasAddon} is {@code false} and the synced value is the default 0. Then the message comes, and 7 comes
     * from the server again.
     */
    public static final String ADDON_OFF = "addon_off";

    /**
     * Client in single player: with an incomplete addon and {@code atlantis.trident.requireAllAddons} on, a saved world
     * does not open, its folder does not change, and the button of the screen goes back.
     */
    public static final String SAVED_WORLD_REFUSED = "saved_world_refused";

    /**
     * Client in single player: as {@link #SAVED_WORLD_REFUSED}, for the create button of a new world.
     */
    public static final String NEW_WORLD_REFUSED = "new_world_refused";

    /**
     * Client in single player: as {@link #SAVED_WORLD_REFUSED}, for Optimize World.
     */
    public static final String OPTIMIZE_REFUSED = "optimize_refused";

    /**
     * Client in single player: a world whose registries loaded already does not start, {@code level.dat} is not written
     * and the folder is not locked, so that a mod that opens worlds in its own way is refused too.
     */
    public static final String LOADED_WORLD_REFUSED = "loaded_world_refused";

    /**
     * Client in single player: as {@link #OPTIMIZE_REFUSED}, when every addon is complete until a listener of registry
     * injection throws in the load of the registries.
     */
    public static final String OPTIMIZE_LOADED_REFUSED = "optimize_loaded_refused";

    /**
     * Server and client: the cell name is not valid, or this process cannot run its side.
     */
    public static final String CELL = "cell";

    /**
     * Client: the waiting value of a client that passed all its steps before {@link #HELD} and waits for
     * {@code JoinDone}. It is not a step.
     */
    public static final String JOIN_DONE = "join_done";

    /**
     * Prevents instantiation.
     */
    private Steps() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }
}

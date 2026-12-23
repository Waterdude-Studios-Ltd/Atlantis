package de.waterdu.joincheck;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.stream.Stream;

/**
 * The kinds of join check cells. A cell name is {@code <client>-<server>}, and its kind decides which sides have
 * Atlantis and which steps each side runs.
 */
public enum CellKind {

    /**
     * A client with Atlantis on a dedicated server with Atlantis, of the same loader or of the other loader. At the end the
     * server turns the messages of the addon off and on again, as an unload and a load do.
     */
    PAIR(
            List.of(Steps.HANDSHAKE, Steps.TO_SERVER, Steps.REQUEST, Steps.SYNCED_SET, Steps.ADDON_OFF, Steps.HELD),
            List.of(Steps.SYNCED_DEFAULT, Steps.TO_CLIENT, Steps.REQUEST_REPLY, Steps.SYNCED_VALUE, Steps.ADDON_OFF, Steps.HELD)
    ),

    /**
     * A {@link #PAIR} in which the server then moves the player into a runtime level with a runtime dimension type,
     * which reconfigures the player.
     */
    RECONFIGURE(
            List.of(Steps.HANDSHAKE, Steps.TO_SERVER, Steps.REQUEST, Steps.SYNCED_SET, Steps.RECONFIGURE, Steps.CLIENT_KEPT, Steps.SYNCED_AFTER_RECONFIGURE, Steps.HELD),
            List.of(Steps.SYNCED_DEFAULT, Steps.TO_CLIENT, Steps.REQUEST_REPLY, Steps.SYNCED_VALUE, Steps.SYNCED_AFTER_RECONFIGURE, Steps.HELD)
    ),

    /**
     * The first run of a crash cell: the server puts the player into the arena of an occasion with a type and saves. The
     * runner then kills both processes, so the client side does not end.
     */
    CRASH(List.of(Steps.ARENA, Steps.ARENA_SAVED), CellKind.joinSteps()),

    /**
     * The second run of a crash cell, in the same world: the server checks that the player went from the arena to the recovery
     * position and back when the occasion resumed, and then does the steps of a {@link #PAIR}, but does not turn the addon
     * off.
     */
    CRASHED(List.of(Steps.ARENA_KEPT, Steps.RECOVERED, Steps.RESUMED, Steps.HANDSHAKE, Steps.TO_SERVER, Steps.REQUEST, Steps.SYNCED_SET, Steps.HELD), CellKind.joinSteps()),

    /**
     * Single player: the client checks that no world opens while an addon is incomplete and the setting for it is on.
     * With the setting off, it creates a world that has a static Atlantis level, and its integrated server runs the
     * server side in the same process.
     */
    SINGLE(List.of(Steps.STATIC_LEVEL, Steps.HANDSHAKE, Steps.TO_SERVER, Steps.REQUEST, Steps.SYNCED_SET, Steps.HELD), Stream.concat(Stream.of(Steps.SAVED_WORLD_REFUSED, Steps.NEW_WORLD_REFUSED, Steps.OPTIMIZE_REFUSED, Steps.LOADED_WORLD_REFUSED, Steps.OPTIMIZE_LOADED_REFUSED), CellKind.joinSteps().stream()).toList()),

    /**
     * The first run of a reopen cell: as {@link #CRASH}, in the world that the client of {@link #SINGLE} creates. The occasion
     * of the player has no type, and one with a type and without members runs next to it.
     */
    REOPEN(List.of(Steps.STATIC_LEVEL, Steps.ARENA, Steps.ARENA_SAVED), CellKind.joinSteps()),

    /**
     * The second run of a reopen cell: the client opens the world of the first run from the disk. The server side checks the
     * recovery of the player and that the occasion with a type resumed, gives the host an item, does the steps of
     * {@link #RECONFIGURE}, and checks that the host still has exactly that item.
     */
    REOPENED(
            List.of(Steps.STATIC_LEVEL, Steps.ARENA_KEPT, Steps.RECOVERED, Steps.RESUMED, Steps.HANDSHAKE, Steps.TO_SERVER, Steps.REQUEST, Steps.SYNCED_SET, Steps.RECONFIGURE, Steps.CLIENT_KEPT, Steps.HOST_KEPT, Steps.SYNCED_AFTER_RECONFIGURE, Steps.HELD),
            RECONFIGURE.clientSteps
    ),

    /**
     * A vanilla client on a dedicated server with Atlantis. Only the server side runs.
     */
    VANILLA_CLIENT(List.of(Steps.VANILLA_JOINED, Steps.NOTHING_SENT, Steps.HELD), List.of()),

    /**
     * A client with Atlantis on a vanilla server. Only the client side runs.
     */
    VANILLA_SERVER(List.of(), List.of(Steps.JOINED, Steps.NOTHING_SENT, Steps.HELD));

    private final List<String> serverSteps;
    private final List<String> clientSteps;

    /**
     * Creates a kind.
     *
     * @param serverSteps the steps of the server side, in their usual order
     * @param clientSteps the steps of the client side, in their usual order
     */
    CellKind(List<String> serverSteps, List<String> clientSteps) {
        this.serverSteps = serverSteps;
        this.clientSteps = clientSteps;
    }

    /**
     * @return the steps of a client that joins a server with Atlantis, without those of only one kind
     */
    private static List<String> joinSteps() {
        return List.of(Steps.SYNCED_DEFAULT, Steps.TO_CLIENT, Steps.REQUEST_REPLY, Steps.SYNCED_VALUE, Steps.HELD);
    }

    /**
     * Gives the kind of a cell.
     *
     * @param cell the name of the cell, such as {@code fabric-neoforge}
     * @param restarted {@code true} in the second run of a cell that runs twice
     * @return the kind, or {@code null} if the name is not one of the 16 cells
     */
    public static @Nullable CellKind of(String cell, boolean restarted) {
        return switch (cell) {
            case "neoforge-neoforge", "fabric-fabric", "fabric-neoforge", "neoforge-fabric" -> PAIR;
            case "neoforge-reconfigure", "fabric-reconfigure" -> RECONFIGURE;
            case "neoforge-crash", "fabric-crash" -> restarted ? CRASHED : CRASH;
            case "neoforge-single", "fabric-single" -> SINGLE;
            case "neoforge-reopen", "fabric-reopen" -> restarted ? REOPENED : REOPEN;
            case "vanilla-neoforge", "vanilla-fabric" -> VANILLA_CLIENT;
            case "neoforge-vanilla", "fabric-vanilla" -> VANILLA_SERVER;
            default -> null;
        };
    }

    /**
     * @return the steps of the server side, in their usual order
     */
    public List<String> serverSteps() {
        return this.serverSteps;
    }

    /**
     * @return the steps of the client side, in their usual order
     */
    public List<String> clientSteps() {
        return this.clientSteps;
    }

    /**
     * @return {@code true} if the client plays in a world of its own, so that one process runs both sides
     */
    public boolean singlePlayer() {
        return this == SINGLE || this == REOPEN || this == REOPENED;
    }

    /**
     * @return {@code true} for a kind of a crash or a reopen cell, whose server runs an occasion with a type
     */
    public boolean crashes() {
        return this == CRASH || this == CRASHED || this == REOPEN || this == REOPENED;
    }

    /**
     * @return {@code true} if the server reconfigures the player
     */
    public boolean reconfigures() {
        return this == RECONFIGURE || this == REOPENED;
    }

    /**
     * Checks if a process runs the server side of this kind.
     *
     * @param dedicatedServer {@code true} if the process is a dedicated server
     * @return {@code true} for a dedicated server of a kind with an Atlantis server, and for a client in single
     *     player
     */
    public boolean runsServer(boolean dedicatedServer) {
        return this.singlePlayer() ? !dedicatedServer : dedicatedServer && !this.serverSteps.isEmpty();
    }

    /**
     * Checks if a process runs the client side of this kind.
     *
     * @param dedicatedServer {@code true} if the process is a dedicated server
     * @return {@code true} for a client of a kind with an Atlantis client
     */
    public boolean runsClient(boolean dedicatedServer) {
        return !dedicatedServer && !this.clientSteps.isEmpty();
    }
}

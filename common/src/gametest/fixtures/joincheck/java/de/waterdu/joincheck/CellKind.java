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
     * A client with Atlantis on a dedicated server with Atlantis, of the same loader or of the other loader.
     */
    PAIR(
            List.of(Steps.HANDSHAKE, Steps.TO_SERVER, Steps.REQUEST, Steps.SYNCED_SET, Steps.HELD),
            List.of(Steps.SYNCED_DEFAULT, Steps.TO_CLIENT, Steps.REQUEST_REPLY, Steps.SYNCED_VALUE, Steps.HELD)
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
     * Single player: the client checks that no world opens while an addon is incomplete and the setting for it is on.
     * With the setting off, it creates a world that has a static Atlantis level, and its integrated server runs the
     * server side in the same process.
     */
    SINGLE(List.of(Steps.STATIC_LEVEL, Steps.HANDSHAKE, Steps.TO_SERVER, Steps.REQUEST, Steps.SYNCED_SET, Steps.HELD), Stream.concat(Stream.of(Steps.SAVED_WORLD_REFUSED, Steps.NEW_WORLD_REFUSED, Steps.OPTIMIZE_REFUSED, Steps.LOADED_WORLD_REFUSED), PAIR.clientSteps.stream()).toList()),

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
     * Gives the kind of a cell.
     *
     * @param cell the name of the cell, such as {@code fabric-neoforge}
     * @return the kind, or {@code null} if the name is not one of the 12 cells
     */
    public static @Nullable CellKind of(String cell) {
        return switch (cell) {
            case "neoforge-neoforge", "fabric-fabric", "fabric-neoforge", "neoforge-fabric" -> PAIR;
            case "neoforge-reconfigure", "fabric-reconfigure" -> RECONFIGURE;
            case "neoforge-single", "fabric-single" -> SINGLE;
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
     * Checks if a process runs the server side of this kind.
     *
     * @param dedicatedServer {@code true} if the process is a dedicated server
     * @return {@code true} for a dedicated server of a kind with an Atlantis server, and for a client in single
     *     player
     */
    public boolean runsServer(boolean dedicatedServer) {
        return dedicatedServer ? !this.serverSteps.isEmpty() && this != SINGLE : this == SINGLE;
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

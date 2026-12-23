package de.waterdu.joincheck;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * The main class of the join check addon. The join check runner loads it as the dev addon on each process with
 * Atlantis in a cell, with the system properties of {@link JoinCheckProperties}. The setup method starts the
 * {@link ServerScript} on a dedicated server and on a client in single player, and the {@code ClientScript} on a
 * client. Each writes the verdict of its side. Without {@code atlantis.joincheck.cell} the addon does nothing.
 */
@Addon
public final class JoinCheck {

    /**
     * The ID of the addon.
     */
    public static final String ID = "atlantis_joincheck";

    /**
     * The synced value before the server sets one.
     */
    public static final int DEFAULT_VALUE = 0;

    /**
     * The synced value that the server sets after the pong and the request.
     */
    public static final int SET_VALUE = 7;

    /**
     * The synced value that the server sets after the reconfiguration.
     */
    public static final int RECONFIGURED_VALUE = 9;

    /**
     * The per-player value {@code atlantis_joincheck:value}, which is {@link #DEFAULT_VALUE} by default. The server sets
     * it to {@link #SET_VALUE}, and to {@link #RECONFIGURED_VALUE} after a reconfiguration.
     */
    public static Synced.@Nullable PerPlayer<Integer> value;

    /**
     * Prevents instantiation.
     */
    private JoinCheck() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Declares the synced value and starts the sides of the cell that this process runs.
     */
    @Addon.Setup
    static void setup() {
        var synced = Synced.perPlayer(JoinCheck.ID, "value", Integer.class, JoinCheck.DEFAULT_VALUE);
        JoinCheck.value = synced;

        var properties = JoinCheckProperties.read();
        if (properties == null) {
            TridentLogger.warn("{} is not set, so the join check does nothing", JoinCheckProperties.CELL_PROPERTY);
            return;
        }

        var dedicatedServer = Mods.modLoader().isDedicatedServer();
        var gameFolder = Mods.modLoader().configDir().toAbsolutePath().getParent();
        var kind = CellKind.of(properties.cell(), properties.restarted());
        if (kind == null) {
            JoinCheck.refuse(gameFolder, properties, dedicatedServer, "The cell " + properties.cell() + " does not exist");
            return;
        }

        var runsServer = kind.runsServer(dedicatedServer);
        var runsClient = kind.runsClient(dedicatedServer);
        if (!runsServer && !runsClient) {
            JoinCheck.refuse(gameFolder, properties, dedicatedServer, "The cell " + properties.cell() + " has no Atlantis " + (dedicatedServer ? "server" : "client"));
            return;
        }

        TridentLogger.info("The join check runs cell {} in {}", properties.cell(), gameFolder);

        if (runsServer) {
            ServerScript.start(kind, properties, gameFolder, synced);
        }

        if (runsClient) {
            ClientScript.start(kind, properties, gameFolder, synced);
        }
    }

    /**
     * Forgets the synced value. The teardown of Atlantis removes the listeners, handlers and tasks of the addon.
     */
    @Addon.Teardown
    static void teardown() {
        JoinCheck.value = null;
    }

    /**
     * Writes a verdict that fails at once, for a cell that this process cannot run.
     *
     * @param gameFolder the game folder of the process
     * @param properties the properties of the check
     * @param dedicatedServer {@code true} if the process is a dedicated server
     * @param detail why the process cannot run the cell
     */
    private static void refuse(Path gameFolder, JoinCheckProperties properties, boolean dedicatedServer, String detail) {
        var side = dedicatedServer ? Verdict.Side.SERVER : Verdict.Side.CLIENT;
        var verdict = new Verdict(gameFolder, properties, side, List.of(Steps.CELL), JoinCheck.writer());
        verdict.record(Steps.CELL, false, detail);
    }

    /**
     * @return a new thread of the addon that writes verdict files
     */
    static ExecutorService writer() {
        return AddonContext.of(JoinCheck.ID).executor("JoinCheck-Verdict", 1);
    }
}

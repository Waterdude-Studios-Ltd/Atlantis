package de.waterdu.atlantis.client;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.client.keybind.KeyBindings;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.ClientPart;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;

/**
 * Starts the client side of Atlantis and of the addons. Only the client entry points of the loaders call it, so a
 * dedicated server never loads it.
 */
public final class AtlantisClient {

    private static @Nullable JoinedServer joined;
    private static boolean warnedConfigurationStart;

    private AtlantisClient() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Installs the client delegate for {@link ClientMods#client()}, then calls the {@link Addon.Client} method of each
     * loaded addon, in load order, as that addon for {@link AddonOwnership}. Only while its method runs can an addon
     * register key bindings with {@link KeyBindings}. It skips an addon whose {@code client} value is {@code none}, and
     * logs a warning if that addon has the method. After the method of an addon ran, also when it threw, the addon
     * needs a restart to change ({@link AddonRegistries#CLIENT_PART}), because its client part cannot run again. An
     * addon whose client class cannot load is logged as an error, and is not in the log of the started client parts.
     * Each loader calls this last in its client entry point: Fabric in {@code onInitializeClient}, NeoForge in the
     * constructor of its client mod class, during mod construction.
     *
     * @param delegate the client delegate of the loader
     * @throws IllegalStateException if the client already started
     */
    public static void start(ClientDelegate delegate) {
        ClientMods.install(delegate);

        var started = new ArrayList<String>();
        for (var addon : Trident.addons()) {
            if (AtlantisClient.runClientEntryPoint(addon)) {
                started.add(addon.id());
            }
        }

        KeyBindings.logRegistered();

        if (!started.isEmpty()) {
            TridentLogger.info("Started the client part of {} {}: {}", started.size(), started.size() == 1 ? "addon" : "addons", String.join(", ", started));
        }
    }

    /**
     * Calls the {@link Addon.Client} method of the addon as the addon, and marks the addon with
     * {@link AddonRegistries#CLIENT_PART}. If the client class cannot load, or the addon failed to set up, it logs an
     * error and does not mark the addon, because nothing of its client part ran.
     *
     * @param addon the addon
     * @return {@code true} if the method ran, also when it threw
     */
    private static boolean runClientEntryPoint(AddonContainer addon) {
        var entryClass = addon.clientEntryClass();
        if (entryClass == null) {
            return false;
        }

        if (AddonReloader.state(addon.id()) == AddonReloader.State.FAILED) {
            TridentLogger.error("The client part of addon {} does not run, because the addon failed to set up", addon.id());
            return false;
        }

        if (addon.metadata().client() == ClientPart.NONE) {
            TridentLogger.warn("Addon {} has an @Addon.Client method in {}, but its client value is none, so it does not run. Set client to optional or required in addon.json.", addon.id(), entryClass);
            return false;
        }

        try {
            var clientClass = Class.forName(entryClass, false, Trident.classLoader());
            KeyBindings.runEntryPoint(addon.id(), () -> AddonOwnership.runAs(addon.id(), () -> Bootstrapper.invokeStatic(clientClass, Addon.Client.class)));
        } catch (ClassNotFoundException | LinkageError e) {
            TridentLogger.error("Failed to load client class " + entryClass + " of addon " + addon.id() + ", so its client part does not run", e);
            return false;
        }

        AddonRegistries.markRestartRequired(addon.id(), AddonRegistries.CLIENT_PART);
        return true;
    }

    /**
     * @return the connection that the client joined and did not leave, or {@code null} if there is none
     */
    static synchronized @Nullable JoinedServer joinedServer() {
        return joined;
    }

    /**
     * Remembers the connection as the joined connection, for {@link ClientDelegate#onLeaveServer}.
     *
     * @param connection the game connection
     * @param player the player of the client
     */
    static synchronized void joinServer(ClientPacketListener connection, LocalPlayer player) {
        joined = new JoinedServer(connection, player);
    }

    /**
     * Forgets the joined connection if it is the given connection, or if no connection is given.
     *
     * @param connection the connection that the client leaves, or {@code null} for the joined connection
     * @return the connection that the client left, or {@code null} if no connection matched
     */
    static synchronized @Nullable JoinedServer leaveServer(@Nullable ClientPacketListener connection) {
        var left = joined;
        if (left == null || (connection != null && connection != left.connection())) {
            return null;
        }

        joined = null;
        return left;
    }

    /**
     * Logs, once for each session, that Atlantis did not see the start of a reconfiguration.
     */
    static synchronized void warnMissedConfigurationStart() {
        if (warnedConfigurationStart) {
            return;
        }

        warnedConfigurationStart = true;
        AtlantisLogger.warn("The client left its level without the configuration start hook of Atlantis. Another mod probably replaces ClientPacketListener.handleConfigurationStart. LEAVE_SERVER still fires.");
    }

    /**
     * Forgets the joined connection, removes the client delegate and removes the key bindings. Use only in tests.
     */
    @VisibleForTesting
    public static synchronized void resetForTesting() {
        joined = null;
        warnedConfigurationStart = false;
        ClientMods.resetForTesting();
        KeyBindings.resetForTesting();
    }

    /**
     * Holds a connection that the client joined, with the player of the join.
     *
     * @param connection the game connection
     * @param player the player of the client
     */
    record JoinedServer(ClientPacketListener connection, LocalPlayer player) {}
}

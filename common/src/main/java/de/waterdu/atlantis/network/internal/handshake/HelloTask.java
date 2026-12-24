package de.waterdu.atlantis.network.internal.handshake;

import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

import java.util.function.Consumer;

/**
 * The configuration task of the handshake of the {@code atlantis:main} channel. NeoForge adds it at
 * {@code RegisterConfigurationTasksEvent}, after the registry sync, and Fabric at
 * {@code ServerConfigurationConnectionEvents.CONFIGURE}, before the registry sync. Both run it as a normal task, after
 * the loader set up the channels of the connection, so the check of the channel is valid when it starts.
 * {@link Handshake} runs it and finishes it with {@code finishCurrentTask}.
 */
public final class HelloTask implements ConfigurationTask {

    /**
     * The type of the task.
     */
    public static final ConfigurationTask.Type TYPE = new ConfigurationTask.Type("atlantis:hello");

    private final ServerConfigurationPacketListenerImpl listener;

    /**
     * Creates the task of one configuration.
     *
     * @param listener the configuration listener of the connection
     */
    public HelloTask(ServerConfigurationPacketListenerImpl listener) {
        this.listener = listener;
    }

    /**
     * Starts the handshake. The handshake sends its packets through the listener.
     *
     * @param send sends a packet to the client, which is not used
     */
    @Override
    public void start(Consumer<Packet<?>> send) {
        Handshake.start(this.listener);
    }

    /**
     * @return {@link #TYPE}
     */
    @Override
    public ConfigurationTask.Type type() {
        return TYPE;
    }
}

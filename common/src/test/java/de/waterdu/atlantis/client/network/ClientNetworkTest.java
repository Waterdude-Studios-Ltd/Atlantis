package de.waterdu.atlantis.client.network;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.mixin.network.client.MixinClientCommonPacketListenerImpl;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.TestConnections;
import de.waterdu.atlantis.network.TestMainThread;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameRate;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.network.internal.handshake.Hello;
import de.waterdu.atlantis.test.AddonClasses;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.Trident;
import net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.PacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Tests the sends of {@link ClientNetwork}: the rate that the client keeps to, and the free hello of
 * each configuration.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ClientNetworkTest {

    private final List<byte[]> sent = new ArrayList<>();
    private final ConnectionFrames frames = new ConnectionFrames(PacketFlow.CLIENTBOUND);
    private PacketListener listener;

    /**
     * Installs a channel that records the frames, and makes a listener in the configuration phase.
     */
    @BeforeEach
    void install() {
        ClientNetwork.install(new RecordingChannel(this.sent));
        this.listener = ClientNetworkTest.listener(this.frames);
    }

    /**
     * Removes the client handlers that the install set.
     */
    @AfterEach
    void uninstall() {
        for (var kind : List.of(FrameKind.HELLO_REQUEST, FrameKind.MESSAGE, FrameKind.REPLY, FrameKind.SYNC, FrameKind.ADDONS_OFF)) {
            Frames.handleOnClient(kind, null);
        }

        Trident.resetForTesting();
    }

    /**
     * Checks that messages of the largest size go only while the byte rate allows them, and that no part of a message
     * above the rate goes.
     */
    @Test
    void aSendAboveTheByteRateSendsNothing() {
        var message = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[1_048_576]), RegistryAccess.EMPTY, PacketFlow.SERVERBOUND);

        assertThat(ClientNetwork.send(this.listener, message)).isTrue();
        assertThat(ClientNetwork.send(this.listener, message)).isFalse();
        assertThat(this.sent).hasSize(message.size());
    }

    /**
     * Checks that the hello goes also when the client used its whole rate just before, such as with a large message
     * before a reconfiguration, that a second hello request in one configuration gets no free hello, and that the next
     * configuration has a free hello again.
     */
    @Test
    void onlyTheFirstHelloOfAConfigurationIgnoresTheRate() {
        ClientNetworkTest.useTheRate();
        this.requestHello();

        assertThat(this.sent).hasSize(1);
        assertThat(this.sent.getFirst()[0]).isEqualTo((byte) FrameKind.HELLO.id());
        assertThat(FrameRate.RECEIVE_BYTE_BURST - FrameRate.SEND_BYTE_BURST).isGreaterThan(this.sent.getFirst().length);

        this.requestHello();

        assertThat(this.sent).hasSize(1);

        ClientNetwork.onConfigurationStart(TestConnections.of(this.frames));
        this.requestHello();

        assertThat(this.sent).hasSize(2);
    }

    /**
     * Checks that a new connection of this client does not start with a full rate when the last one just used it,
     * because the server keeps the rate of the player too.
     */
    @Test
    void theRateGoesOnAcrossConnections() {
        var message = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[1_048_576]), RegistryAccess.EMPTY, PacketFlow.SERVERBOUND);

        assertThat(ClientNetwork.send(this.listener, message)).isTrue();

        var again = ClientNetworkTest.listener(new ConnectionFrames(PacketFlow.CLIENTBOUND));

        assertThat(ClientNetwork.send(again, message)).isFalse();
    }

    /**
     * Checks that a frame of the server turns an addon off, that this client then forgets its synced values without a
     * call of a listener and keeps those of another addon, that the messages of the addon are still no fault of the
     * server, and that the next frame turns the addon on again, with the default until the value comes again.
     */
    @Test
    void theServerTurnsAnAddonOffAndOnAgain() {
        SyncedValues.installClient(() -> this.frames, addonId -> ClientNetwork.enabledAddons(this.frames).contains(addonId));
        var calls = new ArrayList<Integer>();
        var points = ClientNetworkTest.declare("points", PointsAddon.class, PointsAddon::declare);
        var skills = ClientNetworkTest.declare("skills", SkillsAddon.class, SkillsAddon::declare);
        points.onChange(calls::add);
        ClientNetwork.turnOn(this.frames, Set.of("points", "skills"));
        this.sync("points:points", 5);
        this.sync("skills:level", 6);

        assertThat(points.local()).isEqualTo(5);
        assertThat(skills.local()).isEqualTo(6);

        this.receiveInGame(FrameKind.ADDONS_OFF, buffer -> buffer.writeVarInt(1).writeUtf("points"));

        assertThat(ClientNetwork.enabledAddons(this.frames)).containsExactly("skills");
        assertThat(ClientNetwork.advertisedAddons(this.frames)).containsExactlyInAnyOrder("points", "skills");
        assertThat(points.local()).isZero();
        assertThat(skills.local()).isEqualTo(6);

        this.receiveInGame(FrameKind.ADDONS_OFF, buffer -> buffer.writeVarInt(0));

        assertThat(ClientNetwork.enabledAddons(this.frames)).containsExactlyInAnyOrder("points", "skills");
        assertThat(points.local()).isZero();
        assertThat(calls).containsExactly(5);

        this.sync("points:points", 5);

        assertThat(points.local()).isEqualTo(5);
        assertThat(calls).containsExactly(5, 5);
        assertThat(this.frames.badFrames().count()).isZero();
    }

    /**
     * Checks that a frame of the server cannot turn on an addon that the hello request did not turn on, that the frame is
     * bad in the configuration phase, and that the start of a configuration turns every addon off.
     */
    @Test
    void theServerTurnsOnOnlyAddonsOfItsHelloRequest() {
        ClientNetwork.turnOn(this.frames, Set.of("points"));
        this.receiveInGame(FrameKind.ADDONS_OFF, buffer -> buffer.writeVarInt(2).writeUtf("points").writeUtf("skills"));
        assertThat(ClientNetwork.enabledAddons(this.frames)).isEmpty();

        this.receiveInGame(FrameKind.ADDONS_OFF, buffer -> buffer.writeVarInt(0));
        assertThat(ClientNetwork.enabledAddons(this.frames)).containsExactly("points");

        this.receive(this.listener, FrameKind.ADDONS_OFF, buffer -> buffer.writeVarInt(1).writeUtf("points"));
        assertThat(ClientNetwork.enabledAddons(this.frames)).containsExactly("points");
        assertThat(this.frames.badFrames().count()).isEqualTo(1);

        ClientNetwork.onConfigurationStart(TestConnections.of(this.frames));
        assertThat(ClientNetwork.enabledAddons(this.frames)).isEmpty();
        assertThat(ClientNetwork.advertisedAddons(this.frames)).isEmpty();
    }

    /**
     * Checks that the hello leaves out an addon that is off on this client, for example because its setup failed, so that
     * the server uses its fallback for a client without the addon.
     */
    @Test
    void theHelloLeavesOutAnAddonThatIsOff() {
        SyncedValues.installClient(() -> this.frames, addonId -> false);
        ClientNetworkTest.declare("points", PointsAddon.class, PointsAddon::declare);
        ClientNetworkTest.declare("skills", SkillsAddon.class, SkillsAddon::declare);
        Handshake.turnOff("points");

        try {
            this.requestHello();
        } finally {
            Handshake.turnOn("points");
        }

        var frame = FrameReader.read(this.sent.getFirst(), RegistryAccess.EMPTY, new ConnectionFrames(PacketFlow.SERVERBOUND).parts());
        assertThat(frame).isNotNull();
        assertThat(Hello.Reply.read(frame).info().addons()).containsOnlyKeys("skills");
    }

    /**
     * Loads an addon with the class that declares its synced value, and declares the value.
     *
     * @param id the ID of the addon
     * @param type the class
     * @param declaration declares the value
     * @return the value
     */
    private static Synced.Global<Integer> declare(String id, Class<?> type, Supplier<Synced.Global<Integer>> declaration) {
        var container = AddonClasses.container(id, Set.of(), type);
        Trident.add(container);
        AddonOwnership.register(id, container.classNames());
        return AddonOwnership.runAs(id, declaration);
    }

    /**
     * Applies a synced value of the server, for the addons that are on for the connection.
     *
     * @param id the ID of the value
     * @param value the value, which takes one byte
     */
    private void sync(String id, int value) {
        var data = FrameWriter.write(FrameKind.SYNC, buffer -> buffer.writeVarInt(1).writeUtf(id).writeVarInt(1).writeVarInt(value), RegistryAccess.EMPTY, PacketFlow.CLIENTBOUND);
        var frame = FrameReader.read(data.getFirst(), RegistryAccess.EMPTY, this.frames.parts());
        assertThat(frame).isNotNull();
        SyncedValues.receiveOnClient(this.frames, frame, ClientNetwork.enabledAddons(this.frames)::contains);
    }

    /**
     * Passes a frame of the server to a client in the game.
     *
     * @param kind the kind of the frame
     * @param body writes the body
     */
    private void receiveInGame(FrameKind kind, Consumer<RegistryFriendlyByteBuf> body) {
        this.receive(mock(ClientPacketListener.class), kind, body);
    }

    /**
     * Passes a frame of the server to the client.
     *
     * @param listener the client listener of the connection
     * @param kind the kind of the frame
     * @param body writes the body
     */
    private void receive(PacketListener listener, FrameKind kind, Consumer<RegistryFriendlyByteBuf> body) {
        for (var data : FrameWriter.write(kind, body, RegistryAccess.EMPTY, PacketFlow.CLIENTBOUND)) {
            Frames.acceptOnClient(listener, this.frames, RegistryAccess.EMPTY, data, new TestMainThread());
        }
    }

    /**
     * Passes a hello request of a server without addons to the client.
     */
    private void requestHello() {
        var request = new Hello.Request(Network.PROTOCOL, Atlantis.VERSION, Map.of());
        for (var data : FrameWriter.write(FrameKind.HELLO_REQUEST, request::write, RegistryAccess.EMPTY, PacketFlow.CLIENTBOUND)) {
            Frames.acceptOnClient(this.listener, this.frames, RegistryAccess.EMPTY, data, new TestMainThread());
        }
    }

    /**
     * Uses the whole rate of the client at a time in the future, so that no refill comes during the test.
     */
    private static void useTheRate() {
        var later = System.nanoTime() + Duration.ofHours(1).toNanos();

        assertThat(ClientNetwork.sendRate().tryAcquire(FrameRate.SEND_BURST, FrameRate.SEND_BYTE_BURST, later)).isTrue();
    }

    /**
     * @param frames the frame state of the connection
     * @return a listener in the configuration phase
     */
    private static PacketListener listener(ConnectionFrames frames) {
        var connection = TestConnections.of(frames);
        var listener = mock(ClientConfigurationPacketListenerImpl.class, withSettings().extraInterfaces(MixinClientCommonPacketListenerImpl.class));
        when(((MixinClientCommonPacketListenerImpl) listener).atlantis$getConnection()).thenReturn(connection);
        return listener;
    }

    /**
     * The class of the addon {@code points} that declares its synced value.
     */
    static final class PointsAddon {

        /**
         * Prevents instantiation.
         */
        private PointsAddon() {}

        /**
         * @return a new declaration of the global value {@code points}
         */
        static Synced.Global<Integer> declare() {
            return Synced.global("points", Integer.class, 0);
        }
    }

    /**
     * The class of the addon {@code skills} that declares its synced value.
     */
    static final class SkillsAddon {

        /**
         * Prevents instantiation.
         */
        private SkillsAddon() {}

        /**
         * @return a new declaration of the global value {@code level}
         */
        static Synced.Global<Integer> declare() {
            return Synced.global("level", Integer.class, 0);
        }
    }

    /**
     * A channel that every server has, which records the frames.
     *
     * @param sent gets the data of each frame
     */
    private record RecordingChannel(List<byte[]> sent) implements ClientChannel {

        /**
         * @param listener the client listener of the connection
         * @return {@code true}
         */
        @Override
        public boolean canSend(PacketListener listener) {
            return true;
        }

        /**
         * @param listener the client listener of the connection
         * @param frame the data of the frame
         */
        @Override
        public void send(PacketListener listener, byte[] frame) {
            this.sent.add(frame);
        }
    }
}

package de.waterdu.atlantis.network.internal.handshake;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.frame.BadFrameException;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.PartAssembler;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link Handshake}: the client info of each player, the addons whose messages are on for a player, and the
 * bodies of the hello frames.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class HandshakeTest {

    private static final Set<String> CLASSES = Set.of(HandshakeTest.class.getName());

    /**
     * Removes the addons, schemas and client infos that a test made.
     */
    @AfterEach
    void clear() {
        Trident.resetForTesting();
        AddonSchemas.resetForTesting();
        Handshake.resetForTesting();
    }

    /**
     * Checks that the messages of an addon are on for a player only when the client has the addon with the schema hash
     * of the server, and that an addon that the server lacks, or that has no messages, is never on.
     */
    @Test
    void enabledAddonsNeedTheSameHash() {
        Trident.add(container("points", Points.class));
        Trident.add(container("skills", Skill.class));
        Trident.add(container("quiet"));
        var server = AddonSchemas.current();
        var player = UUID.randomUUID();
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);

        Handshake.advertise(frames, player, server.keySet());
        Handshake.configured(frames, player, info(Network.PROTOCOL, Map.of(
                "points", server.get("points"),
                "skills", server.get("skills") + 1,
                "quiet", 7L,
                "other", 7L
        )));
        Handshake.login(frames, player);

        assertThat(server).containsOnlyKeys("points", "skills");
        assertThat(Handshake.enabledAddons(player)).containsExactly("points");
        assertThat(Handshake.info(player).hasAddon("points")).isTrue();
        assertThat(Handshake.info(player).hasAddon("skills")).isFalse();
        assertThat(Handshake.info(player).hasAddon("quiet")).isFalse();
        assertThat(Handshake.info(player).hasAddon("other")).isFalse();
    }

    /**
     * Checks that an addon that the server loads after the hello request of a connection stays off for the player, also
     * when the hello of the client listed it with the same hash: the client turns on only the addons of the request.
     * The next handshake, at a rejoin or a reconfiguration, advertises it and turns it on.
     */
    @Test
    void anAddonLoadedAfterTheHelloRequestIsOffUntilTheNextHandshake() {
        Trident.add(container("points", Points.class));
        Trident.add(container("skills", Skill.class));
        var hashes = Map.copyOf(AddonSchemas.current());
        Trident.remove("skills");
        var player = UUID.randomUUID();
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);
        Handshake.advertise(frames, player, AddonSchemas.current().keySet());
        Handshake.configured(frames, player, info(Network.PROTOCOL, hashes));
        Handshake.login(frames, player);

        Trident.add(container("skills", Skill.class));

        assertThat(AddonSchemas.current()).isEqualTo(hashes);
        assertThat(Handshake.info(player).hasAddon("skills")).isTrue();
        assertThat(Handshake.enabledAddons(player)).containsExactly("points");

        var rejoined = new ConnectionFrames(PacketFlow.SERVERBOUND);
        Handshake.advertise(rejoined, player, AddonSchemas.current().keySet());
        Handshake.configured(rejoined, player, info(Network.PROTOCOL, hashes));
        Handshake.login(rejoined, player);

        assertThat(Handshake.enabledAddons(player)).containsExactlyInAnyOrder("points", "skills");
    }

    /**
     * Checks that an addon that the hello request of the join advertised, but that the request of a later
     * reconfiguration did not because the server unloaded it, stays off for the player when the server loads it again
     * on the same connection: the client turned it off at the reconfiguration. The addon still counts as advertised for
     * the bad frames, and the next handshake that advertises it turns it on.
     */
    @Test
    void anAddonLoadedAgainAfterAReconfigurationIsOffUntilTheNextHandshake() {
        Trident.add(container("points", Points.class));
        Trident.add(container("skills", Skill.class));
        var hashes = Map.copyOf(AddonSchemas.current());
        var player = UUID.randomUUID();
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);
        Handshake.advertise(frames, player, AddonSchemas.current().keySet());
        Handshake.configured(frames, player, info(Network.PROTOCOL, hashes));
        Handshake.login(frames, player);

        assertThat(Handshake.enabledAddons(player)).containsExactlyInAnyOrder("points", "skills");

        Trident.remove("skills");
        Handshake.logout(player, true);
        Handshake.advertise(frames, player, AddonSchemas.current().keySet());
        Handshake.configured(frames, player, info(Network.PROTOCOL, hashes));
        Handshake.login(frames, player);
        Trident.add(container("skills", Skill.class));

        assertThat(AddonSchemas.current()).isEqualTo(hashes);
        assertThat(Handshake.enabledAddons(player)).containsExactly("points");
        assertThat(Handshake.isEnabled(player, "skills")).isFalse();
        assertThat(Handshake.advertised(frames)).containsExactlyInAnyOrder("points", "skills");

        Handshake.logout(player, true);
        Handshake.advertise(frames, player, AddonSchemas.current().keySet());
        Handshake.configured(frames, player, info(Network.PROTOCOL, hashes));
        Handshake.login(frames, player);

        assertThat(Handshake.enabledAddons(player)).containsExactlyInAnyOrder("points", "skills");
        assertThat(Handshake.isEnabled(player, "skills")).isTrue();
    }

    /**
     * Checks that an addon that the hello request advertised to a connection stays advertised when it is unloaded
     * between the request and the login, while its messages are off for the player, that the hello of the client cannot
     * add a addon, and that the set goes with the connection.
     */
    @Test
    void anUnloadBetweenTheRequestAndTheLoginKeepsTheAddonAdvertised() {
        Trident.add(container("points", Points.class));
        var server = AddonSchemas.current();
        var player = UUID.randomUUID();
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);
        Handshake.advertise(frames, player, server.keySet());

        Trident.remove("points");
        Handshake.configured(frames, player, info(Network.PROTOCOL, Map.of("points", server.get("points"), "other", 7L)));
        Handshake.login(frames, player);

        assertThat(Handshake.enabledAddons(player)).isEmpty();
        assertThat(Handshake.advertised(frames)).containsExactly("points");

        frames.close();

        assertThat(Handshake.advertised(frames)).isEmpty();
    }

    /**
     * Checks that a client learns that an addon went off, once, that the addon is off for its player, that a player keeps
     * the other addons, and that the client learns when the addon is on again.
     */
    @Test
    void theClientLearnsThatAnAddonIsOffAndOnAgain() {
        var player = UUID.randomUUID();
        var frames = HandshakeTest.join(player);
        var told = new ArrayList<Set<String>>();

        Handshake.tellAddons(frames, access(), HandshakeTest.recorder(told));
        assertThat(told).isEmpty();

        Handshake.turnOff("points");
        assertThat(Handshake.isEnabled(player, "points")).isFalse();
        assertThat(Handshake.enabledAddons(player)).containsExactly("skills");
        assertThat(Handshake.info(player).hasAddon("points")).isFalse();
        assertThat(Handshake.advertised(frames)).contains("points");

        Handshake.tellAddons(frames, access(), HandshakeTest.recorder(told));
        Handshake.tellAddons(frames, access(), HandshakeTest.recorder(told));
        assertThat(told).containsExactly(Set.of("points"));

        Handshake.turnOn("points");
        assertThat(Handshake.isEnabled(player, "points")).isTrue();

        Handshake.tellAddons(frames, access(), HandshakeTest.recorder(told));
        assertThat(told).containsExactly(Set.of("points"), Set.of());
    }

    /**
     * Checks that a reload, which turns an addon off and on between two ticks, tells the client nothing, and neither does
     * an addon that the client never got in a hello request.
     */
    @Test
    void aReloadTellsTheClientNothing() {
        var frames = HandshakeTest.join(UUID.randomUUID());
        var told = new ArrayList<Set<String>>();

        Handshake.turnOff("points");
        Handshake.turnOn("points");
        Handshake.turnOff("other");
        Handshake.tellAddons(frames, access(), HandshakeTest.recorder(told));

        assertThat(told).isEmpty();
    }

    /**
     * Checks that a client whose hello request is older than the change learns it after the login, that a new hello
     * request starts with every addon on, and that a client that cannot get frames yet learns it later.
     */
    @Test
    void aClientThatJoinsAtTheChangeLearnsIt() {
        var player = UUID.randomUUID();
        var frames = HandshakeTest.join(player);
        var told = new ArrayList<Set<String>>();
        Handshake.turnOff("points");

        Handshake.tellAddons(frames, access(), data -> false);
        Handshake.tellAddons(frames, access(), HandshakeTest.recorder(told));
        assertThat(told).containsExactly(Set.of("points"));

        Handshake.advertise(frames, player, Set.of("points", "skills"));
        Handshake.tellAddons(frames, access(), HandshakeTest.recorder(told));
        assertThat(told).containsExactly(Set.of("points"), Set.of("points"));

        Handshake.advertise(frames, player, Set.of("skills"));
        Handshake.tellAddons(frames, access(), HandshakeTest.recorder(told));
        assertThat(told).hasSize(2);
    }

    /**
     * Checks that a list of addons that is not valid is a bad frame.
     */
    @Test
    void malformedAddonsAreABadFrame() {
        for (var body : List.<Consumer<RegistryFriendlyByteBuf>>of(
                buffer -> buffer.writeVarInt(-1),
                buffer -> buffer.writeVarInt(Hello.MAX_ADDONS + 1),
                buffer -> buffer.writeVarInt(1),
                buffer -> buffer.writeVarInt(1).writeUtf("Not Valid"),
                buffer -> buffer.writeVarInt(1).writeUtf("points").writeByte(1)
        )) {
            assertThatThrownBy(() -> Hello.readIds(frame(FrameKind.ADDONS_OFF, write(body)))).isInstanceOf(BadFrameException.class);
        }
    }

    /**
     * Checks that a client with another protocol version gets no addon messages, also for addons with the same hash,
     * but still counts as a client with Atlantis.
     */
    @Test
    void protocolMismatchEnablesNothing() {
        Trident.add(container("points", Points.class));
        var player = UUID.randomUUID();
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);
        var info = info(Network.PROTOCOL + 1, Map.of("points", AddonSchemas.current().get("points")));

        Handshake.configured(frames, player, info);
        Handshake.login(frames, player);

        assertThat(Handshake.info(player)).isEqualTo(info);
        assertThat(Handshake.info(player).hasAtlantis()).isTrue();
        assertThat(Handshake.info(player).hasAddon("points")).isFalse();
        assertThat(Handshake.enabledAddons(player)).isEmpty();
    }

    /**
     * Checks that the client info stays through a reconfiguration, which logs the player out and in again, and that
     * the newest handshake replaces it without a second entry.
     */
    @Test
    void infoSurvivesAReconfiguration() {
        var player = UUID.randomUUID();
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);
        var first = info(Network.PROTOCOL, Map.of());
        var second = new ClientInfo("10.0.1", Network.PROTOCOL, Map.of());

        Handshake.configured(frames, player, first);
        Handshake.login(frames, player);
        Handshake.logout(player, true);

        assertThat(Handshake.info(player)).isEqualTo(first);

        Handshake.configured(frames, player, second);
        Handshake.login(frames, player);

        assertThat(Handshake.info(player)).isEqualTo(second);
        assertThat(Handshake.players()).isEqualTo(1);
    }

    /**
     * Checks that a logout that is not a reconfiguration forgets the client info.
     */
    @Test
    void logoutForgets() {
        var player = UUID.randomUUID();
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);

        Handshake.configured(frames, player, info(Network.PROTOCOL, Map.of()));
        Handshake.login(frames, player);
        Handshake.logout(player, false);

        assertThat(Handshake.info(player)).isEqualTo(ClientInfo.NONE);
        assertThat(Handshake.players()).isZero();
    }

    /**
     * Checks that a player who disconnects during the configuration leaves nothing behind: on the first join, and
     * during a reconfiguration, after which {@code LOG_OUT} does not fire again.
     */
    @Test
    void aDisconnectDuringTheConfigurationForgets() {
        var player = UUID.randomUUID();
        var joining = new ConnectionFrames(PacketFlow.SERVERBOUND);
        Handshake.configured(joining, player, info(Network.PROTOCOL, Map.of()));
        joining.close();
        Handshake.login(joining, player);

        assertThat(Handshake.players()).isZero();

        var reconfiguring = new ConnectionFrames(PacketFlow.SERVERBOUND);
        Handshake.configured(reconfiguring, player, info(Network.PROTOCOL, Map.of()));
        Handshake.login(reconfiguring, player);
        Handshake.logout(player, true);
        Handshake.configured(reconfiguring, player, info(Network.PROTOCOL, Map.of()));
        reconfiguring.close();

        assertThat(Handshake.info(player)).isEqualTo(ClientInfo.NONE);
        assertThat(Handshake.players()).isZero();
    }

    /**
     * Checks that a player who disconnects during a reconfiguration loses the client info, also when the connection
     * closes before the new handshake starts.
     */
    @Test
    void aDisconnectBeforeTheNewHandshakeForgets() {
        var player = UUID.randomUUID();
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);

        Handshake.configured(frames, player, info(Network.PROTOCOL, Map.of()));
        Handshake.login(frames, player);
        Handshake.logout(player, true);
        frames.close();

        assertThat(Handshake.info(player)).isEqualTo(ClientInfo.NONE);
        assertThat(Handshake.players()).isZero();
    }

    /**
     * Checks that the close of a connection that never logged in, such as one that died in its configuration, keeps
     * the client info of the connection that the same player is online with.
     */
    @Test
    void anotherConnectionOfThePlayerKeepsTheInfo() {
        var player = UUID.randomUUID();
        var zombie = new ConnectionFrames(PacketFlow.SERVERBOUND);
        var live = new ConnectionFrames(PacketFlow.SERVERBOUND);
        var info = new ClientInfo("10.0.1", Network.PROTOCOL, Map.of());

        Handshake.configured(zombie, player, info(Network.PROTOCOL, Map.of()));
        Handshake.configured(live, player, info);
        Handshake.login(live, player);
        zombie.close();

        assertThat(Handshake.info(player)).isEqualTo(info);
        assertThat(Handshake.players()).isEqualTo(1);
    }

    /**
     * Checks that both hello bodies read back as they were written.
     */
    @Test
    void helloBodiesRoundTrip() {
        var request = new Hello.Request(Network.PROTOCOL, "10.0.0", Map.of("points", 3L, "skills", -4L));
        var reply = new Hello.Reply(new ClientInfo("10.0.0", Network.PROTOCOL, Map.of(
                "points", new ClientInfo.AddonInfo("1.2.0", 3L),
                "skills", new ClientInfo.AddonInfo("2.0.0", -4L)
        )));

        assertThat(Hello.Request.read(frame(FrameKind.HELLO_REQUEST, write(request::write)))).isEqualTo(request);
        assertThat(Hello.Reply.read(frame(FrameKind.HELLO, write(reply::write)))).isEqualTo(reply);
    }

    /**
     * Checks that a hello of another protocol version keeps only its protocol and Atlantis versions, and that its
     * rest is not read.
     */
    @Test
    void helloOfAnotherProtocolKeepsOnlyItsVersions() {
        var bytes = write(buffer -> {
            buffer.writeVarInt(Network.PROTOCOL + 1);
            buffer.writeUtf("11.0.0");
            buffer.writeBytes(new byte[] {-1, -1, -1});
        });

        assertThat(Hello.Reply.read(frame(FrameKind.HELLO, bytes)).info()).isEqualTo(new ClientInfo("11.0.0", Network.PROTOCOL + 1, Map.of()));
    }

    /**
     * Checks that a hello that is cut short, has an addon twice, has too many addons, has bytes left, has no Atlantis
     * version, has no valid protocol version, or has an Atlantis version, addon ID or addon version that is not valid,
     * such as one with a line break or one that is too long, is a bad frame.
     */
    @Test
    void malformedHellosAreBadFrames() {
        var valid = write(new Hello.Reply(new ClientInfo("10.0.0", Network.PROTOCOL, Map.of("points", new ClientInfo.AddonInfo("1.0.0", 3L))))::write);
        var twice = write(buffer -> {
            buffer.writeVarInt(Network.PROTOCOL);
            buffer.writeUtf("10.0.0");
            buffer.writeVarInt(2);
            for (var i = 0; i < 2; i++) {
                buffer.writeUtf("points");
                buffer.writeUtf("1.0.0");
                buffer.writeLong(3L);
            }
        });
        var tooMany = write(buffer -> {
            buffer.writeVarInt(Network.PROTOCOL);
            buffer.writeUtf("10.0.0");
            buffer.writeVarInt(Hello.MAX_ADDONS + 1);
        });
        var longer = Arrays.copyOf(valid, valid.length + 1);
        var noVersion = write(buffer -> {
            buffer.writeVarInt(Network.PROTOCOL);
            buffer.writeUtf("");
            buffer.writeVarInt(0);
        });
        var noProtocol = write(buffer -> {
            buffer.writeVarInt(0);
            buffer.writeUtf("10.0.0");
            buffer.writeVarInt(0);
        });

        var invalid = new ArrayList<byte[]>(List.of(Arrays.copyOf(valid, valid.length - 3), twice, tooMany, longer, noVersion, noProtocol, new byte[0]));
        for (var version : List.of("10.0.0\n[Server] forged", "10.0.0 beta", "a".repeat(Hello.MAX_VERSION_LENGTH + 1), "10.0.0\u0007")) {
            invalid.add(rawHello(version, "points", "1.0.0"));
            invalid.add(rawHello("10.0.0", "points", version));
        }

        for (var id : List.of("Points", "-points", "points\n", "p".repeat(Hello.MAX_ID_LENGTH + 1))) {
            invalid.add(rawHello("10.0.0", id, "1.0.0"));
        }

        for (var bytes : invalid) {
            assertThatThrownBy(() -> Hello.Reply.read(frame(FrameKind.HELLO, bytes))).isInstanceOf(BadFrameException.class);
        }
    }

    /**
     * Checks that a writer leaves out an addon whose ID or version cannot be in a hello, and never throws for it.
     */
    @Test
    void writersLeaveOutAddonsThatCannotBeSent() {
        var reply = new Hello.Reply(new ClientInfo("10.0.0", Network.PROTOCOL, Map.of(
                "points", new ClientInfo.AddonInfo("1.0.0", 3L),
                "p".repeat(Hello.MAX_ID_LENGTH + 1), new ClientInfo.AddonInfo("1.0.0", 4L),
                "skills", new ClientInfo.AddonInfo("1.0.0\nforged", 5L)
        )));
        var request = new Hello.Request(Network.PROTOCOL, "10.0.0", Map.of("points", 3L, "Bad", 4L));

        assertThat(Hello.Reply.read(frame(FrameKind.HELLO, write(reply::write))).info().addons()).containsOnlyKeys("points");
        assertThat(Hello.Request.read(frame(FrameKind.HELLO_REQUEST, write(request::write))).addons()).containsOnlyKeys("points");
        assertThat(Hello.isValidVersion(Atlantis.VERSION)).isTrue();
    }

    /**
     * Loads the addons {@code points} and {@code skills}, and logs a player in whose client has both.
     *
     * @param player the UUID of the player
     * @return the frame state of the connection
     */
    private static ConnectionFrames join(UUID player) {
        Trident.add(container("points", Points.class));
        Trident.add(container("skills", Skill.class));
        var frames = new ConnectionFrames(PacketFlow.SERVERBOUND);
        Handshake.recordForTesting(frames, player, info(Network.PROTOCOL, AddonSchemas.current()));
        return frames;
    }

    /**
     * Makes a client that can get frames and records the addons that are off.
     *
     * @param told gets the addons of each frame
     * @return the send to the client
     */
    private static Predicate<List<byte[]>> recorder(List<Set<String>> told) {
        return data -> {
            var frame = FrameReader.read(data.getFirst(), access(), new PartAssembler(PacketFlow.CLIENTBOUND));
            assertThat(frame).isNotNull();
            assertThat(frame.kind()).isEqualTo(FrameKind.ADDONS_OFF);
            return told.add(Hello.readIds(frame));
        };
    }

    /**
     * Writes a hello with one addon, without the checks of the writer.
     *
     * @param atlantisVersion the Atlantis version
     * @param id the ID of the addon
     * @param version the version of the addon
     * @return the bytes of the body
     */
    private static byte[] rawHello(String atlantisVersion, String id, String version) {
        return write(buffer -> {
            buffer.writeVarInt(Network.PROTOCOL);
            buffer.writeUtf(atlantisVersion);
            buffer.writeVarInt(1);
            buffer.writeUtf(id);
            buffer.writeUtf(version);
            buffer.writeLong(3L);
        });
    }

    /**
     * Makes the info of a client.
     *
     * @param protocol the protocol version of the client
     * @param hashes the schema hashes of the addons of the client, by their ID
     * @return the info
     */
    private static ClientInfo info(int protocol, Map<String, Long> hashes) {
        var addons = new HashMap<String, ClientInfo.AddonInfo>();
        hashes.forEach((id, hash) -> addons.put(id, new ClientInfo.AddonInfo("1.0.0", hash)));
        return new ClientInfo("10.0.0", protocol, addons);
    }

    /**
     * Makes a container of a loaded addon whose classes are this test class and its nested classes.
     *
     * @param id the ID of the addon
     * @param messageTypes the message records of the addon
     * @return the container
     */
    private static AddonContainer container(String id, Class<?>... messageTypes) {
        var metadata = AddonMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"1.0.0\"}");
        var names = Arrays.stream(messageTypes).map(Class::getName).collect(Collectors.toSet());
        return new AddonContainer(metadata, List.of(), null, AddonSource.empty(1), CLASSES, Map.of(), names);
    }

    /**
     * Writes a body.
     *
     * @param body writes the body
     * @return the bytes of the body
     */
    private static byte[] write(Consumer<RegistryFriendlyByteBuf> body) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), access());
        body.accept(buffer);
        var bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);
        return bytes;
    }

    /**
     * Wraps a body in a frame.
     *
     * @param kind the kind of the frame
     * @param body the bytes of the body
     * @return the frame
     */
    private static FrameReader.Frame frame(FrameKind kind, byte[] body) {
        return new FrameReader.Frame(kind, kind == FrameKind.HELLO ? PacketFlow.SERVERBOUND : PacketFlow.CLIENTBOUND, new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(body), access()));
    }

    /**
     * @return the built-in registries, which the configuration phase has
     */
    private static RegistryAccess access() {
        return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    /**
     * A message of the addon {@code points}.
     *
     * @param points the points
     */
    record Points(int points) implements AddonMessage {}

    /**
     * A message of the addon {@code skills}.
     *
     * @param name the name of the skill
     */
    record Skill(String name) implements AddonMessage {}
}

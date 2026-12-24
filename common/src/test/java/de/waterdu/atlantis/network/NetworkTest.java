package de.waterdu.atlantis.network;

import de.waterdu.atlantis.client.network.ClientNetwork;
import de.waterdu.atlantis.network.AddonRequestException.Reason;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.Peer;
import de.waterdu.atlantis.network.internal.Requests;
import de.waterdu.atlantis.network.internal.decode.TestWorkRates;
import de.waterdu.atlantis.network.internal.frame.BadFrameException;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameSlot;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link Network} and its dispatcher, {@link MessageRegistry}, fed with frames directly: a client side and a
 * server side, each with a {@link Peer} that passes the frames that it sends to the other side.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class NetworkTest {

    private static final String POINTS = "points";
    private static final String SKILLS = "skills";

    private final List<String> calls = new ArrayList<>();
    private ServerPlayer player;
    private TestPeer server;
    private TestPeer client;

    /**
     * Loads the addons {@value #POINTS} and {@value #SKILLS} with their message records, and connects a client side to
     * a server side. The messages of both addons are on for both sides.
     */
    @BeforeEach
    void connect() {
        NetworkTest.load(POINTS, Ping.class, Score.class, Ask.class, Slow.class, Sell.class, Raw.class);
        NetworkTest.load(SKILLS, Skill.class);
        this.player = mock(ServerPlayer.class);
        when(this.player.getUUID()).thenReturn(UUID.randomUUID());
        this.server = new TestPeer("player", new ConnectionFrames(PacketFlow.SERVERBOUND));
        this.client = new TestPeer("the server", new FrameSlot().get(PacketFlow.CLIENTBOUND));
        this.client.onSend = frame -> MessageRegistry.receiveOnServer(this.player, this.server.connection, frame, this.server);
        this.server.onSend = frame -> MessageRegistry.receiveOnClient(this.client, this.client.connection, frame);
        MessageRegistry.installClient(() -> this.client);
    }

    /**
     * Removes the addons that the test loaded.
     */
    @AfterEach
    void unload() {
        Trident.resetForTesting();
    }

    /**
     * Checks that the server handler of a message gets the player and the message that the client sent.
     */
    @Test
    void serverHandlerGetsTheMessage() {
        var got = new ArrayList<Object>();
        AddonOwnership.runAs(POINTS, () -> Network.onServer(Ping.class, (player, ping) -> got.add(List.of(player, ping))));

        var sent = Network.toServer(new Ping(7, "hello"));

        assertThat(sent).isTrue();
        assertThat(got).containsExactly(List.of(this.player, new Ping(7, "hello")));
    }

    /**
     * Checks that the server and client handlers run as the addon that registered them.
     */
    @Test
    void handlerRunsAsItsAddon() {
        AddonOwnership.runAs(POINTS, () -> {
            Network.onServer(Ping.class, (player, ping) -> this.calls.add("server " + AddonOwnership.callerAddon()));
            Network.onClient(Ping.class, ping -> this.calls.add("client " + AddonOwnership.callerAddon()));
        });

        Network.toServer(new Ping(1, ""));
        this.server.send(MessageRegistry.write(FrameKind.MESSAGE, 0, MessageRegistry.type(Ping.class), new Ping(2, ""), access(), PacketFlow.CLIENTBOUND));

        assertThat(this.calls).containsExactly("server " + POINTS, "client " + POINTS);
    }

    /**
     * Checks that a message with an ID that its addon does not have is a bad frame, which {@code Frames} counts, and
     * that its handler is not called. A known message whose addon has no handler for it is dropped without counting.
     */
    @Test
    void unknownIdIsDroppedAndCounted() {
        AddonOwnership.runAs(POINTS, () -> Network.onServer(Ping.class, (player, ping) -> this.calls.add("ping")));
        var unknown = new Unknown(POINTS + ":nope");

        assertThatThrownBy(() -> this.receiveOnServer(FrameKind.MESSAGE, unknown.write())).isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> this.receiveOnServer(FrameKind.MESSAGE, new Unknown("nope").write())).isInstanceOf(BadFrameException.class);

        MessageRegistry.removeServerHandler(Ping.class);
        this.receiveOnServer(FrameKind.MESSAGE, MessageRegistry.write(FrameKind.MESSAGE, 0, MessageRegistry.type(Ping.class), new Ping(1, ""), access(), PacketFlow.SERVERBOUND));

        assertThat(this.calls).isEmpty();
    }

    /**
     * Checks that a message of an addon whose messages are off for the client is a bad frame, and that its handler is
     * not called. The client also does not send it.
     */
    @Test
    void messageOfADisabledAddonIsDropped() {
        AddonOwnership.runAs(POINTS, () -> Network.onServer(Ping.class, (player, ping) -> this.calls.add("ping")));
        this.server.enabled = Set.of(SKILLS);
        this.server.advertised = Set.of(SKILLS);
        var frames = MessageRegistry.write(FrameKind.MESSAGE, 0, MessageRegistry.type(Ping.class), new Ping(1, ""), access(), PacketFlow.SERVERBOUND);

        assertThatThrownBy(() -> this.receiveOnServer(FrameKind.MESSAGE, frames)).isInstanceOf(BadFrameException.class);

        this.client.enabled = Set.of(SKILLS);

        assertThat(Network.toServer(new Ping(1, ""))).isFalse();
        assertThat(this.calls).isEmpty();
    }

    /**
     * Checks that a request gets the reply that its handler returns, and that the reply type is found through an
     * interface between the record and {@link AddonRequest}.
     */
    @Test
    void requestGetsItsReply() throws Exception {
        AddonOwnership.runAs(POINTS, () -> {
            Network.onRequest(Score.class, (player, score) -> score.name().length());
            Network.onRequest(Ask.class, (player, ask) -> List.of(ask.question(), "yes"));
        });

        var score = Network.request(new Score("Water"));
        var ask = Network.request(new Ask("ok?"));

        assertThat(score.get()).isEqualTo(5);
        assertThat(ask.get()).containsExactly("ok?", "yes");
        assertThat(MessageRegistry.replyType(Ask.class).getTypeName()).isEqualTo("java.util.List<java.lang.String>");
    }

    /**
     * Checks the reason of each failure that the server sends: the reason that the handler gives, that no handler ran, or
     * that a handler ran and possibly did its work. A handler with a raw type can still give a reply of another type.
     */
    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void aFailedReplyTellsIfTheRequestWasHandled() {
        assertThat(NetworkTest.reason(Network.request(new Score("no handler")))).isEqualTo(Reason.NOT_HANDLED);

        AddonOwnership.runAs(POINTS, () -> {
            Network.onRequest(Score.class, (player, score) -> switch (score.name()) {
                case "refused" -> throw new AddonRequestException("You have no points yet.");
                case "busy" -> throw new AddonRequestException("Try again later.", Reason.NOT_HANDLED);
                case "null" -> null;
                default -> throw new IllegalStateException("after the payment");
            });
            BiFunction wrongType = (player, ask) -> 5;
            Network.onRequest(Ask.class, wrongType);
            Network.onRequestAsync(Slow.class, (player, slow) -> CompletableFuture.failedFuture(new AddonRequestException("The bank did not answer.", Reason.UNKNOWN)));
        });

        assertThat(NetworkTest.reason(Network.request(new Score("refused")))).isEqualTo(Reason.REFUSED);
        assertThat(NetworkTest.reason(Network.request(new Score("busy")))).isEqualTo(Reason.NOT_HANDLED);
        assertThat(NetworkTest.reason(Network.request(new Score("null")))).isEqualTo(Reason.UNKNOWN);
        assertThat(NetworkTest.reason(Network.request(new Slow()))).isEqualTo(Reason.UNKNOWN);
        assertThat(NetworkTest.reason(Network.request(new Ask("wrong type")))).isEqualTo(Reason.UNKNOWN);
        assertThat(NetworkTest.reason(Network.request(new Score("fault")))).isEqualTo(Reason.UNKNOWN);

        this.server.enabled = Set.of(SKILLS);

        assertThat(NetworkTest.reason(Network.request(new Score("off")))).isEqualTo(Reason.NOT_HANDLED);
    }

    /**
     * Checks the reason of a request that this client could not send, that is {@link Reason#NOT_HANDLED}, and of one
     * whose reply never came, that is {@link Reason#UNKNOWN}: after a timeout, a reconfiguration, a disconnect and an
     * unload of its addon.
     */
    @Test
    void aRequestWithoutAReplyTellsIfItWasSent() {
        var later = new CompletableFuture<Integer>();
        AddonOwnership.runAs(POINTS, () -> Network.onRequestAsync(Slow.class, (player, slow) -> later));

        this.client.sends = false;
        assertThat(NetworkTest.reason(Network.request(new Slow()))).isEqualTo(Reason.NOT_HANDLED);
        this.client.sends = true;

        var reconfigured = Network.request(new Slow());
        ClientNetwork.onConfigurationStart(TestConnections.of(this.client.connection));
        assertThat(NetworkTest.reason(reconfigured)).isEqualTo(Reason.UNKNOWN);

        var timedOut = Network.request(new Slow());
        Requests.expireAll(System.nanoTime() + Requests.TIMEOUT.plusSeconds(1).toNanos());
        assertThat(NetworkTest.reason(timedOut)).isEqualTo(Reason.UNKNOWN);

        var unloaded = Network.request(new Slow());
        Requests.failAddon(POINTS);
        assertThat(NetworkTest.reason(unloaded)).isEqualTo(Reason.UNKNOWN);

        var closed = Network.request(new Slow());
        Requests.resetForTesting();
        assertThat(NetworkTest.reason(closed)).isEqualTo(Reason.UNKNOWN);
        assertThat(NetworkTest.reason(Network.request(new Slow()))).isEqualTo(Reason.NOT_HANDLED);

        this.client.enabled = Set.of(SKILLS);
        assertThat(NetworkTest.reason(Network.request(new Slow()))).isEqualTo(Reason.NOT_HANDLED);
    }

    /**
     * Checks that a client can tell a message that is refused for now, because of the rate, from one that the server
     * never takes: the server does not have the addon, or this client is not in the game.
     */
    @Test
    void aClientTellsLaterFromNever() {
        this.client.sends = false;

        assertThat(Network.toServer(new Ping(1, ""))).isFalse();
        assertThat(Network.serverHasAddon(POINTS)).isTrue();

        this.client.enabled = Set.of(SKILLS);

        assertThat(Network.toServer(new Ping(1, ""))).isFalse();
        assertThat(Network.serverHasAddon(POINTS)).isFalse();

        MessageRegistry.installClient(() -> null);

        assertThat(Network.serverHasAddon(SKILLS)).isFalse();
    }

    /**
     * Checks that the server does not have the addon for a client whose connection closed, although the player is still
     * there until the client handles the disconnection. A client that reads a synced value after a failed request asks this.
     */
    @Test
    void aClosedConnectionHasNoAddon() {
        assertThat(Network.serverHasAddon(POINTS)).isTrue();

        this.client.accepting = false;

        assertThat(Network.serverHasAddon(POINTS)).isFalse();
    }

    /**
     * Checks that a request handler can return a future, and that the reply goes when the future completes.
     */
    @Test
    void requestReplyAsAFuture() throws Exception {
        var later = new CompletableFuture<Integer>();
        AddonOwnership.runAs(POINTS, () -> Network.onRequestAsync(Slow.class, (player, slow) -> later));

        var reply = Network.request(new Slow());

        assertThat(reply).isNotDone();

        later.complete(42);

        assertThat(reply.get()).isEqualTo(42);
    }

    /**
     * Checks that an exception of a request handler fails the future of the client with a message that names only the
     * request, so that no detail of the server reaches the client, and that it does not count against the client, also
     * when it is an {@link IndexOutOfBoundsException}. Only an {@link AddonRequestException} gives its message, also
     * when the stage of the handler fails with it.
     */
    @Test
    void handlerExceptionFailsTheRequest() {
        var later = new CompletableFuture<Integer>();
        AddonOwnership.runAs(POINTS, () -> {
            Network.onRequest(Score.class, (player, score) -> {
                throw new IllegalStateException("jdbc:mysql://db.internal/points?password=secret");
            });
            Network.onRequest(Ask.class, (player, ask) -> {
                throw new AddonRequestException("You have no points yet.");
            });
            Network.onRequestAsync(Slow.class, (player, slow) -> later);
        });

        var score = Network.request(new Score("Water"));
        var ask = Network.request(new Ask("ok?"));
        var slow = Network.request(new Slow());
        later.completeExceptionally(new AddonRequestException("Try again later."));

        assertThatThrownBy(score::get).isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(AddonRequestException.class)
                .hasMessage("The handler of points:score failed");
        assertThatThrownBy(ask::get).cause().isInstanceOf(AddonRequestException.class).hasMessage("You have no points yet.");
        assertThatThrownBy(slow::get).cause().isInstanceOf(AddonRequestException.class).hasMessage("Try again later.");
        assertThat(this.server.connection.badFrames().count()).isZero();
        assertThat(this.server.connection.handlerFaults().logged()).isEqualTo(1);
    }

    /**
     * Checks that an exception of a client handler is a fault of its addon: the dispatch does not throw, it is logged,
     * and it does not count against the server.
     */
    @Test
    void exceptionOfAClientHandlerIsAFault() {
        AddonOwnership.runAs(POINTS, () -> Network.onClient(Ping.class, ping -> {
            throw new IllegalStateException("client " + ping.number());
        }));

        try (var log = LogCapture.atlantis()) {
            this.server.send(MessageRegistry.write(FrameKind.MESSAGE, 0, MessageRegistry.type(Ping.class), new Ping(2, ""), access(), PacketFlow.CLIENTBOUND));

            assertThat(log.events(Level.WARN)).hasSize(1);
            assertThat(log.events(Level.WARN).getFirst().getThrown()).hasMessage("client 2");
        }

        assertThat(this.client.connection.handlerFaults().logged()).isEqualTo(1);
        assertThat(this.client.connection.badFrames().count()).isZero();
    }

    /**
     * Checks that an {@link AddonRequestException} is a reason only in a request handler. A message handler has nobody
     * to give a reason to, so there it is a fault that is logged.
     */
    @Test
    void requestExceptionOfAMessageHandlerIsLogged() {
        AddonOwnership.runAs(POINTS, () -> {
            Network.onServer(Ping.class, (player, ping) -> {
                throw new AddonRequestException("not a request");
            });
            Network.onRequest(Score.class, (player, score) -> {
                throw new AddonRequestException("You have no points yet.");
            });
        });

        Network.request(new Score("Water"));
        assertThat(this.server.connection.handlerFaults().logged()).isZero();

        Network.toServer(new Ping(1, ""));
        assertThat(this.server.connection.handlerFaults().logged()).isEqualTo(1);
    }

    /**
     * Checks that a request that a handler did not answer within the timeout is forgotten, so that its late answer
     * sends nothing.
     */
    @Test
    void anAnswerAfterTheTimeoutSendsNothing() {
        var later = new CompletableFuture<Integer>();
        AddonOwnership.runAs(POINTS, () -> Network.onRequestAsync(Slow.class, (player, slow) -> later));
        var replies = new AtomicInteger();
        this.server.onSend = frame -> replies.incrementAndGet();
        Network.request(new Slow());

        MessageRegistry.expireWaiting(System.nanoTime() + Requests.TIMEOUT.plusSeconds(1).toNanos());
        later.complete(1);

        assertThat(replies).hasValue(0);
    }

    /**
     * Checks that a checked exception that a handler throws without declaring it, as Kotlin code can, and an error
     * other than a {@link VirtualMachineError}, are faults of the handler: the dispatch does not throw, the request
     * fails at once, and nothing counts against the client.
     */
    @Test
    void checkedExceptionOfAHandlerIsAFault() {
        AddonOwnership.runAs(POINTS, () -> {
            Network.onServer(Ping.class, (player, ping) -> NetworkTest.sneakyThrow(new IOException("disk")));
            Network.onRequest(Score.class, (player, score) -> {
                NetworkTest.sneakyThrow(new SQLException("db"));
                return 1;
            });
            Network.onRequest(Ask.class, (player, ask) -> {
                throw new ServiceConfigurationError("no service");
            });
        });

        Network.toServer(new Ping(1, ""));
        var score = Network.request(new Score("Water"));
        var ask = Network.request(new Ask("ok?"));

        assertThatThrownBy(score::get).cause().isInstanceOf(AddonRequestException.class).hasMessage("The handler of points:score failed");
        assertThatThrownBy(ask::get).cause().isInstanceOf(AddonRequestException.class).hasMessage("The handler of points:ask failed");
        assertThat(this.server.connection.badFrames().count()).isZero();
    }

    /**
     * Checks that a fault of a handler that the once-a-minute limit keeps from the warn level is still logged, at the
     * debug level, in one line without its stack.
     */
    @Test
    void suppressedFaultsAreLoggedAtDebug() {
        AddonOwnership.runAs(POINTS, () -> Network.onServer(Ping.class, (player, ping) -> {
            throw new IllegalStateException("fault " + ping.number());
        }));
        var level = LogManager.getLogger("Atlantis").getLevel();
        Configurator.setLevel("Atlantis", Level.DEBUG);
        try (var log = LogCapture.atlantis()) {
            for (var i = 1; i <= 3; i++) {
                Network.toServer(new Ping(i, ""));
            }

            var warn = log.events(Level.WARN);
            var debug = log.events(Level.DEBUG).stream()
                    .filter(event -> event.getMessage().getFormattedMessage().contains("The server handler of points:ping failed"))
                    .toList();

            assertThat(warn).hasSize(1);
            assertThat(warn.getFirst().getThrown()).hasMessage("fault 1");
            assertThat(debug).hasSize(2);
            assertThat(debug).allMatch(event -> event.getThrown() == null);
            assertThat(debug.getLast().getMessage().getFormattedMessage()).contains("IllegalStateException: fault 3");
        } finally {
            Configurator.setLevel("Atlantis", level);
        }
    }

    /**
     * Checks that after an unload of an addon that the handshake advertised to the client, the messages of the client
     * for it are dropped without counting, and its requests fail at once with a reply.
     */
    @Test
    void unloadKeepsAnHonestClient() {
        AddonOwnership.runAs(POINTS, () -> {
            Network.onServer(Ping.class, (player, ping) -> this.calls.add("ping"));
            Network.onRequest(Score.class, (player, score) -> 1);
        });
        var sent = new ArrayList<FrameReader.Frame>();
        var forward = this.client.onSend;
        this.client.onSend = sent::add;
        Network.toServer(new Ping(1, ""));
        var reply = Network.request(new Score("Water"));
        this.client.onSend = forward;

        this.server.enabled = Set.of(SKILLS);
        sent.forEach(forward);

        assertThatThrownBy(reply::get).cause().isInstanceOf(AddonRequestException.class).hasMessage("The messages of addon points are off for this client");
        assertThat(this.calls).isEmpty();
        assertThat(this.server.connection.badFrames().count()).isZero();
    }

    /**
     * Checks that a message or request that comes while the game listener of the player does not accept messages, such
     * as between {@code switchToConfig} and the acknowledgement of the client, runs no handler, gets no reply and is
     * not counted as a bad frame, as vanilla drops the packets of the game then. The request fails as soon as the
     * configuration starts on the client, not after the timeout.
     */
    @Test
    void aFrameWhileTheListenerDoesNotAcceptMessagesIsDropped() {
        AddonOwnership.runAs(POINTS, () -> {
            Network.onServer(Ping.class, (player, ping) -> this.calls.add("ping"));
            Network.onRequest(Score.class, (player, score) -> {
                this.calls.add("score");
                return 1;
            });
        });
        this.server.accepting = false;

        var sent = Network.toServer(new Ping(1, ""));
        var reply = Network.request(new Score("Water"));

        assertThat(sent).isTrue();
        assertThat(this.calls).isEmpty();
        assertThat(reply).isNotDone();
        assertThat(this.server.connection.badFrames().count()).isZero();

        ClientNetwork.onConfigurationStart(TestConnections.of(this.client.connection));

        assertThat(reply).isCompletedExceptionally();
        assertThatThrownBy(reply::get).cause().isInstanceOf(AddonRequestException.class).hasMessageContaining("reconfigured");
    }

    /**
     * Checks that the start of a configuration fails each request that waits, that a reply to one of them that comes
     * after the new login is dropped, and that a request after the new login gets its own reply.
     */
    @Test
    void aRequestAfterAReconfigurationGetsItsOwnReply() throws Exception {
        var stages = new ArrayList<CompletableFuture<Integer>>();
        AddonOwnership.runAs(POINTS, () -> Network.onRequestAsync(Slow.class, (player, slow) -> {
            var stage = new CompletableFuture<Integer>();
            stages.add(stage);
            return stage;
        }));
        var before = Network.request(new Slow());

        ClientNetwork.onConfigurationStart(TestConnections.of(this.client.connection));

        assertThat(before).isCompletedExceptionally();

        var after = Network.request(new Slow());
        stages.getFirst().complete(1);

        assertThat(after).isNotDone();

        stages.getLast().complete(2);

        assertThat(after.get()).isEqualTo(2);
        assertThat(this.client.connection.badFrames().count()).isZero();
    }

    /**
     * Checks that a request past {@link MessageRegistry#MAX_WAITING} requests that a handler answers later gets a
     * failed reply at once and runs no handler, so that the client can send it again, and that a later request runs
     * when the others got their replies.
     */
    @Test
    void waitingRequestsHaveACap() {
        var later = new CompletableFuture<Integer>();
        AddonOwnership.runAs(POINTS, () -> {
            Network.onRequestAsync(Slow.class, (player, slow) -> {
                this.calls.add("slow");
                return later;
            });
            Network.onRequest(Score.class, (player, score) -> {
                this.calls.add("score");
                return 1;
            });
        });
        var replies = new ArrayList<CompletableFuture<Integer>>();
        for (var i = 0; i <= MessageRegistry.MAX_WAITING; i++) {
            replies.add(Network.request(new Slow()));
        }

        assertThat(replies.subList(0, MessageRegistry.MAX_WAITING)).allMatch(reply -> !reply.isDone());
        assertThat(NetworkTest.reason(replies.getLast())).isEqualTo(Reason.NOT_HANDLED);
        assertThat(replies.getLast().exceptionNow()).hasMessageContaining("too many requests");
        assertThat(NetworkTest.reason(Network.request(new Score("Water")))).isEqualTo(Reason.NOT_HANDLED);
        assertThat(this.calls).hasSize(MessageRegistry.MAX_WAITING).containsOnly("slow");

        later.complete(5);

        assertThat(replies.getFirst()).isCompletedWithValue(5);
        assertThat(Network.request(new Score("Water"))).isCompletedWithValue(1);
    }

    /**
     * Checks that a request of a player who used its decode time gets {@link Reason#NOT_HANDLED} with the wait, runs no
     * handler and is no bad frame, and that the log gets one line with the player, the message and the settings for it and
     * a message after it.
     */
    @Test
    void aRequestAboveTheDecodeTimeIsNotHandled() {
        AddonOwnership.runAs(POINTS, () -> {
            Network.onRequest(Score.class, (player, score) -> {
                this.calls.add("score");
                return 1;
            });
            Network.onServer(Ping.class, (player, ping) -> this.calls.add("ping"));
        });
        TestWorkRates.useUp(this.server.connection, this.player.getUUID());

        try (var log = LogCapture.atlantis()) {
            var reply = Network.request(new Score("Water"));
            Network.toServer(new Ping(1, "a"));

            assertThat(NetworkTest.reason(reply)).isEqualTo(Reason.NOT_HANDLED);
            assertThat(reply.exceptionNow()).hasMessageContaining("takes the next one in").hasMessageContaining("seconds");
            assertThat(this.calls).isEmpty();
            assertThat(this.server.connection.badFrames().count()).isZero();
            assertThat(log.events(Level.WARN)).hasSize(1);
            assertThat(log.events(Level.WARN).getFirst().getMessage().getFormattedMessage())
                .contains("points:score", "from player", "network_decode_millis_per_second", "network_decode_burst_millis");
        }
    }

    /**
     * Checks that a request with more item stacks than one message can hold gets {@link Reason#NOT_HANDLED} with the limit,
     * runs no handler and is no bad frame, that the log gets one line with the player and the message, and that a request
     * with the most stacks works.
     */
    @Test
    void aRequestWithTooManyStacksIsNotHandled() throws Exception {
        AddonOwnership.runAs(POINTS, () -> Network.onRequest(Sell.class, (player, sell) -> {
            this.calls.add("sell");
            return sell.stacks().size();
        }));

        try (var log = LogCapture.atlantis()) {
            var reply = Network.request(new Sell(Collections.nCopies(257, new ItemStack(Items.STONE))));

            assertThat(NetworkTest.reason(reply)).isEqualTo(Reason.NOT_HANDLED);
            assertThat(reply.exceptionNow()).hasMessage("The message has more than 256 item stacks. Send them in more than one message.");
            assertThat(this.calls).isEmpty();
            assertThat(this.server.connection.badFrames().count()).isZero();
            assertThat(log.events(Level.WARN)).hasSize(1);
            assertThat(log.events(Level.WARN).getFirst().getMessage().getFormattedMessage())
                .contains("points:sell", "from player", "more than 256 item stacks", "No setting changes this limit");
        }

        assertThat(Network.request(new Sell(Collections.nCopies(256, new ItemStack(Items.STONE)))).get()).isEqualTo(256);
    }

    /**
     * Checks that a request whose reply does not come within the timeout fails with "timed out", and not before.
     */
    @Test
    void requestTimesOut() {
        this.client.onSend = frame -> {};
        var reply = Network.request(new Score("Water"));
        var requests = this.client.connection.attached(Requests.class);

        assertThat(requests).isNotNull();
        assertThat(requests.expire(System.nanoTime())).isZero();
        assertThat(reply).isNotDone();
        assertThat(requests.expire(System.nanoTime() + Requests.TIMEOUT.plus(Duration.ofSeconds(1)).toNanos())).isEqualTo(1);
        assertThatThrownBy(reply::get).cause().isInstanceOf(AddonRequestException.class).hasMessageContaining("timed out");
    }

    /**
     * Checks that a disconnect fails every request that waits at once, and that a request after the disconnect fails at
     * once too.
     */
    @Test
    void disconnectFailsPendingRequests() {
        this.client.onSend = frame -> {};
        var slot = new FrameSlot();
        this.client.connection = slot.get(PacketFlow.CLIENTBOUND);
        var first = Network.request(new Score("a"));
        var second = Network.request(new Ask("b"));

        slot.drop();

        assertThatThrownBy(first::get).cause().isInstanceOf(AddonRequestException.class).hasMessageContaining("closed");
        assertThatThrownBy(second::get).cause().isInstanceOf(AddonRequestException.class).hasMessageContaining("closed");

        var late = new Requests(() -> true, Runnable::run);
        late.close();
        var future = new CompletableFuture<Object>();

        assertThat(late.add(new Requests.Pending(POINTS, "points:score", MessageRegistry.type(Score.class).reply(), future, System.nanoTime()))).isZero();
        assertThat(future).isCompletedExceptionally();
    }

    /**
     * Checks that the teardown of an addon removes its handlers, fails its requests that wait for a reply, and leaves
     * the handlers of other addons.
     */
    @Test
    void teardownRemovesHandlersAndFailsRequests() {
        this.client.onSend = frame -> {};
        AddonOwnership.runAs(POINTS, () -> {
            Network.onServer(Ping.class, (player, ping) -> {});
            Network.onClient(Ping.class, ping -> {});
            Network.onRequest(Score.class, (player, score) -> 1);
        });
        AddonOwnership.runAs(SKILLS, () -> Network.onServer(Skill.class, (player, skill) -> {}));
        var reply = Network.request(new Score("Water"));

        assertThat(AddonRegistries.ownedRegistrations(POINTS)).containsEntry(AddonRegistries.MESSAGES, 3);

        var removed = AddonRegistries.teardownRegistries(POINTS);

        assertThat(removed).containsEntry(AddonRegistries.MESSAGES, 3);
        assertThat(AddonRegistries.ownedRegistrations(POINTS)).containsEntry(AddonRegistries.MESSAGES, 0);
        assertThat(AddonRegistries.ownedRegistrations(SKILLS)).containsEntry(AddonRegistries.MESSAGES, 1);
        assertThatThrownBy(reply::get).cause().isInstanceOf(AddonRequestException.class).hasMessage("Addon points was unloaded");
    }

    /**
     * Checks that a server teardown fails a request whose handler did not answer yet, that the reply says that the
     * handler possibly did its work, and that a later answer sends nothing.
     */
    @Test
    void teardownFailsARequestThatWaitsOnTheServer() {
        var later = new CompletableFuture<Integer>();
        AddonOwnership.runAs(POINTS, () -> Network.onRequestAsync(Slow.class, (player, slow) -> later));
        var replies = new AtomicInteger();
        var statuses = new ArrayList<Byte>();
        var forward = this.server.onSend;
        this.server.onSend = frame -> {
            replies.incrementAndGet();
            statuses.add(frame.body().getByte(frame.body().readerIndex() + 1));
            forward.accept(frame);
        };
        var reply = Network.request(new Slow());

        MessageRegistry.removeAddon(POINTS);
        later.complete(1);

        assertThatThrownBy(reply::get).cause().isInstanceOf(AddonRequestException.class).hasMessage("Addon points was unloaded");
        assertThat(replies).hasValue(1);
        assertThat(statuses).containsExactly(MessageRegistry.REPLY_UNKNOWN);
    }

    /**
     * Checks that an addon cannot handle a message type of another addon, that a type outside any addon is refused, and
     * that a request cannot be handled as a message or the other way round.
     */
    @Test
    void typeOfAnotherAddonIsRefused() {
        assertThatThrownBy(() -> AddonOwnership.runAs(SKILLS, () -> Network.onServer(Ping.class, (player, ping) -> {})))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Addon skills cannot handle");
        assertThatThrownBy(() -> Network.onClient(Ping.class, ping -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No addon cannot handle");
        assertThatThrownBy(() -> AddonOwnership.runAs(POINTS, () -> Network.onServer(Outside.class, (player, outside) -> {})))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a class of a loaded addon");
        assertThatThrownBy(() -> AddonOwnership.runAs(POINTS, () -> MessageRegistry.onServer(Score.class, (player, score) -> null, false)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Network.toServer(new Score("Water")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that a request record that uses {@link AddonRequest} as a raw type is refused.
     */
    @Test
    void rawRequestIsRefused() {
        assertThatThrownBy(() -> AddonOwnership.runAs(POINTS, () -> MessageRegistry.onServer(Raw.class, (player, raw) -> 1, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must give the type of its reply");
    }

    /**
     * Checks that a second handler for one type replaces the first.
     */
    @Test
    void aSecondHandlerReplacesTheFirst() {
        AddonOwnership.runAs(POINTS, () -> {
            Network.onServer(Ping.class, (player, ping) -> this.calls.add("first"));
            Network.onServer(Ping.class, (player, ping) -> this.calls.add("second"));
        });

        Network.toServer(new Ping(1, ""));

        assertThat(this.calls).containsExactly("second");
        assertThat(MessageRegistry.countOwnedBy(POINTS)).isEqualTo(1);
    }

    /**
     * Gives the reason of a request that failed.
     *
     * @param reply the future of the reply
     * @return the reason
     */
    private static Reason reason(CompletableFuture<?> reply) {
        assertThat(reply).isCompletedExceptionally();
        return ((AddonRequestException) reply.exceptionNow()).reason();
    }

    /**
     * Throws a throwable without declaring it, as Kotlin code and some libraries do with checked exceptions.
     *
     * @param error the throwable
     * @param <E> the type that the compiler sees
     * @throws E always
     */
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable error) throws E {
        throw (E) error;
    }

    /**
     * Feeds frames to the server side.
     *
     * @param kind the kind that the frames must have
     * @param frames the data of the frames
     */
    private void receiveOnServer(FrameKind kind, List<byte[]> frames) {
        for (var data : frames) {
            var frame = FrameReader.read(data, access(), this.server.connection.parts());
            if (frame != null) {
                assertThat(frame.kind()).isEqualTo(kind);
                MessageRegistry.receiveOnServer(this.player, this.server.connection, frame, this.server);
            }
        }
    }

    /**
     * Adds an addon with message records to Trident, and makes it the owner of the records.
     *
     * @param id the ID of the addon
     * @param messageTypes the message records of the addon
     */
    private static void load(String id, Class<?>... messageTypes) {
        var names = Arrays.stream(messageTypes).map(Class::getName).collect(Collectors.toSet());
        var metadata = AddonMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"1.0.0\"}");
        Trident.add(new AddonContainer(metadata, List.of(), null, AddonSource.empty(1), names, Map.of(), names));
        AddonOwnership.register(id, names);
    }

    /**
     * @return the registries of the test connections
     */
    private static RegistryAccess access() {
        return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    /**
     * A message of {@value #POINTS}.
     *
     * @param number a number
     * @param text a text
     */
    record Ping(int number, String text) implements AddonMessage {}

    /**
     * A request of {@value #POINTS} whose reply is a number.
     *
     * @param name a name
     */
    record Score(String name) implements AddonRequest<Integer> {}

    /**
     * A request type whose reply is a list.
     *
     * @param <X> the type of the elements of the reply
     */
    interface Question<X> extends AddonRequest<List<X>> {}

    /**
     * A request of {@value #POINTS} that gets its reply type through {@link Question}.
     *
     * @param question the question
     */
    record Ask(String question) implements Question<String> {}

    /**
     * A request of {@value #POINTS} whose handler answers later.
     */
    record Slow() implements AddonRequest<Integer> {}

    /**
     * A request of {@value #POINTS} with item stacks.
     *
     * @param stacks the stacks
     */
    record Sell(List<ItemStack> stacks) implements AddonRequest<Integer> {}

    /**
     * A request of {@value #POINTS} that does not give its reply type.
     */
    @SuppressWarnings("rawtypes")
    record Raw() implements AddonRequest {}

    /**
     * A message of {@value #SKILLS}.
     *
     * @param level a level
     */
    record Skill(int level) implements AddonMessage {}

    /**
     * A message record that no addon owns.
     */
    record Outside() implements AddonMessage {}

    /**
     * Writes a message frame with any ID and an empty record.
     *
     * @param id the message ID
     */
    private record Unknown(String id) {

        /**
         * @return the data of the frame
         */
        List<byte[]> write() {
            return FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeUtf(this.id), access(), PacketFlow.SERVERBOUND);
        }
    }

    /**
     * One side of a test connection. Its sends go to the other side at once, and its tasks run at once.
     */
    private static final class TestPeer implements Peer {

        private final String name;
        private ConnectionFrames connection;
        private Set<String> enabled = Set.of(POINTS, SKILLS);
        private Set<String> advertised = Set.of(POINTS, SKILLS);
        private boolean accepting = true;
        private boolean sends = true;
        private Consumer<FrameReader.Frame> onSend = frame -> {};

        /**
         * Creates a side.
         *
         * @param name the name of the side
         * @param connection the frame state of the side
         */
        TestPeer(String name, @Nullable ConnectionFrames connection) {
            this.name = name;
            this.connection = connection;
        }

        /**
         * @return the name of the side
         */
        @Override
        public String name() {
            return this.name;
        }

        /**
         * @param addonId the ID of an addon
         * @return {@code true} if the addon is in the enabled set
         */
        @Override
        public boolean isEnabled(String addonId) {
            return this.enabled.contains(addonId);
        }

        /**
         * @param addonId the ID of an addon
         * @return {@code true} if the addon is in the set of the addons that the handshake advertised
         */
        @Override
        public boolean wasAdvertised(String addonId) {
            return this.advertised.contains(addonId);
        }

        /**
         * @return the registries of the test connections
         */
        @Override
        public RegistryAccess registryAccess() {
            return access();
        }

        /**
         * Reads the frames with the assembler of the other direction, and passes each whole frame on.
         *
         * @param frames the data of the frames
         * @return {@code true}, or {@code false} if the side cannot send, such as above the rate
         */
        @Override
        public boolean send(List<byte[]> frames) {
            if (!this.sends) {
                return false;
            }

            var flow = this.connection.receiving() == PacketFlow.SERVERBOUND ? PacketFlow.CLIENTBOUND : PacketFlow.SERVERBOUND;
            var parts = new ConnectionFrames(flow).parts();
            for (var data : frames) {
                var frame = FrameReader.read(data, access(), parts);
                if (frame != null) {
                    this.onSend.accept(frame);
                }
            }
            return true;
        }

        /**
         * @param task the task to run at once
         */
        @Override
        public void execute(Runnable task) {
            task.run();
        }

        /**
         * @return {@code true} while the side accepts messages, until its frame state closes
         */
        @Override
        public boolean isConnected() {
            return this.accepting && !this.connection.closed();
        }

        /**
         * @return the frame state of the side
         */
        @Override
        public @Nullable ConnectionFrames frames() {
            return this.connection;
        }

        /**
         * @return a table whose tasks run at once
         */
        @Override
        public Requests newRequests() {
            var state = this.connection;
            return new Requests(() -> !state.closed(), Runnable::run);
        }
    }
}

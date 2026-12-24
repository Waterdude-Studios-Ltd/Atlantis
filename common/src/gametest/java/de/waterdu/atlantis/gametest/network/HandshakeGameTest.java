package de.waterdu.atlantis.gametest.network;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestLog;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.gametest.trident.EarlyMixinGameTest;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.BadFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import net.minecraft.Util;
import net.minecraft.core.UUIDUtil;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.custom.BrandPayload;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tests the handshake of the {@code atlantis:main} channel in the configuration phase: a real configuration listener
 * of the running loader, played by a {@link ConfigurationScript} for each pair of a server and a client that the
 * loader can have. A NeoForge client on a NeoForge server is left to the manual checks, because NeoForge's own
 * negotiation is internal.
 */
public final class HandshakeGameTest {

    private static final Duration SHORT_TIMEOUT = Duration.ofMillis(1);

    private static final String RUNTIME_DIMENSION_TYPES = "de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes";

    private static final int SECOND_LOGIN_TIMEOUT = 100000;

    private static final int EVICTION_TICKS = 20;

    private static final int GAP_TICKS = 5;

    private static final long KEEP_ALIVE_MILLIS = 15000;

    private static final int EXPERIENCE = 50;

    private static final float HEALTH = 7.0F;

    /**
     * Prevents instantiation.
     */
    private HandshakeGameTest() {}

    /**
     * Checks that a vanilla client joins: the server sends one barrier ping and no hello request, the configuration
     * finishes, and the player has no Atlantis.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void vanillaClientJoins(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            if (ConfigurationScript.loader() == AtlantisGameTest.Loader.NEOFORGE) {
                script.pong(ConfigurationScript.NEOFORGE_PING);
                script.knownPacks();
                HandshakeGameTest.answerTheBarrier(helper, script);
            } else {
                script.pong(ConfigurationScript.FABRIC_PING);
                HandshakeGameTest.answerTheBarrier(helper, script);
                script.knownPacks();
            }

            helper.assertTrue(script.helloRequests().isEmpty(), "the server sent a hello request to a vanilla client");
            helper.assertTrue(script.finished(), "the configuration of a vanilla client did not finish");
            helper.assertValueEqual(script.barrierPings().size(), 1, "barrier pings");
            helper.assertValueEqual(script.finishConfiguration().client(), ClientInfo.NONE, "client info");
        }

        helper.succeed();
    }

    /**
     * Checks that a Fabric client with Atlantis on a Fabric server gets the hello request at once, without a barrier,
     * and that its hello gives the player its client info.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(loader = AtlantisGameTest.Loader.FABRIC)
    public static void atlantisClientOfTheSameLoader(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.register(AtlantisFrame.ID);

            HandshakeGameTest.assertOneRequest(helper, script);
            helper.assertTrue(script.barrierPings().isEmpty(), "the server sent a barrier ping to a client with the channel");

            script.pong(ConfigurationScript.FABRIC_PING);
            HandshakeGameTest.helloAndJoin(helper, script);
        }

        helper.succeed();
    }

    /**
     * Checks that a Fabric client with Atlantis on a NeoForge server, which registers the channel before it answers the
     * first ping, gets the hello request after the registry sync, without a barrier, and that its hello gives the
     * player its client info.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(loader = AtlantisGameTest.Loader.NEOFORGE)
    public static void fabricClientOnNeoForge(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.register(AtlantisFrame.ID);
            script.pong(ConfigurationScript.NEOFORGE_PING);

            helper.assertTrue(script.helloRequests().isEmpty(), "the server sent a hello request before the registry sync");

            script.knownPacks();

            HandshakeGameTest.assertOneRequest(helper, script);
            helper.assertTrue(script.barrierPings().isEmpty(), "the server sent a barrier ping to a client with the channel");
            HandshakeGameTest.helloAndJoin(helper, script);
        }

        helper.succeed();
    }

    /**
     * Checks that a NeoForge client with Atlantis on a Fabric server, which registers the channel only after the
     * server sent its brand, gets the hello request after the barrier pong, and that its hello gives the player its
     * client info.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(loader = AtlantisGameTest.Loader.FABRIC)
    public static void neoForgeClientOnFabricNeedsTheBarrier(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.pong(ConfigurationScript.FABRIC_PING);
            var barriers = script.barrierPings();

            helper.assertValueEqual(barriers.size(), 1, "barrier pings");
            helper.assertTrue(script.helloRequests().isEmpty(), "the server sent a hello request before the client registered the channel");

            script.register(AtlantisFrame.ID);
            script.pong(barriers.getFirst());

            HandshakeGameTest.assertOneRequest(helper, script);
            HandshakeGameTest.helloAndJoin(helper, script);
        }

        helper.succeed();
    }

    /**
     * Checks that a client with the channel that never sends its hello joins after the timeout without Atlantis. The
     * test shortens the timeout of its own handshake to one millisecond, which passes within the ticks of the test,
     * however fast the GameTest server ticks. The tick checks the timeout, so the task waits at least one tick. The
     * timeout logs one warning.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void silentClientTimesOut(GameTestHelper helper) {
        var script = new AtomicReference<ConfigurationScript>();
        var log = new GameTestLog();
        GameTestWaits.atTheEnd(helper, log::close);
        HandshakeGameTest.timeout(SHORT_TIMEOUT);
        try {
            script.set(ConfigurationScript.start(helper, new GameProfile(UUID.randomUUID(), "test-silent")));
            GameTestWaits.atTheEnd(helper, script.get()::close);
            script.get().joinWithTheChannel();
        } finally {
            HandshakeGameTest.timeout(Handshake.DEFAULT_TIMEOUT);
        }

        helper.assertValueEqual(script.get().helloRequests().size(), 1, "hello requests");
        helper.assertFalse(script.get().helloTaskFinished(), "the hello task finished before the timeout");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(script.get().helloTaskFinished(), "the hello task did not finish after the timeout"))
                .thenExecute(() -> {
                    try (var running = script.get()) {
                        running.afterTheHelloTask();
                        helper.assertTrue(running.finished(), "the configuration did not finish");
                        helper.assertValueEqual(running.finishConfiguration().client(), ClientInfo.NONE, "client info");
                    }
                })
                .thenIdle(2)
                .thenExecute(() -> helper.assertValueEqual(log.count("test-silent did not answer the Atlantis hello"), 1L, "warnings"))
                .thenSucceed();
    }

    /**
     * Checks that a client that disconnects while the server waits for its hello is forgotten: the timeout logs no
     * warning for it, and the server keeps no client info.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aDisconnectDuringTheHandshakeLogsNothing(GameTestHelper helper) {
        var log = new GameTestLog();
        GameTestWaits.atTheEnd(helper, log::close);
        var uuid = UUID.randomUUID();
        HandshakeGameTest.timeout(SHORT_TIMEOUT);
        try (var script = ConfigurationScript.start(helper, new GameProfile(uuid, "test-leaving"))) {
            script.joinWithTheChannel();
            HandshakeGameTest.assertOneRequest(helper, script);
            helper.assertFalse(script.helloTaskFinished(), "the hello task finished without a hello");
        } finally {
            HandshakeGameTest.timeout(Handshake.DEFAULT_TIMEOUT);
        }

        helper.startSequence()
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertValueEqual(log.count("test-leaving"), 0L, "log lines about the client that left");
                    HandshakeGameTest.assertForgotten(helper, uuid);
                })
                .thenSucceed();
    }

    /**
     * Checks that a client whose hello came too late, so that it joins without Atlantis on the server, is not counted
     * for the messages of an addon that the hello request advertised to it: the client turned them on when it read the
     * request. A message of an addon that was never advertised still counts.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void messagesAfterALateHelloAreNotCounted(GameTestHelper helper) {
        var script = new AtomicReference<ConfigurationScript>();
        HandshakeGameTest.timeout(SHORT_TIMEOUT);
        try {
            script.set(ConfigurationScript.start(helper));
            script.get().joinWithTheChannel();
        } finally {
            HandshakeGameTest.timeout(Handshake.DEFAULT_TIMEOUT);
        }

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(script.get().helloTaskFinished(), "the hello task did not finish after the timeout"))
                .thenExecute(() -> {
                    try (var running = script.get()) {
                        running.afterTheHelloTask();
                        var player = running.finishConfiguration();
                        var ping = MessagesGameTest.ping(5, "late");
                        var access = helper.getLevel().registryAccess();
                        var frames = MessageRegistry.write(FrameKind.MESSAGE, 0, MessageRegistry.type(ping.getClass()), ping, access, PacketFlow.SERVERBOUND);
                        var state = Frames.frames(player.connection);

                        helper.assertValueEqual(player.client(), ClientInfo.NONE, "client info");
                        helper.assertTrue(state != null, "the connection has no frame state");
                        helper.assertTrue(Handshake.advertised(state).contains(EarlyMixinGameTest.EARLY_ID), "the early fixture addon was not advertised");

                        for (var i = 0; i < BadFrames.LIMIT * 2; i++) {
                            Frames.receiveOnServer(player.connection, new AtlantisFrame(frames.getFirst()));
                        }

                        helper.assertValueEqual(state.badFrames().count(), 0, "bad frames of an advertised addon");

                        var other = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeUtf("not_loaded:ping"), access, PacketFlow.SERVERBOUND);
                        Frames.receiveOnServer(player.connection, new AtlantisFrame(other.getFirst()));

                        helper.assertValueEqual(state.badFrames().count(), 1, "bad frames of an addon that was never advertised");
                    }
                })
                .thenSucceed();
    }

    /**
     * Checks that a hello that cannot be read counts as a bad frame of the connection, and that the hello task still
     * finishes, without Atlantis.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void badHelloIsDropped(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            HandshakeGameTest.assertOneRequest(helper, script);

            script.frame(new byte[] {(byte) FrameKind.HELLO.id(), (byte) Network.PROTOCOL, 100});
            var frames = script.frames();

            helper.assertTrue(frames != null && frames.badFrames().count() == 1, "the bad hello was not counted");
            helper.assertTrue(script.helloTaskFinished(), "the hello task did not finish after a bad hello");

            script.afterTheHelloTask();
            helper.assertTrue(script.finished(), "the configuration did not finish");
            helper.assertValueEqual(script.finishConfiguration().client(), ClientInfo.NONE, "client info");
        }

        helper.succeed();
    }

    /**
     * Checks that the client info stays through a reconfiguration for a runtime dimension type, which logs the player
     * out and in again, and that the handshake runs once in the new configuration and replaces the info.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aReconfigurationKeepsTheClientInfo(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var first = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-first");
            var uuid = first.getUUID();

            HandshakeGameTest.reconfigure(first);
            first.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
            script.followReconfiguration();

            helper.assertValueEqual(Handshake.info(uuid).atlantisVersion(), "10.0.0-first", "client info during the reconfiguration");

            script.joinWithTheChannel();
            HandshakeGameTest.assertOneRequest(helper, script);
            var second = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-second");

            helper.assertValueEqual(second.getUUID(), uuid, "player");
            helper.assertValueEqual(script.helloRequests().size(), 1, "hello requests of the reconfiguration");
        }

        helper.succeed();
    }

    /**
     * Checks that the server sends only a ping after the client acknowledged a reconfiguration, and starts the
     * configuration at the pong of that ping and at no other pong. The pong does not count as the answer to the ping
     * of the loader, which follows it: the brand, the first packet after that answer, does not go out yet.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aReconfigurationWaitsForThePongOfTheClient(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-gametest");
            HandshakeGameTest.reconfigure(player);
            script.takeSent();

            player.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
            script.followAcknowledgement();
            var pings = script.barrierPings();

            helper.assertValueEqual(script.takeSent().size(), 1, "packets after the acknowledgement");
            helper.assertValueEqual(pings.size(), 1, "pings after the acknowledgement");

            var id = pings.getFirst();
            script.pong(id == 1 ? 2 : 1);
            helper.assertTrue(script.takeSent().isEmpty(), "a pong with another ID started the configuration");

            script.pong(id);
            var started = script.takeSent();
            var loaderPing = ConfigurationScript.loader() == AtlantisGameTest.Loader.NEOFORGE ? ConfigurationScript.NEOFORGE_PING : ConfigurationScript.FABRIC_PING;

            helper.assertTrue(started.stream().anyMatch(packet -> packet instanceof ClientboundPingPacket ping && ping.getId() == loaderPing), "the pong did not start the configuration");
            helper.assertFalse(started.stream().anyMatch(packet -> packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof BrandPayload), "the pong also answered the ping of the loader");

            script.joinWithTheChannel();
            HandshakeGameTest.assertOneRequest(helper, script);
            HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-again");
        }

        helper.succeed();
    }

    /**
     * Checks that no packet goes out between the start of a reconfiguration and the acknowledgement of a client that
     * takes some ticks for it, not for experience and health that changed right before and not for a send of other
     * code, that the player is not ticked, and that it has the experience and the health after the new login.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void nothingGoesOutBeforeTheAcknowledgement(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var first = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-first");
            script.tick();
            first.giveExperiencePoints(EXPERIENCE);
            first.setHealth(HEALTH);
            script.takeSent();

            HandshakeGameTest.reconfigure(first);
            first.takeXpDelay = GAP_TICKS;
            for (var i = 0; i < GAP_TICKS; i++) {
                script.tick();
            }

            first.connection.send(new ClientboundSetHealthPacket(HEALTH, 1, 0.0F));

            helper.assertValueEqual(first.takeXpDelay, GAP_TICKS, "delay that each tick of the player lowers");
            helper.assertTrue(script.connected(), "the player was disconnected before the acknowledgement");
            helper.assertTrue(script.takeSent().getLast() instanceof ClientboundStartConfigurationPacket, "a packet went out after the start of the reconfiguration");

            first.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
            script.followReconfiguration();
            script.joinWithTheChannel();
            var second = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-second");
            script.tick();

            helper.assertValueEqual(second.totalExperience, EXPERIENCE, "experience after the login");
            helper.assertValueEqual(second.getHealth(), HEALTH, "health after the login");
            helper.assertTrue(script.takeSent().stream().anyMatch(packet -> packet instanceof ClientboundSetExperiencePacket experience && experience.getTotalExperience() == EXPERIENCE), "the client did not get its experience");
        }

        helper.succeed();
    }

    /**
     * Checks that the ping goes out after the start packet if the acknowledgement is handled before
     * {@code switchToConfig()} returns. An event listener handles it right before the start packet goes out.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void anEarlyAcknowledgementWaitsForTheSwitch(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-gametest");
            Mods.modLoader().event(UEvent.INTERCEPT_PACKET).listen(payload -> {
                if (payload.player() == player && payload.packet() instanceof ClientboundStartConfigurationPacket) {
                    player.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
                }
                return InteractionResult.PASS;
            });
            script.takeSent();

            HandshakeGameTest.reconfigure(player);
            var sent = script.takeSent();

            helper.assertTrue(sent.getLast() instanceof ClientboundPingPacket, "no ping after the switch");
            helper.assertTrue(sent.get(sent.size() - 2) instanceof ClientboundStartConfigurationPacket, "the ping did not follow the start packet");
        }

        helper.succeed();
    }

    /**
     * Checks that the ping of a reconfiguration is forgotten if the connection closes before the pong.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCloseBeforeThePongForgetsThePing(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-gametest");
            HandshakeGameTest.reconfigure(player);
            player.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
            script.followAcknowledgement();
            var id = script.barrierPings().getLast();
            var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
            var configuration = (ServerConfigurationPacketListenerImpl) connection.getPacketListener();

            script.close();

            helper.assertFalse(RuntimeDimensionTypes.onPong(configuration, id), "the ping of the closed connection stayed");
        }

        helper.succeed();
    }

    /**
     * Checks that the server disconnects a client that never acknowledges a reconfiguration, although it does not tick
     * the player. The test sets the times of the keep-alive back in place of a wait of 15 seconds.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aClientThatNeverAcknowledgesTimesOut(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-gametest");
            HandshakeGameTest.reconfigure(player);

            script.tick();
            helper.assertTrue(script.connected(), "the player was disconnected at once");

            HandshakeGameTest.resetTimes(player);
            script.tick();
            helper.assertFalse(script.connected(), "the client did not time out");
        }

        helper.succeed();
    }

    /**
     * Sets every time of the keep-alive of a player to more than 15 seconds ago.
     *
     * @param player the player
     */
    private static void resetTimes(ServerPlayer player) {
        var times = Arrays.stream(ServerCommonPacketListenerImpl.class.getDeclaredFields())
                .filter(field -> field.getType() == long.class && !Modifier.isStatic(field.getModifiers()))
                .toList();
        try {
            for (var time : times) {
                time.setAccessible(true);
                time.setLong(player.connection, Util.getMillis() - KEEP_ALIVE_MILLIS - 1);
            }
        } catch (IllegalAccessException e) {
            throw new GameTestAssertException("Cannot set the times of the keep-alive: " + e);
        }
    }

    /**
     * Checks that a message to a player whose connection went back into configuration sends nothing and returns
     * {@code false}, before and after the client acknowledged it, and that a message to the player of the new login goes
     * out, but a message to the player object of before the reconfiguration does not.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aMessageDuringAReconfigurationIsNotSent(GameTestHelper helper) {
        var script = ConfigurationScript.start(helper);
        script.joinWithTheChannel();
        var info = new ClientInfo("10.0.0-gametest", Network.PROTOCOL, MessagesGameTest.earlyAddon());
        var first = HandshakeGameTest.helloAndJoin(helper, script, info);
        var old = first.connection;
        var second = new AtomicReference<ServerPlayer>();
        GameTestConnections.registerChannel(old, AtlantisFrame.ID);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Frames.canSend(old), "the player does not have the channel"))
                .thenExecute(() -> {
                    helper.assertTrue(Network.toClient(first, MessagesGameTest.ping(1, "before")), "a message before the reconfiguration was not sent");

                    HandshakeGameTest.reconfigure(first);

                    helper.assertTrue(Handshake.isEnabled(first.getUUID(), EarlyMixinGameTest.EARLY_ID), "the addon is off during the reconfiguration");
                    helper.assertFalse(Network.toClient(first, MessagesGameTest.ping(2, "switching")), "a message before the acknowledgement was reported as sent");

                    old.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
                    script.followReconfiguration();

                    helper.assertFalse(Network.toClient(first, MessagesGameTest.ping(3, "configuring")), "a message in the configuration phase was reported as sent");

                    script.joinWithTheChannel();
                    second.set(HandshakeGameTest.helloAndJoin(helper, script, info));
                    GameTestConnections.registerChannel(second.get().connection, AtlantisFrame.ID);
                })
                .thenWaitUntil(() -> helper.assertTrue(second.get() != null && Frames.canSend(second.get().connection), "the player of the new login does not have the channel"))
                .thenExecute(() -> {
                    helper.assertTrue(Network.toClient(second.get(), MessagesGameTest.ping(4, "after")), "a message after the new login was not sent");
                    helper.assertFalse(Network.toClient(first, MessagesGameTest.ping(5, "old")), "a message to the old player object was reported as sent");

                    script.close();
                })
                .thenSucceed();
    }

    /**
     * Checks that a player who disconnects during a reconfiguration, before the client acknowledged it, is forgotten:
     * its client info, its reconfiguration and its dimension types. {@code LOG_OUT} fired when the reconfiguration
     * started, and does not fire again at the disconnect.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aDisconnectBeforeTheAcknowledgementForgetsThePlayer(GameTestHelper helper) {
        UUID uuid;
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-gametest");
            uuid = player.getUUID();
            HandshakeGameTest.reconfigure(player);

            helper.assertTrue(RuntimeDimensionTypes.isReconfiguring(uuid), "the player is not reconfigured");
            helper.assertTrue(Handshake.info(uuid).hasAtlantis(), "the client info is gone before the disconnect");
        }

        HandshakeGameTest.assertForgotten(helper, uuid);
        helper.succeed();
    }

    /**
     * Checks that a player who disconnects in the configuration phase of a reconfiguration, after the client
     * acknowledged it, is forgotten: its client info, its reconfiguration and its dimension types.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aDisconnectDuringTheReconfigurationForgetsThePlayer(GameTestHelper helper) {
        UUID uuid;
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-gametest");
            uuid = player.getUUID();
            HandshakeGameTest.reconfigure(player);
            player.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
            script.followReconfiguration();

            helper.assertTrue(RuntimeDimensionTypes.isReconfiguring(uuid), "the player is not reconfigured");
            helper.assertTrue(Handshake.info(uuid).hasAtlantis(), "the client info is gone before the disconnect");
        }

        HandshakeGameTest.assertForgotten(helper, uuid);
        helper.succeed();
    }

    /**
     * Checks that a client that acknowledges a reconfiguration after its timeout is still configured and comes back,
     * instead of waiting on the reconfiguration screen forever.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aLateAcknowledgementStillStartsTheConfiguration(GameTestHelper helper) {
        try (var script = ConfigurationScript.start(helper)) {
            script.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-gametest");
            HandshakeGameTest.reconfigure(player);
            HandshakeGameTest.expireReconfigurations();
            helper.assertFalse(RuntimeDimensionTypes.isReconfiguring(player.getUUID()), "the reconfiguration did not time out");
            script.sent();

            player.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
            var before = script.sent().size();
            script.followReconfiguration();
            script.joinWithTheChannel();

            helper.assertTrue(before > 0, "nothing was sent");
            helper.assertValueEqual(script.helloRequests().size(), 1, "hello requests after the late acknowledgement");
        }

        helper.succeed();
    }

    /**
     * Ends every reconfiguration as if its time ran out, through the package-private method of
     * {@link RuntimeDimensionTypes}.
     */
    private static void expireReconfigurations() {
        try {
            var method = RuntimeDimensionTypes.class.getDeclaredMethod("expire", long.class);
            method.setAccessible(true);
            method.invoke(null, System.currentTimeMillis() + 1000);
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot end the reconfigurations: " + e);
        }
    }

    /**
     * Checks that a second login of the same account while the first connection waits for the acknowledgement of a
     * reconfiguration stays online when the first connection closes. Vanilla lets the second login in, because the
     * reconfiguration took the first player out of the player list. The close of the first connection removes the
     * first player again, and that logout must not act for the second login: its client info, its dimension types and
     * its player data stay, and {@code LOG_OUT} fires only when the second login logs out.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = SECOND_LOGIN_TIMEOUT)
    public static void aSecondLoginDuringAReconfigurationStaysOnlineWhenTheFirstConnectionCloses(GameTestHelper helper) {
        var first = ConfigurationScript.start(helper);
        first.joinWithTheChannel();
        var firstPlayer = HandshakeGameTest.helloAndJoin(helper, first, "10.0.0-first");
        var uuid = firstPlayer.getUUID();
        HandshakeGameTest.reconfigure(firstPlayer);

        helper.assertTrue(RuntimeDimensionTypes.isReconfiguring(uuid), "the first player is not reconfigured");

        var second = ConfigurationScript.start(helper, firstPlayer.getGameProfile());
        second.joinWithTheChannel();
        var secondPlayer = HandshakeGameTest.helloAndJoin(helper, second, "10.0.0-second");
        var logouts = HandshakeGameTest.countLogouts(uuid);
        var data = new AtomicReference<AtlantisPlayer>();
        AtlantisData.get(secondPlayer).thenAccept(data::set);
        var writes = new AtomicReference<CompletableFuture<Boolean>>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(data.get() != null, "the second login has no player data"))
                .thenExecute(() -> writes.set(HandshakeGameTest.closeWithEviction(first)))
                .thenWaitUntil(() -> helper.assertTrue(writes.get().isDone(), "the player data writes did not end"))
                .thenIdle(EVICTION_TICKS)
                .thenExecute(() -> {
                    helper.assertValueEqual(logouts.get(), 0, "LOG_OUT events after the first connection closed");
                    helper.assertValueEqual(Handshake.info(uuid).atlantisVersion(), "10.0.0-second", "client info of the second login");
                    helper.assertTrue(HandshakeGameTest.knowsDimensionTypesOf(uuid), "the dimension types of the second login are gone");
                    helper.assertTrue(Atlantis.CONFIG.contains(AtlantisPlayer.class, uuid), "the player data of the second login was evicted");

                    second.close();

                    helper.assertValueEqual(logouts.get(), 1, "LOG_OUT events after the second login logged out");
                })
                .thenSucceed();
    }

    /**
     * Checks that a second login of the same account disconnects a connection that waits for the acknowledgement of a
     * reconfiguration, as vanilla disconnects a player in the world, and waits until that connection closed.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSecondLoginReplacesAConnectionBeforeTheAcknowledgement(GameTestHelper helper) {
        var profile = HandshakeGameTest.offlineProfile();
        var first = ConfigurationScript.start(helper, profile);
        try {
            first.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, first, "10.0.0-first");
            HandshakeGameTest.reconfigure(player);

            HandshakeGameTest.assertTheSecondLoginReplacesTheFirst(helper, first, profile);
        } finally {
            if (first.connected()) {
                first.close();
            }
        }

        helper.succeed();
    }

    /**
     * Checks that a second login of the same account disconnects a connection in the configuration phase of a
     * reconfiguration, after the client acknowledged it, and waits until that connection closed.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSecondLoginReplacesAConnectionAfterTheAcknowledgement(GameTestHelper helper) {
        var profile = HandshakeGameTest.offlineProfile();
        var first = ConfigurationScript.start(helper, profile);
        try {
            first.joinWithTheChannel();
            var player = HandshakeGameTest.helloAndJoin(helper, first, "10.0.0-first");
            HandshakeGameTest.reconfigure(player);
            player.connection.handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
            first.followReconfiguration();

            HandshakeGameTest.assertTheSecondLoginReplacesTheFirst(helper, first, profile);
        } finally {
            if (first.connected()) {
                first.close();
            }
        }

        helper.succeed();
    }

    /**
     * Checks that a second login of an account waits while the closed connection of a reconfiguration did not handle
     * its disconnection yet, and goes on at the tick after it did.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSecondLoginWaitsUntilTheCloseIsHandled(GameTestHelper helper) {
        var profile = HandshakeGameTest.offlineProfile();
        var connection = GameTestPlayers.connection();
        try (var first = ConfigurationScript.start(helper, profile)) {
            first.joinWithTheChannel();
            HandshakeGameTest.reconfigure(HandshakeGameTest.helloAndJoin(helper, first, "10.0.0-first"));
            var login = HandshakeGameTest.startLogin(helper, connection, profile);
            HandshakeGameTest.waitForDuplicates(login);

            first.closeChannel();
            login.tick();
            helper.assertFalse(first.connected(), "the first connection is still open");
            helper.assertValueEqual(HandshakeGameTest.loginState(login), "WAITING_FOR_DUPE_DISCONNECT", "login state before the close is handled");

            first.close();
            login.tick();
            helper.assertValueEqual(HandshakeGameTest.loginState(login), "PROTOCOL_SWITCHING", "login state after the close is handled");
        } finally {
            connection.disconnect(Component.literal("GameTest"));
            connection.handleDisconnection();
        }

        helper.succeed();
    }

    /**
     * Logs in the account of a connection that is in a reconfiguration a second time, through a real login listener,
     * and checks the result. The login waits while the first connection is open. The duplicate check of the player
     * list disconnects the first connection with the duplicate login reason and forgets its reconfiguration. The login
     * then goes on, and the second connection joins with its own session: one player with the UUID, no
     * reconfiguration target, its own client info and dimension types, and one {@code LOG_OUT} when it leaves. The
     * GameTest server takes one player, so the test skips the check of the player limit and sets the login to wait
     * for duplicates itself.
     *
     * @param helper the helper of the running test
     * @param first the script of the connection in the reconfiguration
     * @param profile the profile of the account
     */
    private static void assertTheSecondLoginReplacesTheFirst(GameTestHelper helper, ConfigurationScript first, GameProfile profile) {
        var uuid = profile.getId();
        var placements = HandshakeGameTest.countReconfigurationPlacements(uuid);
        var connection = GameTestPlayers.connection();
        var login = HandshakeGameTest.startLogin(helper, connection, profile);
        HandshakeGameTest.waitForDuplicates(login);
        login.tick();

        helper.assertValueEqual(HandshakeGameTest.loginState(login), "WAITING_FOR_DUPE_DISCONNECT", "login state while the first connection is open");

        var players = helper.getLevel().getServer().getPlayerList();
        helper.assertTrue(players.disconnectAllPlayersWithProfile(profile), "the duplicate check did not find the connection in the reconfiguration");
        helper.assertFalse(first.connected(), "the connection in the reconfiguration is still open");
        helper.assertTrue(first.sent().stream().anyMatch(packet -> packet instanceof ClientboundDisconnectPacket disconnect && disconnect.reason().equals(PlayerList.DUPLICATE_LOGIN_DISCONNECT_MESSAGE)), "the first connection did not get the duplicate login reason");
        helper.assertFalse(RuntimeDimensionTypes.isReconfiguring(uuid), "the reconfiguration of the first connection stayed");

        login.tick();

        helper.assertValueEqual(HandshakeGameTest.loginState(login), "PROTOCOL_SWITCHING", "login state after the first connection closed");

        connection.disconnect(Component.literal("GameTest"));
        connection.handleDisconnection();

        try (var second = ConfigurationScript.start(helper, profile)) {
            second.joinWithTheChannel();
            HandshakeGameTest.helloAndJoin(helper, second, "10.0.0-second");
            var logouts = HandshakeGameTest.countLogouts(uuid);

            helper.assertValueEqual(placements.get(), 0, "placements at the reconfiguration target of the first connection");
            helper.assertValueEqual(players.getPlayers().stream().filter(player -> player.getUUID().equals(uuid)).count(), 1L, "players with the UUID");
            helper.assertValueEqual(Handshake.info(uuid).atlantisVersion(), "10.0.0-second", "client info of the second login");
            helper.assertTrue(HandshakeGameTest.knowsDimensionTypesOf(uuid), "the second login has no dimension types");

            second.close();

            helper.assertValueEqual(logouts.get(), 1, "LOG_OUT events after the second login logged out");
        }
    }

    /**
     * Makes the profile that an offline server gives to a new player name, so that a login with the name gets the
     * same UUID.
     *
     * @return the profile
     */
    private static GameProfile offlineProfile() {
        return UUIDUtil.createOfflineProfile("dupe" + UUID.randomUUID().toString().substring(0, 8));
    }

    /**
     * Opens a login connection for a profile and sends the hello of its client. The GameTest server is offline, so
     * the hello verifies the profile at once.
     *
     * @param helper the helper of the running test
     * @param connection the connection of the login
     * @param profile the profile of the player
     * @return the login listener of the connection
     */
    private static ServerLoginPacketListenerImpl startLogin(GameTestHelper helper, Connection connection, GameProfile profile) {
        var listener = new ServerLoginPacketListenerImpl(helper.getLevel().getServer(), connection, false);
        connection.setupOutboundProtocol(LoginProtocols.CLIENTBOUND);
        connection.setupInboundProtocol(LoginProtocols.SERVERBOUND, listener);
        listener.handleHello(new ServerboundHelloPacket(profile.getName(), profile.getId()));
        return listener;
    }

    /**
     * Sets a login to wait for the duplicates of its profile to leave, as the login does after its duplicate check
     * found one. It sets the private state with reflection.
     *
     * @param listener the login listener
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void waitForDuplicates(ServerLoginPacketListenerImpl listener) {
        try {
            var field = ServerLoginPacketListenerImpl.class.getDeclaredField("state");
            field.setAccessible(true);
            field.set(listener, Enum.valueOf((Class) field.getType(), "WAITING_FOR_DUPE_DISCONNECT"));
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot set the state of the login: " + e);
        }
    }

    /**
     * Reads the private state of a login with reflection.
     *
     * @param listener the login listener
     * @return the name of the state
     */
    private static String loginState(ServerLoginPacketListenerImpl listener) {
        try {
            var field = ServerLoginPacketListenerImpl.class.getDeclaredField("state");
            field.setAccessible(true);
            return ((Enum<?>) field.get(listener)).name();
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot read the state of the login: " + e);
        }
    }

    /**
     * Counts the placements of a UUID at the target of a reconfiguration from now on.
     *
     * @param uuid the UUID of the player
     * @return the counter of the placements
     */
    private static AtomicInteger countReconfigurationPlacements(UUID uuid) {
        var count = new AtomicInteger();
        Mods.modLoader().event(UEvent.RUNTIME_LEVEL_RECONFIGURE_POST).listen(payload -> {
            if (payload.player().getUUID().equals(uuid)) {
                count.incrementAndGet();
            }
            return InteractionResult.PASS;
        });
        return count;
    }

    /**
     * Counts the {@code LOG_OUT} events of a UUID from now on.
     *
     * @param uuid the UUID of the player
     * @return the counter of the events
     */
    private static AtomicInteger countLogouts(UUID uuid) {
        var count = new AtomicInteger();
        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            if (payload.player().getUUID().equals(uuid)) {
                count.incrementAndGet();
            }
            return InteractionResult.PASS;
        });
        return count;
    }

    /**
     * Closes the connection of a script while the eviction setting is {@code ALWAYS}, so that a logout evicts the
     * player data of its UUID after the write, then sets the eviction setting back.
     *
     * @param script the script whose connection closes
     * @return a future that completes when the player data writes, the writes at logout included, end
     */
    private static CompletableFuture<Boolean> closeWithEviction(ConfigurationScript script) {
        var settings = Settings.get();
        var mode = settings.getPlayerDataEvictionAlgorithm();
        settings.setPlayerDataEvictionAlgorithm(Settings.EvictionMode.ALWAYS);
        try {
            script.close();
        } finally {
            settings.setPlayerDataEvictionAlgorithm(mode);
        }

        return AtlantisConfig.flushAll();
    }

    /**
     * Checks that the server keeps nothing of a player who left.
     *
     * @param helper the helper of the running test
     * @param uuid the UUID of the player
     */
    private static void assertForgotten(GameTestHelper helper, UUID uuid) {
        helper.assertValueEqual(Handshake.info(uuid), ClientInfo.NONE, "client info after the disconnect");
        helper.assertFalse(RuntimeDimensionTypes.isReconfiguring(uuid), "the reconfiguration stayed after the disconnect");
        helper.assertFalse(HandshakeGameTest.knowsDimensionTypesOf(uuid), "the dimension types of the player stayed after the disconnect");
    }

    /**
     * Checks if {@code RuntimeDimensionTypes} keeps the dimension types of a player, with its package-private
     * {@code knowsPlayer} through reflection.
     *
     * @param uuid the UUID of the player
     * @return {@code true} if it keeps them
     */
    private static boolean knowsDimensionTypesOf(UUID uuid) {
        try {
            var method = RuntimeDimensionTypes.class.getDeclaredMethod("knowsPlayer", UUID.class);
            method.setAccessible(true);
            return (boolean) method.invoke(null, uuid);
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot read the players of RuntimeDimensionTypes: " + e);
        }
    }

    /**
     * Answers the one barrier ping of the server.
     *
     * @param helper the helper of the running test
     * @param script the script
     */
    private static void answerTheBarrier(GameTestHelper helper, ConfigurationScript script) {
        var barriers = script.barrierPings();
        helper.assertValueEqual(barriers.size(), 1, "barrier pings");
        script.pong(barriers.getFirst());
    }

    /**
     * Checks that the server sent one hello request, with its Atlantis version and protocol version.
     *
     * @param helper the helper of the running test
     * @param script the script
     */
    private static void assertOneRequest(GameTestHelper helper, ConfigurationScript script) {
        var requests = script.helloRequests();
        helper.assertValueEqual(requests.size(), 1, "hello requests");
        helper.assertValueEqual(requests.getFirst().protocol(), Network.PROTOCOL, "protocol of the request");
        helper.assertValueEqual(requests.getFirst().atlantisVersion(), Atlantis.VERSION, "Atlantis version of the request");
    }

    /**
     * Sends the hello of a client with Atlantis, ends the configuration, and checks that the player has the info of
     * the hello.
     *
     * @param helper the helper of the running test
     * @param script the script
     */
    private static void helloAndJoin(GameTestHelper helper, ConfigurationScript script) {
        HandshakeGameTest.helloAndJoin(helper, script, "10.0.0-gametest");
    }

    /**
     * Sends the hello of a client with Atlantis, ends the configuration, and checks that the player has the info of
     * the hello.
     *
     * @param helper the helper of the running test
     * @param script the script
     * @param version the Atlantis version of the client
     * @return the player
     */
    private static ServerPlayer helloAndJoin(GameTestHelper helper, ConfigurationScript script, String version) {
        return HandshakeGameTest.helloAndJoin(helper, script, new ClientInfo(version, Network.PROTOCOL, Map.of("gametest", new ClientInfo.AddonInfo("1.0.0", 42L))));
    }

    /**
     * Sends a hello, ends the configuration, and checks that the player has the info of the hello.
     *
     * @param helper the helper of the running test
     * @param script the script
     * @param info the info of the client
     * @return the player
     */
    private static ServerPlayer helloAndJoin(GameTestHelper helper, ConfigurationScript script, ClientInfo info) {
        script.hello(info);

        helper.assertTrue(script.helloTaskFinished(), "the hello task did not finish after the hello");

        script.afterTheHelloTask();
        var player = script.finishConfiguration();

        helper.assertTrue(player.client().hasAtlantis(), "the player has no Atlantis");
        helper.assertValueEqual(player.client(), info, "client info");
        return player;
    }

    /**
     * Sends a player back into configuration as {@code RuntimeDimensionTypes} does for a runtime dimension type, with
     * the overworld as its target. It calls the private {@code reconfigure} with reflection.
     *
     * @param player the player
     */
    static void reconfigure(ServerPlayer player) {
        try {
            var pending = Class.forName(RUNTIME_DIMENSION_TYPES + "$Pending");
            var constructor = pending.getDeclaredConstructor(ResourceKey.class, Vec3.class, float.class, float.class, long.class, Connection.class);
            constructor.setAccessible(true);
            var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
            var target = constructor.newInstance(Level.OVERWORLD, player.position(), 0.0F, 0.0F, System.currentTimeMillis(), connection);
            var method = RuntimeDimensionTypes.class.getDeclaredMethod("reconfigure", ServerPlayer.class, pending);
            method.setAccessible(true);
            method.invoke(null, player, target);
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot reconfigure the player: " + e);
        }
    }

    /**
     * Sets how long the server waits for a hello, through the package-private setter of {@link Handshake}.
     *
     * @param timeout the timeout
     */
    private static void timeout(Duration timeout) {
        try {
            var method = Handshake.class.getDeclaredMethod("timeout", Duration.class);
            method.setAccessible(true);
            method.invoke(null, timeout);
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException("Cannot set the timeout of the handshake", e);
        }
    }
}

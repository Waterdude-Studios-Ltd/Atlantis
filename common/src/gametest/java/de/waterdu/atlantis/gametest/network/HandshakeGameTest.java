package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.internal.AtlantisFrame;
import de.waterdu.atlantis.network.internal.FrameKind;
import de.waterdu.atlantis.network.internal.Handshake;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionResult;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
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
     * however fast the GameTest server ticks. The tick checks the timeout, so the task waits at least one tick.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void silentClientTimesOut(GameTestHelper helper) {
        var script = new AtomicReference<ConfigurationScript>();
        HandshakeGameTest.timeout(SHORT_TIMEOUT);
        try {
            script.set(ConfigurationScript.start(helper));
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
        var info = new ClientInfo(version, Network.PROTOCOL, Map.of("gametest", new ClientInfo.TineInfo("1.0.0", 42L)));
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
    private static void reconfigure(ServerPlayer player) {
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

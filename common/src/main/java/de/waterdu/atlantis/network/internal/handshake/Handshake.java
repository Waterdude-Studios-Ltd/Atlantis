package de.waterdu.atlantis.network.internal.handshake;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mixin.network.MixinServerConfigurationPacketListenerImplTasks;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.network.internal.frame.BadFrameException;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.frame.ReceiveRate;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * The handshake of the {@code atlantis:main} channel, and the {@link ClientInfo} of each player.
 *
 * <h2>The handshake</h2>
 * The server speaks first, from {@link HelloTask}, which both loaders run in the configuration phase of each
 * connection:
 * <ol>
 *     <li>If the loader says that the client has the channel, the server sends a {@link FrameKind#HELLO_REQUEST}.
 *     Otherwise it sends a barrier ping with a random ID, which is never {@code 0} (NeoForge) or {@code 0xFAB71C}
 *     (Fabric). A NeoForge client on a Fabric server registers the channel only after the server sent its brand, and
 *     its register comes before the pong of a later ping, so the server checks again at the barrier pong. If the client
 *     still does not have the channel, such as a vanilla client, the task finishes with {@link ClientInfo#NONE}.</li>
 *     <li>The client answers with a {@link FrameKind#HELLO}, which finishes the task with the info of the client. A
 *     hello that cannot be read is a bad frame, and finishes the task with {@link ClientInfo#NONE}.</li>
 *     <li>A client that does not answer the ping or the request within {@link #DEFAULT_TIMEOUT} of its send finishes
 *     the task with {@link ClientInfo#NONE} and one warning. The join goes on.</li>
 * </ol>
 *
 * <h2>Threads</h2>
 * Configuration tasks start, and pongs come, on the network thread on both loaders, or on the server thread when the
 * task before finished there. The handshake moves each step to the server thread: the check of the channel, the
 * sends, the hello, the timeout and the finish of the task with {@code finishCurrentTask}, which vanilla also calls on
 * the server thread. Thus the state of a handshake changes on one thread only.
 *
 * <h2>State</h2>
 * The state of a handshake is an attachment of the {@link ConnectionFrames} of the connection, so the connection drops
 * it when it disconnects, also in the configuration phase, where {@code LOG_OUT} does not fire. At {@code LOG_IN} the
 * info of the client moves to a map by player UUID. {@code LOG_OUT} removes it, unless the player is reconfigured for
 * a runtime dimension type: then the configuration, and the handshake, run again on the same connection, and the next
 * {@code LOG_IN} replaces the info. A player who disconnects during a reconfiguration loses the info with the
 * connection. The state also keeps the addons that the hello requests advertised to the connection, so that a message
 * of such an addon that is off for the connection is not counted as a bad frame ({@link #advertised}), and the addons
 * of the latest request apart, so that an addon that the server loaded after that request stays off for the
 * connection, as it does on the client ({@link #enabledAddons(UUID)}).
 *
 * <h2>Addons that go off</h2>
 * The teardown of an addon turns it off ({@link #turnOff(String)}), and its next setup turns it on again
 * ({@link #turnOn(String)}). At the end of the tick, {@link #tick(MinecraftServer)} sends a {@link FrameKind#ADDONS_OFF}
 * to each client whose latest hello request has an addon that went off or on. A reload does both in one step between two
 * ticks, so its clients get nothing if it works. A client that joins while an addon is off gets the frame on its first
 * tick, because its hello request can be older than the change.
 */
public final class Handshake {

    /**
     * How long the server waits for the hello of a client before the join goes on without it.
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    private static final int NEOFORGE_PING = 0;
    private static final int FABRIC_PING = 0xFAB71C;

    private static final Map<UUID, Entry> PLAYERS = new ConcurrentHashMap<>();
    private static final Set<Attempt> WAITING = ConcurrentHashMap.newKeySet();
    private static final Set<String> OFF = ConcurrentHashMap.newKeySet();
    private static final AtomicLong CHANGES = new AtomicLong();

    private static volatile long timeoutNanos = DEFAULT_TIMEOUT.toNanos();

    /**
     * Prevents instantiation.
     */
    private Handshake() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gives the info that the client of a player sent in its hello.
     *
     * @param player the UUID of the player
     * @return the info, or {@link ClientInfo#NONE} if the player is not online, has no Atlantis or did not answer in
     *     time
     */
    public static ClientInfo info(UUID player) {
        var entry = PLAYERS.get(player);
        return entry == null ? ClientInfo.NONE : entry.info();
    }

    /**
     * Gives the addons whose messages are on for a player: the client of the player has the protocol version of this
     * server, and has each addon with the schema hash that the addon has on this server, the addon is not off
     * ({@link #turnOff(String)}), and the latest hello request of the connection of the player advertised it. The client
     * turns on only the addons of that request, so an addon that the server loaded after it stays off until the next
     * handshake, at a rejoin or a reconfiguration.
     *
     * @param player the UUID of the player
     * @return the IDs of the addons
     */
    public static Set<String> enabledAddons(UUID player) {
        var entry = PLAYERS.get(player);
        if (entry == null) {
            return Set.of();
        }

        var enabled = new HashSet<>(Handshake.enabledAddons(entry.info(), AddonSchemas.current()));
        enabled.retainAll(entry.owner().latest);
        enabled.removeAll(OFF);
        return Set.copyOf(enabled);
    }

    /**
     * Checks if the messages and synced values of an addon are on for a player, as {@link #enabledAddons(UUID)} says.
     *
     * @param player the UUID of the player
     * @param addonId the ID of the addon
     * @return {@code true} if the addon is on for the player
     */
    public static boolean isEnabled(UUID player, String addonId) {
        var entry = PLAYERS.get(player);
        return entry != null && entry.owner().latest.contains(addonId) && entry.info().hasAddon(addonId);
    }

    /**
     * Turns the messages and synced values of an addon off for each client, until {@link #turnOn(String)}. The teardown
     * of the addon calls it. The clients learn about it at the end of the tick if the addon is still off then.
     *
     * @param addonId the ID of the addon
     */
    public static void turnOff(String addonId) {
        if (OFF.add(addonId)) {
            CHANGES.incrementAndGet();
        }
    }

    /**
     * Turns the messages and synced values of an addon on again. The setup of the addon calls it before the code of the
     * addon runs, so that a message of the setup goes out.
     *
     * @param addonId the ID of the addon
     */
    public static void turnOn(String addonId) {
        if (OFF.remove(addonId)) {
            CHANGES.incrementAndGet();
        }
    }

    /**
     * @param addonId the ID of an addon
     * @return {@code true} if the addon was torn down and not set up again
     */
    public static boolean isOff(String addonId) {
        return OFF.contains(addonId);
    }

    /**
     * Tells the client of a connection which addons are off, if it does not know it yet.
     *
     * @param frames the frame state of the connection, or {@code null} if it has none
     * @param access the registries of the connection
     * @param send sends the data of frames to the client, and gives {@code true} if they were sent. If not, the next
     *     call tries again.
     */
    static void tellAddons(@Nullable ConnectionFrames frames, RegistryAccess access, Predicate<List<byte[]>> send) {
        var session = frames == null ? null : frames.attached(Session.class);
        if (session != null) {
            session.tellAddons(frames, access, send);
        }
    }

    /**
     * Tells the client of a player that an addon is on again, before the first message of the addon goes to it. Without
     * this, the client would drop a message that the setup of the addon sends.
     *
     * @param listener the game listener of the player
     * @param addonId the ID of the addon, which is on
     */
    public static void beforeMessage(ServerGamePacketListenerImpl listener, String addonId) {
        var frames = Frames.frames(listener);
        var session = frames == null ? null : frames.attached(Session.class);
        if (session != null && session.told.contains(addonId)) {
            session.tellAddons(frames, listener.player.server.registryAccess(), data -> Frames.send(listener, data));
        }
    }

    /**
     * Gives the addons that the hello requests of the server advertised to a connection. The client turns the messages
     * of such an addon on when it reads the request, before it replies, so it can send them although the server has
     * them off: its hello came too late or not at all, or the addon was unloaded since the request. Such messages are
     * not the fault of the client. The set belongs to the connection and only the server adds to it.
     *
     * @param frames the frame state of the connection, or {@code null} if it has none
     * @return the IDs of the addons, or none if the server sent no hello request on the connection
     */
    public static Set<String> advertised(@Nullable ConnectionFrames frames) {
        var session = frames == null ? null : frames.attached(Session.class);
        return session == null ? Set.of() : Collections.unmodifiableSet(session.advertised);
    }

    /**
     * Records the addons that a hello request advertises to a connection, as {@link #request} does.
     *
     * @param frames the frame state of the connection
     * @param player the UUID of the player of the connection
     * @param addons the IDs of the addons in the hello request
     */
    @VisibleForTesting
    static void advertise(ConnectionFrames frames, UUID player, Collection<String> addons) {
        frames.attachment(Session.class, () -> new Session(player)).advertise(addons);
    }

    /**
     * Sets the server handler of {@link FrameKind#HELLO}. Atlantis calls it once at init.
     */
    public static void register() {
        Frames.handleOnServer(FrameKind.HELLO, Handshake::onHello);
    }

    /**
     * Moves the info of the client of a player that logs in to the map of players. Atlantis calls it at
     * {@code LOG_IN}, on the server thread.
     *
     * @param player the player
     */
    public static void onPlayerLogin(ServerPlayer player) {
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        Handshake.login(((FrameConnection) connection).atlantis$existingFrames(), player.getUUID());
    }

    /**
     * Forgets the info of the client of a player that logs out, unless the player is reconfigured. Atlantis calls it at
     * {@code LOG_OUT}, on the server thread.
     *
     * @param player the player
     */
    public static void onPlayerLogout(ServerPlayer player) {
        Handshake.logout(player.getUUID(), RuntimeDimensionTypes.isReconfiguring(player.getUUID()));
    }

    /**
     * Finishes each handshake whose client did not answer its barrier ping or its hello request within the timeout
     * with {@link ClientInfo#NONE}, and forgets the handshakes of connections that closed. The clock of a handshake
     * starts when the server sends the ping or the request. It also tells each client in the game which addons went off
     * or on. The server tick calls it before it sends the synced values, so that a client knows that an addon is on
     * before the values of the addon come.
     *
     * @param server the server that ticks
     */
    public static void tick(MinecraftServer server) {
        if (CHANGES.get() != 0) {
            for (var player : server.getPlayerList().getPlayers()) {
                var listener = player.connection;
                if (listener != null && !Frames.isSwitched(listener)) {
                    Handshake.tellAddons(Frames.frames(listener), server.registryAccess(), data -> Frames.send(listener, data));
                }
            }
        }

        if (WAITING.isEmpty()) {
            return;
        }

        var now = System.nanoTime();
        for (var attempt : WAITING) {
            if (!attempt.listener.isAcceptingMessages()) {
                WAITING.remove(attempt);
                continue;
            }

            var stage = attempt.stage;
            if (stage == Stage.STARTING || now - attempt.sentAt <= attempt.timeout) {
                continue;
            }

            var name = attempt.listener.getOwner().getName();
            var seconds = Duration.ofNanos(attempt.timeout).toSeconds();
            if (stage == Stage.PING) {
                AtlantisLogger.warn("{} did not answer the ping of the Atlantis handshake within {} seconds, so they join without Atlantis", name, seconds);
            } else {
                AtlantisLogger.warn("{} did not answer the Atlantis hello within {} seconds, so they join without Atlantis", name, seconds);
            }

            Handshake.finish(attempt, ClientInfo.NONE);
        }
    }

    /**
     * Forgets the info of every player, every handshake and the rates of the players ({@link ReceiveRate}). Atlantis
     * calls it when the server stopped.
     */
    public static void onServerStopped() {
        PLAYERS.clear();
        WAITING.clear();
        ReceiveRate.clear();
    }

    /**
     * Passes a pong of a client to the handshake of its connection. The pong mixin calls it on the network thread for
     * each pong in the configuration phase. Only the pong of the barrier ping of the running handshake does something.
     *
     * @param listener the server listener of the connection
     * @param id the ID of the pong
     */
    public static void onPong(ServerCommonPacketListenerImpl listener, int id) {
        if (id == NEOFORGE_PING || id == FABRIC_PING || !(listener instanceof ServerConfigurationPacketListenerImpl)) {
            return;
        }

        var connection = ((MixinServerCommonPacketListenerImpl) (Object) listener).atlantis$getConnection();
        var frames = ((FrameConnection) connection).atlantis$existingFrames();
        var session = frames == null ? null : frames.attached(Session.class);
        var attempt = session == null ? null : session.attempt;
        if (attempt == null || attempt.listener != listener || attempt.barrier != id) {
            return;
        }

        Frames.onServerThread(attempt.server(), () -> Handshake.afterBarrier(attempt, id));
    }

    /**
     * Forgets the info of every player, every handshake and the addons that are off, and sets the timeout back to
     * {@link #DEFAULT_TIMEOUT}.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        PLAYERS.clear();
        WAITING.clear();
        OFF.clear();
        CHANGES.set(0);
        timeoutNanos = DEFAULT_TIMEOUT.toNanos();
    }

    /**
     * Records the info of the client of a player as a handshake and a login of the player would, for tests that use a
     * player without a configuration phase, such as a GameTest mock player. The hello request of the handshake
     * advertises each addon of this server that has messages.
     *
     * @param frames the frame state of the connection of the player
     * @param player the UUID of the player
     * @param info the info of the client
     */
    @VisibleForTesting
    public static void recordForTesting(ConnectionFrames frames, UUID player, ClientInfo info) {
        Handshake.recordForTesting(frames, player, info, AddonSchemas.current().keySet());
    }

    /**
     * Records the info of the client of a player as a handshake and a login of the player would, with a hello request
     * that advertised only some addons, such as one that was sent before the server loaded an addon.
     *
     * @param frames the frame state of the connection of the player
     * @param player the UUID of the player
     * @param info the info of the client
     * @param advertised the IDs of the addons that the hello request advertised
     */
    @VisibleForTesting
    public static void recordForTesting(ConnectionFrames frames, UUID player, ClientInfo info, Collection<String> advertised) {
        Handshake.advertise(frames, player, advertised);
        Handshake.configured(frames, player, info);
        Handshake.login(frames, player);
    }

    /**
     * Sets how long the server waits for a hello, for the handshakes that start after the call. GameTests shorten it
     * with reflection, and set it back when their handshake started.
     *
     * @param timeout the timeout
     */
    @VisibleForTesting
    static void timeout(Duration timeout) {
        timeoutNanos = timeout.toNanos();
    }

    /**
     * Starts the handshake of a connection. {@link HelloTask} calls it when it starts, on the network thread or the
     * server thread.
     *
     * @param listener the configuration listener of the connection
     */
    static void start(ServerConfigurationPacketListenerImpl listener) {
        var frames = Frames.frames(listener);
        if (frames == null) {
            return;
        }

        var session = frames.attachment(Session.class, () -> new Session(listener.getOwner().getId()));
        var attempt = new Attempt(listener, session, timeoutNanos);
        session.result = null;
        session.attempt = attempt;
        WAITING.add(attempt);
        Frames.onServerThread(attempt.server(), () -> Handshake.begin(attempt));
    }

    /**
     * Records the info of a client at the end of a handshake, as {@link #finish} does, without a task.
     *
     * @param frames the frame state of the connection
     * @param player the UUID of the player
     * @param info the info of the client
     */
    @VisibleForTesting
    static void configured(ConnectionFrames frames, UUID player, ClientInfo info) {
        var session = frames.attachment(Session.class, () -> new Session(player));
        session.result = info;
    }

    /**
     * Moves the info of the client of the last handshake of a connection to the map of players. The session of the
     * connection owns the entry, so only its close removes it.
     *
     * @param frames the frame state of the connection, or {@code null} if it has none
     * @param player the UUID of the player
     */
    static void login(@Nullable ConnectionFrames frames, UUID player) {
        var session = frames == null ? null : frames.attached(Session.class);
        if (session == null) {
            return;
        }

        var result = session.result;
        session.result = null;
        session.attempt = null;
        if (result != null) {
            PLAYERS.put(player, new Entry(session, result));
        }
    }

    /**
     * Forgets the info of the client of a player, unless the player is reconfigured.
     *
     * @param player the UUID of the player
     * @param reconfiguring {@code true} if the player is reconfigured
     */
    static void logout(UUID player, boolean reconfiguring) {
        if (!reconfiguring) {
            PLAYERS.remove(player);
        }
    }

    /**
     * @return the number of players that have an info
     */
    @VisibleForTesting
    static int players() {
        return PLAYERS.size();
    }

    /**
     * Gives the addons whose messages are on for a client.
     *
     * @param info the info of the client
     * @param server the schema hashes of the addons of this server
     * @return the IDs of the addons that the client has with the same hash, or none if the protocol versions differ
     */
    private static Set<String> enabledAddons(ClientInfo info, Map<String, Long> server) {
        if (info.protocol() != Network.PROTOCOL) {
            return Set.of();
        }

        var enabled = new HashSet<String>();
        server.forEach((id, hash) -> {
            var addon = info.addons().get(id);
            if (addon != null && addon.schemaHash() == hash) {
                enabled.add(id);
            }
        });
        return Set.copyOf(enabled);
    }

    /**
     * Sends the hello request if the client has the channel, or the barrier ping if it does not yet. The ping is logged
     * at the debug level.
     *
     * @param attempt the handshake
     */
    private static void begin(Attempt attempt) {
        if (!attempt.isRunning()) {
            return;
        }

        if (Frames.canSend(attempt.listener)) {
            Handshake.request(attempt);
            return;
        }

        var id = Handshake.barrierId();
        attempt.barrier = id;
        attempt.sent(Stage.PING);
        AtlantisLogger.debug("Sent the barrier ping of the Atlantis handshake to {}: the client does not have the channel yet", attempt.listener.getOwner().getName());
        attempt.listener.send(new ClientboundPingPacket(id));
    }

    /**
     * Checks the channel again after the barrier pong: sends the hello request if the client has the channel now, or
     * finishes the handshake with {@link ClientInfo#NONE}. The result of the check is logged at the debug level.
     *
     * @param attempt the handshake
     * @param id the ID of the pong
     */
    private static void afterBarrier(Attempt attempt, int id) {
        if (!attempt.isRunning() || attempt.barrier != id) {
            return;
        }

        attempt.barrier = 0;
        var channel = Frames.canSend(attempt.listener);
        AtlantisLogger.debug("At the barrier pong of the Atlantis handshake, the client of {} {} the channel", attempt.listener.getOwner().getName(), channel ? "has" : "does not have");
        if (channel) {
            Handshake.request(attempt);
        } else {
            Handshake.finish(attempt, ClientInfo.NONE);
        }
    }

    /**
     * Sends the hello request: the Atlantis version and protocol version of this server, and the schema hash of each
     * of its addons that have messages. It records these addons as advertised to the connection, for
     * {@link #advertised}, and as the addons of the latest request, for {@link #enabledAddons(UUID)}. If the send
     * fails, the handshake finishes with {@link ClientInfo#NONE}.
     *
     * @param attempt the handshake
     */
    private static void request(Attempt attempt) {
        var server = attempt.server();
        var addons = AddonSchemas.current();
        attempt.session.advertise(addons.keySet());
        var body = new Hello.Request(Network.PROTOCOL, Atlantis.VERSION, addons);
        var frames = FrameWriter.write(FrameKind.HELLO_REQUEST, body::write, server.registryAccess(), PacketFlow.CLIENTBOUND);
        attempt.requested = true;
        attempt.sent(Stage.HELLO);
        if (!Frames.send(attempt.listener, frames)) {
            Handshake.finish(attempt, ClientInfo.NONE);
        }
    }

    /**
     * Handles a hello of a client: finishes the handshake of the connection with the info of the client. A hello that
     * no handshake waits for, or that cannot be read, is a bad frame. A hello that cannot be read also finishes the
     * handshake with {@link ClientInfo#NONE}.
     *
     * @param listener the server listener of the connection
     * @param connection the frame state of the connection
     * @param frame the hello
     * @throws BadFrameException if no handshake waits for the hello, or it cannot be read
     */
    private static void onHello(ServerCommonPacketListenerImpl listener, ConnectionFrames connection, FrameReader.Frame frame) {
        var session = connection.attached(Session.class);
        var attempt = session == null ? null : session.attempt;
        if (attempt == null || attempt.listener != listener || !attempt.requested || !attempt.isRunning()) {
            throw new BadFrameException("No handshake waits for a hello from " + listener.getOwner().getName());
        }

        ClientInfo info;
        try {
            info = Hello.Reply.read(frame).info();
        } catch (BadFrameException e) {
            Handshake.finish(attempt, ClientInfo.NONE);
            throw e;
        }

        Handshake.finish(attempt, info);
    }

    /**
     * Finishes a handshake once: records the info of the client for {@code LOG_IN}, logs it, and finishes the task, so
     * that the configuration goes on. The finish starts the next task, which can be the task of another mod: if it
     * throws, the error is logged and the client is disconnected, so that no error reaches the server tick.
     *
     * @param attempt the handshake
     * @param info the info of the client
     */
    private static void finish(Attempt attempt, ClientInfo info) {
        if (attempt.finished) {
            return;
        }

        attempt.finished = true;
        WAITING.remove(attempt);

        var listener = attempt.listener;
        var session = attempt.session;
        if (session.attempt != attempt) {
            return;
        }

        session.result = info;
        Handshake.log(listener.getOwner().getName(), info);
        if (!listener.isAcceptingMessages()) {
            return;
        }

        try {
            ((MixinServerConfigurationPacketListenerImplTasks) (Object) listener).atlantis$finishCurrentTask(HelloTask.TYPE);
        } catch (RuntimeException e) {
            AtlantisLogger.error("The configuration of " + listener.getOwner().getName() + " failed when the Atlantis hello finished", e);
            listener.disconnect(Strings.Network.JoinFailed.format().compile());
        }
    }

    /**
     * Logs the info of a client at the debug level, and one info line for each addon whose messages are off for it
     * because the client has another schema hash, or for all addons if the protocol versions differ.
     *
     * @param name the name of the player
     * @param info the info of the client
     */
    private static void log(String name, ClientInfo info) {
        AtlantisLogger.debug("The client of {} has Atlantis {}, protocol {} and the addons {}", name, info.atlantisVersion(), info.protocol(), info.addons());
        if (!info.hasAtlantis()) {
            return;
        }

        if (info.protocol() != Network.PROTOCOL) {
            AtlantisLogger.info("The client of {} has Atlantis {} with protocol {}, not {}, so no addon messages go to it", name, info.atlantisVersion(), info.protocol(),
                    Network.PROTOCOL);
            return;
        }

        AddonSchemas.current().forEach((id, hash) -> {
            var addon = info.addons().get(id);
            if (addon != null && addon.schemaHash() != hash) {
                AtlantisLogger.info("The client of {} has addon {} {} with other messages than this server, so its messages are off for the player", name, id, addon.version());
            }
        });
    }

    /**
     * @return a random ID for a barrier ping, never {@code 0} or {@code 0xFAB71C}
     */
    public static int barrierId() {
        int id;
        do {
            id = ThreadLocalRandom.current().nextInt();
        } while (id == NEOFORGE_PING || id == FABRIC_PING);
        return id;
    }

    /**
     * The info of the client of a player that logged in, and the session of the connection that owns it.
     *
     * @param owner the session of the connection that the player logged in with
     * @param info the info of the client
     */
    private record Entry(Session owner, ClientInfo info) {}

    /**
     * The stage of a handshake, for its timeout.
     */
    private enum Stage {

        /**
         * The server sent nothing yet.
         */
        STARTING,

        /**
         * The server sent the barrier ping and waits for its pong.
         */
        PING,

        /**
         * The server sent the hello request and waits for the hello.
         */
        HELLO
    }

    /**
     * The handshake state of one connection, an attachment of its {@link ConnectionFrames}. Its fields change on the
     * server thread, except when a task starts. The addons that are off can also change with a message that an addon
     * sends on another thread, so their methods are synchronized.
     */
    static final class Session implements AutoCloseable {

        private final UUID player;
        private final Set<String> advertised = ConcurrentHashMap.newKeySet();
        private volatile Set<String> latest = Set.of();
        private volatile Set<String> told = Set.of();
        private long seen;
        private volatile @Nullable Attempt attempt;
        private volatile @Nullable ClientInfo result;

        /**
         * Creates the state of a connection.
         *
         * @param player the UUID of the player of the connection
         */
        Session(UUID player) {
            this.player = player;
        }

        /**
         * Records the addons of a hello request: they join the addons that every request of the connection advertised,
         * and they replace the addons of the latest request. The client turns each of them on when it reads the request,
         * so it knows of none that is off.
         *
         * @param addons the IDs of the addons in the request
         */
        synchronized void advertise(Collection<String> addons) {
            this.advertised.addAll(addons);
            this.latest = Set.copyOf(addons);
            this.told = Set.of();
            this.seen = 0;
        }

        /**
         * Sends the addons of the latest request that are off, if the client does not know them yet, and then marks that
         * the synced values go to the client again ({@link SyncedValues#onAddonsChanged(ConnectionFrames, Set)}).
         *
         * @param frames the frame state of the connection
         * @param access the registries of the connection
         * @param send sends the data of frames to the client, and gives {@code true} if they were sent
         */
        synchronized void tellAddons(ConnectionFrames frames, RegistryAccess access, Predicate<List<byte[]>> send) {
            var changes = CHANGES.get();
            if (this.seen == changes) {
                return;
            }

            var off = this.latest.stream().filter(OFF::contains).collect(Collectors.toUnmodifiableSet());
            if (!off.equals(this.told)) {
                var data = FrameWriter.write(FrameKind.ADDONS_OFF, buffer -> Hello.writeIds(buffer, off), access, PacketFlow.CLIENTBOUND);
                if (!send.test(data)) {
                    return;
                }

                this.told = off;
                SyncedValues.onAddonsChanged(frames, off);
            }

            this.seen = changes;
        }

        /**
         * Forgets the handshake of the connection when it closes, and the info of its player if this connection owns
         * it. A player who disconnects during a reconfiguration thus loses the info that the reconfiguration kept,
         * because {@code LOG_OUT} does not fire again, while the close of another connection of the same player, such
         * as one that died in its configuration, never removes the info of the connection that the player is online
         * with.
         */
        @Override
        public void close() {
            var attempt = this.attempt;
            if (attempt != null) {
                WAITING.remove(attempt);
            }

            PLAYERS.computeIfPresent(this.player, (uuid, entry) -> entry.owner() == this ? null : entry);
        }
    }

    /**
     * One handshake: the hello task of one configuration of a connection.
     */
    static final class Attempt {

        private final ServerConfigurationPacketListenerImpl listener;
        private final Session session;
        private final long timeout;
        private volatile Stage stage = Stage.STARTING;
        private volatile long sentAt;
        private volatile int barrier;
        private boolean requested;
        private boolean finished;

        /**
         * Creates a handshake.
         *
         * @param listener the configuration listener of the connection
         * @param session the handshake state of the connection
         * @param timeout how long the server waits for an answer, in nanoseconds
         */
        Attempt(ServerConfigurationPacketListenerImpl listener, Session session, long timeout) {
            this.listener = listener;
            this.session = session;
            this.timeout = timeout;
        }

        /**
         * Records that the server sent the barrier ping or the hello request now, which starts the clock of the
         * timeout.
         *
         * @param stage the stage that the send starts
         */
        void sent(Stage stage) {
            this.sentAt = System.nanoTime();
            this.stage = stage;
        }

        /**
         * @return the server of the connection
         */
        MinecraftServer server() {
            return ((MixinServerCommonPacketListenerImpl) (Object) this.listener).atlantis$getServer();
        }

        /**
         * @return {@code true} if the handshake did not finish and its connection is open
         */
        boolean isRunning() {
            return !this.finished && this.listener.isAcceptingMessages();
        }
    }
}

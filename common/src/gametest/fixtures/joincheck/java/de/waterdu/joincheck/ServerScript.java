package de.waterdu.joincheck;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.level.runtime.RuntimeLevel;
import de.waterdu.atlantis.level.runtime.RuntimeLevelSpec;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.runtime.StorageMode;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.level.DimensionTypeReconfigureEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.AddonRequestException;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.internal.FrameConnection;
import de.waterdu.atlantis.network.internal.Frames;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.joincheck.network.JoinDone;
import de.waterdu.joincheck.network.JoinEcho;
import de.waterdu.joincheck.network.JoinPing;
import de.waterdu.joincheck.network.JoinPong;
import de.waterdu.joincheck.network.JoinReconfigured;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The server side of a join check. It follows the first player who logs in, and drives the steps of the cell:
 * <ul>
 *     <li>In single player: at the login, first checks that the integrated server has the static Atlantis level
 *     {@code atlantis:example} ({@code static_level}).</li>
 *     <li>For a client with Atlantis: waits up to the hold time until the client has the addon and can get frames,
 *     then one whole tick more, so that the synced values of the join go to the client first, and sends
 *     {@link JoinPing} ({@code handshake}). It records {@link JoinPong} ({@code to_server}) and answers
 *     {@link JoinEcho} with the nonce plus 1 ({@code request}), then sets the synced value to 7 ({@code synced_set}).
 *     For a reconfigure cell, it then adds a dimension type and a transient level with it, moves the player there
 *     ({@code reconfigure}), and at the next login checks the client info ({@code client_kept}) and the synced value.
 *     After one whole tick more, whose end sends the synced values again, it sends {@link JoinReconfigured}, and sets
 *     the value to 9 ({@code synced_after_reconfigure}). At the end it sends
 *     {@link JoinDone} and checks that the player stays connected for the hold time ({@code held}).</li>
 *     <li>For a vanilla client: records the join ({@code vanilla_joined}), and after the hold time checks that
 *     Atlantis sent no frame to the client ({@code nothing_sent}) and that the client is still connected
 *     ({@code held}).</li>
 * </ul>
 * All its state changes on the server thread. Its waits poll on the scheduler of the addon and continue on the server
 * thread, between two ticks.
 */
final class ServerScript {

    private static final long POLL_MILLIS = 250L;
    private static final int TICKS_BEFORE_NEXT_STEP = 2;
    private static final String RECONFIGURE_PATH = "reconfigure";
    private static final ResourceKey<Level> STATIC_LEVEL = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("atlantis", "example"));

    private final CellKind kind;
    private final JoinCheckProperties properties;
    private final Verdict verdict;
    private final Synced.PerPlayer<Integer> value;
    private final AddonContext context;
    private final long nonce = ThreadLocalRandom.current().nextLong(1L, Long.MAX_VALUE);
    private @Nullable UUID playerId;
    private @Nullable Connection connection;
    private @Nullable ScheduledFuture<?> poll;
    private @Nullable ResourceKey<Level> reconfigureLevel;
    private long loggedInAt;
    private boolean valueSet;
    private boolean reconfigured;

    /**
     * Creates the script.
     *
     * @param kind the kind of the cell
     * @param properties the properties of the check
     * @param verdict the verdict of the server side
     * @param value the synced value of the addon
     */
    private ServerScript(CellKind kind, JoinCheckProperties properties, Verdict verdict, Synced.PerPlayer<Integer> value) {
        this.kind = kind;
        this.properties = properties;
        this.verdict = verdict;
        this.value = value;
        this.context = AddonContext.of(JoinCheck.ID);
    }

    /**
     * Writes the first verdict of the server side and registers the listeners and handlers of the cell.
     *
     * @param kind the kind of the cell
     * @param properties the properties of the check
     * @param gameFolder the game folder of the process
     * @param value the synced value of the addon
     */
    static void start(CellKind kind, JoinCheckProperties properties, Path gameFolder, Synced.PerPlayer<Integer> value) {
        var verdict = new Verdict(gameFolder, properties, Verdict.Side.SERVER, kind.serverSteps(), JoinCheck.writer());
        var script = new ServerScript(kind, properties, verdict, value);

        Mods.modLoader().event(UEvent.LOG_IN).listen(script::onLogIn);
        Mods.modLoader().event(UEvent.LOG_OUT).listen(script::onLogOut);

        if (kind == CellKind.VANILLA_CLIENT) {
            return;
        }

        Network.onServer(JoinPong.class, script::onPong);
        Network.onRequest(JoinEcho.class, script::onEcho);

        if (kind == CellKind.RECONFIGURE) {
            Mods.modLoader().event(UEvent.RUNTIME_LEVEL_RECONFIGURE_POST).listen(script::onReconfigured);
        }
    }

    /**
     * Starts the steps for the first player who logs in, and continues a reconfigure cell when that player logs in
     * again after its reconfiguration.
     *
     * @param payload the event
     * @return {@link InteractionResult#PASS}
     */
    private InteractionResult onLogIn(PlayerEventPayload.LogIn payload) {
        if (!(payload.player() instanceof ServerPlayer player) || !this.verdict.isRunning()) {
            return InteractionResult.PASS;
        }

        if (this.playerId == null) {
            this.playerId = player.getUUID();
            this.loggedInAt = System.nanoTime();
            this.connection = ServerScript.connection(player);

            if (this.kind == CellKind.SINGLE) {
                this.checkStaticLevel(player.server);
            }

            if (this.kind == CellKind.VANILLA_CLIENT) {
                this.onVanillaJoined(player);
            } else {
                this.poll = this.pollOnServer(this::handshake);
            }

            return InteractionResult.PASS;
        }

        if (player.getUUID().equals(this.playerId) && this.reconfigureLevel != null) {
            this.onLogInAfterReconfiguration(player);
        }

        return InteractionResult.PASS;
    }

    /**
     * Records if the integrated server has the static Atlantis level {@code atlantis:example}, so that a single-player
     * cell does not pass without a level that could bring up the experimental settings warning.
     *
     * @param server the integrated server
     */
    private void checkStaticLevel(MinecraftServer server) {
        var found = server.getLevel(STATIC_LEVEL) != null;
        this.verdict.record(Steps.STATIC_LEVEL, found, "The integrated server " + (found ? "has" : "does not have") + " the static Atlantis level " + STATIC_LEVEL.location());
    }

    /**
     * Fails the step that the server waits for when the player of the check leaves, unless a reconfiguration takes
     * the player out of the world.
     *
     * @param payload the event
     * @return {@link InteractionResult#PASS}
     */
    private InteractionResult onLogOut(PlayerEventPayload.LogOut payload) {
        var player = payload.player();
        if (!player.getUUID().equals(this.playerId) || RuntimeDimensionTypes.isReconfiguring(player.getUUID())) {
            return InteractionResult.PASS;
        }

        this.cancelPoll();
        this.verdict.failWaiting("The player left " + this.millisSinceLogIn() + " ms after the login, before this step");
        return InteractionResult.PASS;
    }

    /**
     * Checks once if the client of the player has the addon and can get frames. When it can, sends the ping after the
     * next whole tick, whose end sends the synced values of the join. Fails {@code handshake} when the hold time passed
     * without it.
     */
    private void handshake() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning() || this.verdict.recorded(Steps.HANDSHAKE)) {
            this.cancelPoll();
            return;
        }

        var info = player.client();
        if (info.hasAddon(JoinCheck.ID) && Frames.canSend(player.connection)) {
            this.cancelPoll();
            this.afterNextTick(player.server, this::sendPing);
            return;
        }

        if (this.millisSinceLogIn() >= this.properties.holdMillis()) {
            this.cancelPoll();
            var reasons = new ArrayList<String>();
            if (!info.hasAddon(JoinCheck.ID)) {
                reasons.add("the client does not have the addon");
            }

            if (!Frames.canSend(player.connection)) {
                reasons.add("the client cannot get frames");
            }

            this.verdict.record(Steps.HANDSHAKE, false, "After " + this.properties.holdSeconds() + " s " + String.join(" and ", reasons) + ". The client info is " + ServerScript.describe(info));
        }
    }

    /**
     * Sends the ping and records {@code handshake}. Runs on the server thread.
     */
    private void sendPing() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        var info = player.client();
        var sent = Network.toClient(player, new JoinPing(this.nonce));
        var detail = sent ? "The client has the addon (" + ServerScript.describe(info) + "), and the ping went out " + this.millisSinceLogIn() + " ms after the login" : "The ping could not go out to the client, whose info is " + ServerScript.describe(info);
        this.verdict.record(Steps.HANDSHAKE, sent, detail);
    }

    /**
     * Records the pong of the client, and sets the synced value when the request also passed.
     *
     * @param player the player who sent the pong
     * @param pong the pong
     */
    private void onPong(ServerPlayer player, JoinPong pong) {
        if (!player.getUUID().equals(this.playerId) || this.verdict.recorded(Steps.TO_SERVER)) {
            return;
        }

        var passed = this.verdict.record(Steps.TO_SERVER, pong.nonce() == this.nonce, "The pong came with nonce " + pong.nonce() + ", and the ping had " + this.nonce);
        if (passed) {
            this.setValueWhenReady(player);
        }
    }

    /**
     * Answers the echo request of the client with the nonce plus 1, and sets the synced value when the pong also came.
     * The request fails if the nonce is wrong, or if {@code atlantis.joincheck.break} names {@code request}.
     *
     * @param player the player who sent the request
     * @param echo the request
     * @return the nonce plus 1
     * @throws AddonRequestException if the request is not from the player of the check, has the wrong nonce, or
     *     breaks on purpose
     */
    private Long onEcho(ServerPlayer player, JoinEcho echo) {
        if (!player.getUUID().equals(this.playerId)) {
            throw new AddonRequestException("This player is not the player of the join check");
        }

        if (!this.verdict.recorded(Steps.REQUEST)) {
            this.verdict.record(Steps.REQUEST, echo.nonce() == this.nonce, "The request came with nonce " + echo.nonce() + ", and the ping had " + this.nonce);
        }

        if (this.properties.breaks(Steps.REQUEST)) {
            throw new AddonRequestException("The join check breaks this request on purpose");
        }

        if (!this.verdict.passed(Steps.REQUEST)) {
            throw new AddonRequestException("The request has the wrong nonce");
        }

        this.setValueWhenReady(player);
        return echo.nonce() + 1;
    }

    /**
     * Sets the synced value to 7 once the pong and the request passed, then continues after the end of the next tick,
     * which sends the value: with the reconfiguration in a reconfigure cell, else with the end.
     *
     * @param player the player of the check
     */
    private void setValueWhenReady(ServerPlayer player) {
        if (this.valueSet || !this.verdict.passed(Steps.TO_SERVER) || !this.verdict.passed(Steps.REQUEST)) {
            return;
        }

        this.valueSet = true;
        this.value.set(player, JoinCheck.SET_VALUE);

        var now = this.value.get(player);
        if (!this.verdict.record(Steps.SYNCED_SET, now == JoinCheck.SET_VALUE, "The server set the value to " + JoinCheck.SET_VALUE + ", and it reads " + now)) {
            return;
        }

        this.afterNextTick(player.server, this.kind == CellKind.RECONFIGURE ? this::reconfigure : this::finish);
    }

    /**
     * Turns on runtime dimension types, adds a dimension type with a key of its own, creates a transient superflat
     * level with it, and moves the player there. The move reconfigures the player, because its client does not have
     * the type.
     */
    private void reconfigure() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        Settings.get().setRuntimeDimensionTypesEnabled(true);

        var type = player.server.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.OVERWORLD);
        var typeKey = ResourceLocation.fromNamespaceAndPath(JoinCheck.ID, RECONFIGURE_PATH + "_" + System.currentTimeMillis());
        var levelKey = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(JoinCheck.ID, RECONFIGURE_PATH));
        var spec = RuntimeLevelSpec.builder(levelKey)
                .generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone")
                .dimensionType(ResourceKey.create(Registries.DIMENSION_TYPE, typeKey))
                .storage(StorageMode.TRANSIENT)
                .build();
        this.reconfigureLevel = levelKey;

        RuntimeDimensionTypes.add(typeKey, type)
                .thenCompose(holder -> RuntimeLevels.create(spec))
                .whenComplete(this::moveInto);
    }

    /**
     * Moves the player into the runtime level, or fails {@code reconfigure} if the level could not be made. Runs on
     * the server thread.
     *
     * @param level the runtime level, or {@code null} if it could not be made
     * @param error why the level could not be made, or {@code null}
     */
    private void moveInto(@Nullable RuntimeLevel level, @Nullable Throwable error) {
        if (!this.verdict.isRunning()) {
            return;
        }

        var serverLevel = level == null ? null : level.level();
        if (serverLevel == null) {
            var cause = error instanceof CompletionException completion && completion.getCause() != null ? completion.getCause() : error;
            this.verdict.record(Steps.RECONFIGURE, false, "The runtime level could not be made: " + (cause == null ? "it has no level" : cause.toString()));
            return;
        }

        var player = this.player();
        if (player == null) {
            return;
        }

        try {
            player.teleportTo(serverLevel, 0.5, serverLevel.getMinBuildHeight() + 5, 0.5, player.getYRot(), player.getXRot());
        } catch (RuntimeException e) {
            TridentLogger.error("The join check could not move the player into " + serverLevel.dimension().location(), e);
            this.verdict.record(Steps.RECONFIGURE, false, "The move into " + serverLevel.dimension().location() + " failed: " + e);
            return;
        }

        TridentLogger.info("The join check moved the player into {}, which reconfigures it", serverLevel.dimension().location());
    }

    /**
     * Records {@code reconfigure} when Atlantis placed the player of the check in the runtime level after its
     * reconfiguration. The login of the player follows.
     *
     * @param payload the event
     * @return {@link InteractionResult#PASS}
     */
    private InteractionResult onReconfigured(DimensionTypeReconfigureEventPayload.Post payload) {
        if (!payload.player().getUUID().equals(this.playerId) || !payload.target().equals(this.reconfigureLevel)) {
            return InteractionResult.PASS;
        }

        this.reconfigured = true;
        this.verdict.record(Steps.RECONFIGURE, true, "Atlantis reconfigured the player and placed it in " + payload.target().location() + " " + this.millisSinceLogIn() + " ms after the first login");
        return InteractionResult.PASS;
    }

    /**
     * Checks the player after its reconfiguration: the client info still has the addon, and the synced value is still
     * 7. Then continues with {@link #setValueAfterReconfiguration()} after the next whole tick, whose end sends the
     * synced values to the client again.
     *
     * @param player the player after its reconfiguration
     */
    private void onLogInAfterReconfiguration(ServerPlayer player) {
        if (this.verdict.recorded(Steps.CLIENT_KEPT)) {
            return;
        }

        if (!this.reconfigured) {
            this.verdict.record(Steps.RECONFIGURE, false, "The player logged in again, but Atlantis did not place it in " + this.reconfigureLevel);
            return;
        }

        var info = player.client();
        if (!this.verdict.record(Steps.CLIENT_KEPT, info.hasAddon(JoinCheck.ID), "After the reconfiguration the client info is " + ServerScript.describe(info))) {
            return;
        }

        var kept = this.value.get(player);
        if (kept != JoinCheck.SET_VALUE) {
            this.verdict.record(Steps.SYNCED_AFTER_RECONFIGURE, false, "After the reconfiguration the value is " + kept + ", not " + JoinCheck.SET_VALUE);
            return;
        }

        this.afterNextTick(player.server, this::setValueAfterReconfiguration);
    }

    /**
     * Sends {@link JoinReconfigured}, so that the client reads its value before 9 comes, sets the value to 9, and
     * continues with the end after the next tick. Runs on the server thread.
     */
    private void setValueAfterReconfiguration() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        if (!Network.toClient(player, new JoinReconfigured())) {
            this.verdict.record(Steps.SYNCED_AFTER_RECONFIGURE, false, "After the reconfiguration JoinReconfigured could not go out to the client");
            return;
        }

        this.value.set(player, JoinCheck.RECONFIGURED_VALUE);

        var now = this.value.get(player);
        if (this.verdict.record(Steps.SYNCED_AFTER_RECONFIGURE, now == JoinCheck.RECONFIGURED_VALUE, "The value kept " + JoinCheck.SET_VALUE + " through the reconfiguration; the server set it to " + JoinCheck.RECONFIGURED_VALUE + ", and it reads " + now)) {
            this.afterNextTick(player.server, this::finish);
        }
    }

    /**
     * Sends {@link JoinDone} to the client and starts the hold. Runs on the server thread.
     */
    private void finish() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        if (!Network.toClient(player, new JoinDone())) {
            TridentLogger.warn("The join check could not send JoinDone to the client");
        }

        this.hold();
    }

    /**
     * Records the join of a vanilla client, and checks it again after the hold time.
     *
     * @param player the player
     */
    private void onVanillaJoined(ServerPlayer player) {
        var info = player.client();
        if (this.verdict.record(Steps.VANILLA_JOINED, !info.hasAtlantis(), "A player joined, with the client info " + ServerScript.describe(info))) {
            this.hold();
        }
    }

    /**
     * Waits for {@code held}, and checks the player again after the hold time. A logout during the hold fails
     * {@code held}.
     */
    private void hold() {
        this.verdict.waitFor(Steps.HELD);
        this.context.scheduler().schedule(() -> this.context.serverExecutor().execute(this::onHeld), this.properties.holdSeconds(), TimeUnit.SECONDS);
    }

    /**
     * Checks that the player is still connected after the hold time, and for a vanilla client that Atlantis sent no
     * frame to it. Then ends the server side. Runs on the server thread.
     */
    private void onHeld() {
        if (!this.verdict.isRunning()) {
            return;
        }

        var player = this.player();
        var connection = this.connection;
        if (player == null || connection == null || !connection.isConnected()) {
            this.verdict.failWaiting("The player is not connected " + this.millisSinceLogIn() + " ms after the login");
            return;
        }

        if (this.kind == CellKind.VANILLA_CLIENT) {
            var frames = ((FrameConnection) connection).atlantis$existingFrames();
            var sent = frames == null ? 0L : frames.sentFrames();
            var detail = frames == null ? "The connection has no Atlantis frame state" : "Atlantis sent " + sent + " frames on the connection";
            if (!this.verdict.record(Steps.NOTHING_SENT, sent == 0L, detail)) {
                return;
            }
        }

        this.verdict.record(Steps.HELD, true, "The player stayed connected for the hold time, " + this.millisSinceLogIn() + " ms after the login");
        this.verdict.finish();
    }

    /**
     * Runs a task on the server thread after each poll interval, until {@link #cancelPoll()}.
     *
     * @param task the task
     * @return the future of the poll
     */
    private ScheduledFuture<?> pollOnServer(Runnable task) {
        return this.context.scheduler().scheduleAtFixedRate(() -> this.context.serverExecutor().execute(task), 0L, POLL_MILLIS, TimeUnit.MILLISECONDS);
    }

    /**
     * Runs a task once on the server thread, between two ticks, after the end of at least one whole tick from now. So
     * the synced values that were set before go to the client first, at the end of that tick.
     *
     * @param server the server
     * @param task the task
     */
    private void afterNextTick(MinecraftServer server, Runnable task) {
        var due = server.getTickCount() + TICKS_BEFORE_NEXT_STEP;
        var ran = new AtomicBoolean();
        this.poll = this.pollOnServer(() -> {
            if (server.getTickCount() < due || ran.getAndSet(true)) {
                return;
            }

            this.cancelPoll();
            task.run();
        });
    }

    /**
     * Stops the poll, if one runs.
     */
    private void cancelPoll() {
        var poll = this.poll;
        if (poll != null) {
            poll.cancel(false);
            this.poll = null;
        }
    }

    /**
     * @return the player of the check while it is online, or {@code null}
     */
    private @Nullable ServerPlayer player() {
        var server = ServerUtils.server();
        var id = this.playerId;
        if (server == null || id == null) {
            return null;
        }

        var player = server.getPlayerList().getPlayer(id);
        return player == null || player.hasDisconnected() ? null : player;
    }

    /**
     * @return the time from the first login of the player of the check, in milliseconds
     */
    private long millisSinceLogIn() {
        return (System.nanoTime() - this.loggedInAt) / 1_000_000L;
    }

    /**
     * Gives the network connection of a player.
     *
     * @param player the player
     * @return the connection, or {@code null} if the player has none
     */
    private static @Nullable Connection connection(ServerPlayer player) {
        var listener = player.connection;
        if (listener == null) {
            return null;
        }
        return ((MixinServerCommonPacketListenerImpl) (Object) listener).atlantis$getConnection();
    }

    /**
     * Describes the client info of a player for a detail.
     *
     * @param info the client info
     * @return the description, without the player name
     */
    private static String describe(ClientInfo info) {
        if (!info.hasAtlantis()) {
            return "without Atlantis";
        }
        return "Atlantis " + info.atlantisVersion() + ", protocol " + info.protocol() + ", addons " + info.addons().keySet();
    }
}

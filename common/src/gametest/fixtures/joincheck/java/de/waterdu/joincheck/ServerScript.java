package de.waterdu.joincheck;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.level.runtime.RuntimeLevel;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.runtime.spec.StorageMode;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.level.DimensionTypeReconfigureEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.AddonRequestException;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.occasion.Occasion;
import de.waterdu.atlantis.occasion.OccasionManager;
import de.waterdu.atlantis.occasion.OccasionMark;
import de.waterdu.atlantis.occasion.OccasionType;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.joincheck.network.JoinDone;
import de.waterdu.joincheck.network.JoinEcho;
import de.waterdu.joincheck.network.JoinPing;
import de.waterdu.joincheck.network.JoinPong;
import de.waterdu.joincheck.network.JoinReconfigured;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Objects;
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
 *     <li>In the first run of a crash cell: puts the player and a member who never comes into the arena of an occasion with a
 *     type ({@code arena}), saves the world and checks the player file ({@code arena_saved}). The runner then kills the
 *     server. In the second run, checks that the file still has the player in the arena ({@code arena_kept}) and that the
 *     player waits at the recovery position ({@code recovered}). Then removes the other member, and checks that the occasion
 *     goes on with the player in the arena ({@code resumed}), before the steps for a client with Atlantis.</li>
 *     <li>In the two runs of a reopen cell: the steps of a crash cell in single player, with the data of the host in
 *     {@code level.dat}. The occasion of the host has no type, so the host stays at the recovery position. An occasion with a
 *     type and without members resumes at the start. The second run then gives the host items and experience, reconfigures
 *     the host as a reconfigure cell does, and checks that the host has exactly those and is in the runtime level
 *     ({@code host_kept}).</li>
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
    private static final int PLATFORM_Y = 200;
    private static final int ARENA_OFFSET = 200;
    private static final int RECOVERY_OFFSET = -200;
    private static final int GIVEN_ITEMS = 3;
    private static final int GIVEN_LEVELS = 5;
    private static final PlayerReference ABSENT = PlayerReference.get(UUID.fromString("5f0e7c1a-7f0d-4c57-9d5e-0a1b2c3d4e5f"));
    private static final Duration REJOIN_WINDOW = Duration.ofMinutes(30);
    private static final String STARTS = "starts";
    private static final String TICK = "tick";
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
    private @Nullable String given;
    private @Nullable OccasionType match;
    private @Nullable Occasion resumed;
    private boolean timeKept;
    private long loggedInAt;
    private boolean valueSet;
    private boolean reconfigured;
    private boolean seenOff;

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

        if (kind.crashes()) {
            script.match = OccasionType.register(JoinCheck.ID + ":match", script::buildMatch);
        }

        if (kind == CellKind.VANILLA_CLIENT || kind == CellKind.CRASH || kind == CellKind.REOPEN) {
            return;
        }

        Network.onServer(JoinPong.class, script::onPong);
        Network.onRequest(JoinEcho.class, script::onEcho);

        if (kind.reconfigures()) {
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

            if (this.kind.singlePlayer()) {
                this.checkStaticLevel(player.server);
            }

            switch (this.kind) {
                case VANILLA_CLIENT -> this.onVanillaJoined(player);
                case CRASH, REOPEN -> this.enterArena(player);
                case CRASHED, REOPENED -> this.checkSavedArena(player);
                default -> this.poll = this.pollOnServer(this::handshake);
            }

            return InteractionResult.PASS;
        }

        if (player.getUUID().equals(this.playerId) && this.reconfigureLevel != null) {
            this.onLogInAfterReconfiguration(player);
        }

        return InteractionResult.PASS;
    }

    /**
     * Adds the moment of the occasion with a type. It counts its starts and its ticks in the data of the occasion, so that the
     * {@code onResume} can compare the time that Atlantis restored.
     *
     * @param builder the builder
     * @param data the data of the occasion
     */
    private void buildMatch(Occasion.Builder builder, CompoundTag data) {
        var server = Objects.requireNonNull(ServerUtils.server(), "server");
        builder.recoveryPosition(ServerScript.position(server, RECOVERY_OFFSET)).rejoinWindow(REJOIN_WINDOW)
                .newMoment("fight").startPosition(ServerScript.position(server, ARENA_OFFSET))
                .onStart(moment -> data.putInt(STARTS, data.getInt(STARTS) + 1))
                .onTick((tick, moment) -> data.putLong(TICK, tick))
                .onResume(moment -> {
                    this.resumed = moment.occasion();
                    this.timeKept = moment.currentTick() > 0 && moment.currentTick() == data.getLong(TICK);
                })
                .build();
    }

    /**
     * Makes a floor at the arena and at the recovery position, builds an occasion with them, moves the player to its start,
     * and continues with {@link #saveArena()} after the next tick.
     *
     * @param player the player of the check
     */
    private void enterArena(ServerPlayer player) {
        var arena = ServerScript.position(player.server, ARENA_OFFSET);
        var recovery = ServerScript.position(player.server, RECOVERY_OFFSET);
        ServerScript.buildFloor(player.server, arena);
        ServerScript.buildFloor(player.server, recovery);

        var typed = Objects.requireNonNull(this.match, "match").start(new CompoundTag());
        var occasion = this.kind == CellKind.CRASH ? typed : Occasion.builder().recoveryPosition(recovery).newMoment().startPosition(arena).build().build();
        occasion.addMembers(player);
        if (occasion == typed) {
            occasion.addMembers(ABSENT);
        }

        occasion.teleportAllToStart();

        if (this.verdict.record(Steps.ARENA, occasion.isMember(player) && ServerScript.isAt(player.position(), arena), "The player is at " + player.position() + ", and the arena is at " + ServerScript.describe(arena))) {
            this.afterNextTick(player.server, this::saveArena);
        }
    }

    /**
     * Saves the world as {@code save-all flush} does, checks the saved player and ends the first run. Runs on the server
     * thread.
     */
    private void saveArena() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        player.server.saveEverything(true, true, true);

        if (this.recordSavedInArena(player, Steps.ARENA_SAVED)) {
            this.verdict.finish();
        }
    }

    /**
     * Checks at the login after the crash, before any save of this run, that the saved player is still in the arena. Then
     * continues with {@link #checkRecovery()} after the next tick, because the login listener of an addon can run before the
     * recovery.
     *
     * @param player the player of the check
     */
    private void checkSavedArena(ServerPlayer player) {
        if (this.recordSavedInArena(player, Steps.ARENA_KEPT)) {
            this.afterNextTick(player.server, this::checkRecovery);
        }
    }

    /**
     * Checks after the crash that the login put the player at the recovery position, and that their occasion waits for the
     * other member in a crash cell. Then removes that member, so that the occasion resumes at the next tick. Runs on the
     * server thread.
     */
    private void checkRecovery() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        var recovery = ServerScript.position(player.server, RECOVERY_OFFSET);
        var occasion = OccasionManager.getFor(PlayerReference.get(player));
        var waits = occasion != null && occasion.waiting();
        var expected = this.kind == CellKind.CRASHED ? waits : occasion == null;
        var recovered = expected && ServerScript.isAt(player.position(), recovery);
        if (!this.verdict.record(Steps.RECOVERED, recovered, "The player is at " + player.position() + " and " + (occasion == null ? "in no occasion" : waits ? "waits" : "in an occasion that runs") + ", and the recovery position is at " + ServerScript.describe(recovery))) {
            return;
        }

        if (occasion != null) {
            occasion.removeMember(ABSENT);
        }

        this.afterNextTick(player.server, this::checkResumed);
    }

    /**
     * Checks after the crash that the occasion with a type goes on from its checkpoint: its {@code onResume} ran, its
     * {@code onStart} did not run again, and its time went on from the one that the first run saved. In a crash cell, the
     * player must be in the arena again. Then starts the steps for a client with Atlantis. Runs on the server thread.
     */
    private void checkResumed() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        var occasion = this.resumed;
        var starts = occasion == null ? 0 : occasion.data().getInt(STARTS);
        var runs = occasion != null && !occasion.waiting() && starts == 1 && this.timeKept;
        var inPlace = this.kind != CellKind.CRASHED || occasion != null && occasion.isMember(player) && ServerScript.isAt(player.position(), ServerScript.position(player.server, ARENA_OFFSET));
        var detail = occasion == null ? "No occasion resumed" : "The occasion is at tick " + occasion.currentTick() + ", its time was " + (this.timeKept ? "" : "not ") + "kept, it had " + starts + " starts, and the player is at " + player.position();
        if (this.verdict.record(Steps.RESUMED, runs && inPlace, detail)) {
            this.poll = this.pollOnServer(this::handshake);
        }
    }

    /**
     * Records if the saved data holds the player in the arena and the mark of an occasion. The login of a host reads
     * {@code level.dat}, and the login of any other player reads the player file.
     *
     * @param player the player of the check
     * @param step the name of the step
     * @return {@code true} if the step passed
     */
    private boolean recordSavedInArena(ServerPlayer player, String step) {
        var host = this.kind.singlePlayer();
        var file = host ? player.server.getWorldPath(LevelResource.LEVEL_DATA_FILE) : player.server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(player.getUUID() + ".dat");
        try {
            var root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            var saved = host ? root.getCompound("Data").getCompound("Player") : root;
            var position = saved.getList("Pos", Tag.TAG_DOUBLE);
            var at = new Vec3(position.getDouble(0), position.getDouble(1), position.getDouble(2));
            var mark = OccasionMark.read(saved);
            var passed = mark != null && mark.recovery() != null && ServerScript.isAt(at, ServerScript.position(player.server, ARENA_OFFSET));
            return this.verdict.record(step, passed, file.getFileName() + " has the position " + at + " and the mark " + saved.get(OccasionMark.KEY));
        } catch (IOException e) {
            TridentLogger.error("The join check could not read " + file, e);
            return this.verdict.record(step, false, file.getFileName() + " could not be read: " + e);
        }
    }

    /**
     * Gives a position high above the world spawn. It is the same in both runs of a crash cell, because the world is.
     *
     * @param server the server
     * @param offset the distance from the world spawn on the x-axis, in blocks
     * @return the position
     */
    private static LevelPosition position(MinecraftServer server, int offset) {
        var level = server.overworld();
        var spawn = level.getSharedSpawnPos();
        return LevelPosition.of(level.dimension().location().toString(), spawn.getX() + offset + 0.5, PLATFORM_Y, spawn.getZ() + 0.5);
    }

    /**
     * Makes a stone floor below a position, so that a player who stands there does not fall.
     *
     * @param server the server
     * @param position the position
     */
    private static void buildFloor(MinecraftServer server, LevelPosition position) {
        var center = position.position().getBlockPos().below();
        for (var pos : BlockPos.betweenClosed(center.offset(-2, 0, -2), center.offset(2, 0, 2))) {
            server.overworld().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        }
    }

    /**
     * Checks if a place is at a position.
     *
     * @param place the place
     * @param position the position
     * @return {@code true} if they are less than 2 blocks apart
     */
    private static boolean isAt(Vec3 place, LevelPosition position) {
        return place.distanceTo(new Vec3(position.x(), position.y(), position.z())) < 2;
    }

    /**
     * Describes a position for a detail.
     *
     * @param position the position
     * @return the coordinates
     */
    private static String describe(LevelPosition position) {
        return "(" + position.x() + ", " + position.y() + ", " + position.z() + ")";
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
     * which sends the value: with the reconfiguration in a reconfigure cell, with {@link #turnAddonOff()} in a cell of a
     * client and a server, else with the end.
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

        Runnable next = switch (this.kind) {
            case RECONFIGURE, REOPENED -> this::reconfigure;
            case PAIR -> this::turnAddonOff;
            default -> this::finish;
        };
        this.afterNextTick(player.server, next);
    }

    /**
     * Turns the messages and synced values of the check addon off, as an unload does, and checks that no message goes out.
     * Continues with {@link #turnAddonOn()} when the client selects another hotbar slot, which tells that it saw the off
     * state. No message of the addon can tell it. The limit is the time of the cell. Runs on the server thread.
     */
    private void turnAddonOff() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        Handshake.turnOff(JoinCheck.ID);
        if (player.client().hasAddon(JoinCheck.ID) || Network.toClient(player, new JoinPing(this.nonce))) {
            this.verdict.record(Steps.ADDON_OFF, false, "While the addon is off, a message went out to the client");
            return;
        }

        this.verdict.waitFor(Steps.ADDON_OFF);
        var slot = player.getInventory().selected;
        this.poll = this.pollOnServer(() -> this.turnAddonOnWhenSeen(slot));
    }

    /**
     * Turns the addon on once the client selected another hotbar slot. Runs on the server thread.
     *
     * @param slot the slot that was selected when the addon went off
     */
    private void turnAddonOnWhenSeen(int slot) {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            this.cancelPoll();
            return;
        }

        if (player.getInventory().selected != slot && !this.seenOff) {
            this.seenOff = true;
            this.cancelPoll();
            this.turnAddonOn();
        }
    }

    /**
     * Turns the messages and synced values of the check addon on again, and sends a second ping, which the client checks,
     * before the end of the tick. Then continues with the end after the next tick. Runs on the server thread.
     */
    private void turnAddonOn() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        Handshake.turnOn(JoinCheck.ID);
        var sent = Network.toClient(player, new JoinPing(this.nonce));
        if (this.verdict.record(Steps.ADDON_OFF, sent, "No message went out while the addon was off. The client saw it, and after that " + (sent ? "a message" : "no message") + " went out")) {
            this.afterNextTick(player.server, this::finish);
        }
    }

    /**
     * Turns on runtime dimension types, adds a dimension type with a key of its own, creates a transient superflat
     * level with it, and moves the player there. The move reconfigures the player, because its client does not have
     * the type. The host of a reopen cell first gets items and experience.
     */
    private void reconfigure() {
        var player = this.player();
        if (player == null || !this.verdict.isRunning()) {
            return;
        }

        if (this.kind == CellKind.REOPENED) {
            player.getInventory().add(new ItemStack(Items.DIAMOND, GIVEN_ITEMS));
            player.getEnderChestInventory().addItem(new ItemStack(Items.EMERALD, GIVEN_ITEMS));
            player.giveExperienceLevels(GIVEN_LEVELS);
            this.given = ServerScript.belongings(player);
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
     * Describes what a player has, so that two times can be compared.
     *
     * @param player the player
     * @return the items of the inventory and of the ender chest, and the experience levels
     */
    private static String belongings(ServerPlayer player) {
        var inventory = ContainerHelper.saveAllItems(new CompoundTag(), ServerScript.items(player.getInventory()), player.registryAccess());
        var enderChest = ContainerHelper.saveAllItems(new CompoundTag(), ServerScript.items(player.getEnderChestInventory()), player.registryAccess());
        return "the inventory " + inventory + ", the ender chest " + enderChest + " and " + player.experienceLevel + " levels";
    }

    /**
     * Copies the slots of a container.
     *
     * @param container the container
     * @return the stacks, also the empty ones
     */
    private static NonNullList<ItemStack> items(Container container) {
        var items = NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
        for (var slot = 0; slot < items.size(); slot++) {
            items.set(slot, container.getItem(slot));
        }

        return items;
    }

    /**
     * Records {@code host_kept}: the host has exactly what the server gave them before the reconfiguration, and is in the
     * runtime level, so that no old mark of an occasion moved them. Vanilla gives the host the data from the open of the
     * world instead.
     *
     * @param player the host after the reconfiguration
     * @return {@code true} if the step passed
     */
    private boolean recordHostKept(ServerPlayer player) {
        var has = ServerScript.belongings(player);
        var level = player.level().dimension();
        var kept = has.equals(this.given) && level.equals(this.reconfigureLevel);
        return this.verdict.record(Steps.HOST_KEPT, kept, "Before the reconfiguration the host had " + this.given + ". Now the host has " + has + " and is in " + level.location());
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

        if (this.kind == CellKind.REOPENED && !this.recordHostKept(player)) {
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

package de.waterdu.joincheck;

import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.joincheck.network.JoinDone;
import de.waterdu.joincheck.network.JoinEcho;
import de.waterdu.joincheck.network.JoinPing;
import de.waterdu.joincheck.network.JoinPong;
import de.waterdu.joincheck.network.JoinReconfigured;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The client side of a join check. Only this class and {@link RefusedWorlds} use client classes, and only
 * {@link JoinCheck} on a client calls it, so a dedicated server never loads them.
 * <ul>
 *     <li>On a server with Atlantis: its value listener checks that the first value from the server is 0
 *     ({@code synced_default}), and then records 7 ({@code synced_value}). On {@link JoinPing} it checks that 0 came
 *     first and records the ping ({@code to_client}), sends {@link JoinPong}, and checks that the reply to
 *     {@link JoinEcho} is the nonce plus 1 ({@code request_reply}). In a reconfigure cell 7 must come again before
 *     {@link JoinReconfigured}, and 9 after it ({@code synced_after_reconfigure}). When each other
 *     step passed and {@link JoinDone} came, it checks that the client stays in the game for the hold time
 *     ({@code held}).</li>
 *     <li>In single player: first waits until the title screen is open, and creates and opens the flat world
 *     {@code joincheck} through the screen of a new world, which shows the experimental settings warning for a world
 *     that is not stable. A single cell runs {@link RefusedWorlds} before that. Its integrated server runs the server
 *     side. In the second run of a reopen cell it opens that world from the disk instead, as the list of worlds does.</li>
 *     <li>On a vanilla server: records the join on a server with the brand {@code vanilla} ({@code joined}), and after
 *     the hold time checks that Atlantis sent no frame to the server ({@code nothing_sent}) and that the client is
 *     still connected ({@code held}).</li>
 * </ul>
 * A disconnected screen fails the step that the client waits for. All its state changes on the client main thread.
 * Its poll runs on the scheduler of the addon and continues on the client main thread.
 */
final class ClientScript {

    private static final long POLL_MILLIS = 250L;
    private static final String WORLD_NAME = "joincheck";
    private static final String VANILLA_BRAND = "vanilla";
    private static final Component CREATE = Component.translatable("selectWorld.create");

    private final CellKind kind;
    private final JoinCheckProperties properties;
    private final Verdict verdict;
    private final Synced.PerPlayer<Integer> value;
    private final RefusedWorlds refusedWorlds;
    private final AtomicBoolean tickQueued = new AtomicBoolean();
    private volatile @Nullable ScheduledFuture<?> poll;
    private @Nullable Long nonce;
    private @Nullable Integer readAfterReconfiguration;
    private @Nullable Integer readWhileOff;
    private boolean pingedAfterOff;
    private @Nullable ClientPacketListener heldListener;
    private long holdStartedAt;
    private boolean worldOpened;
    private boolean sentAgain;
    private boolean done;

    /**
     * Creates the script.
     *
     * @param kind the kind of the cell
     * @param properties the properties of the check
     * @param verdict the verdict of the client side
     * @param value the synced value of the addon
     */
    private ClientScript(CellKind kind, JoinCheckProperties properties, Verdict verdict, Synced.PerPlayer<Integer> value) {
        this.kind = kind;
        this.properties = properties;
        this.verdict = verdict;
        this.value = value;
        this.refusedWorlds = new RefusedWorlds(verdict, ClientScript::create);
    }

    /**
     * Writes the first verdict of the client side, registers the handlers and the value listener of the cell, and
     * starts the poll.
     *
     * @param kind the kind of the cell
     * @param properties the properties of the check
     * @param gameFolder the game folder of the process
     * @param value the synced value of the addon
     */
    static void start(CellKind kind, JoinCheckProperties properties, Path gameFolder, Synced.PerPlayer<Integer> value) {
        var verdict = new Verdict(gameFolder, properties, Verdict.Side.CLIENT, kind.clientSteps(), JoinCheck.writer());
        var script = new ClientScript(kind, properties, verdict, value);

        if (kind != CellKind.VANILLA_SERVER) {
            Network.onClient(JoinPing.class, script::onPing);
            Network.onClient(JoinDone.class, script::onDone);
            value.onChange(script::onValue);
        }

        if (kind.reconfigures()) {
            Network.onClient(JoinReconfigured.class, script::onReconfigured);
        }

        script.poll = AddonContext.of(JoinCheck.ID).scheduler().scheduleAtFixedRate(script::pollOnClient, POLL_MILLIS, POLL_MILLIS, TimeUnit.MILLISECONDS);
    }

    /**
     * Runs {@link #tick()} on the client main thread, once the client exists. At most one run waits there at a time,
     * so that the runs do not pile up while the client loads.
     */
    private void pollOnClient() {
        var minecraft = Minecraft.getInstance();
        if (minecraft == null || !this.tickQueued.compareAndSet(false, true)) {
            return;
        }

        minecraft.execute(() -> {
            this.tickQueued.set(false);
            this.tick();
        });
    }

    /**
     * Checks the client once: fails on a disconnected screen, reads the synced value while the addon is off on the server,
     * follows the hold, opens the world in single player, and records the join on a vanilla server.
     */
    private void tick() {
        if (!this.verdict.isRunning()) {
            this.cancelPoll();
            return;
        }

        var minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof DisconnectedScreen screen) {
            this.cancelPoll();
            this.verdict.failWaiting("The client shows the disconnected screen: " + screen.getNarrationMessage().getString());
            return;
        }

        if (this.kind == CellKind.PAIR && this.readWhileOff == null && this.verdict.recorded(Steps.SYNCED_VALUE) && minecraft.player != null && !Network.serverHasAddon(JoinCheck.ID)) {
            this.readWhileOff = this.value.local();
            ClientScript.selectNextSlot(minecraft);
        }

        var held = this.heldListener;
        if (held != null) {
            this.followHold(minecraft, held);
            return;
        }

        switch (this.kind) {
            case SINGLE, REOPEN, REOPENED -> this.followWorld(minecraft);
            case VANILLA_SERVER -> this.recordVanillaJoin(minecraft);
            default -> {
            }
        }
    }

    /**
     * Selects the next hotbar slot, which tells the server that this client saw that the addon is off.
     *
     * @param minecraft the client
     */
    private static void selectNextSlot(Minecraft minecraft) {
        var player = minecraft.player;
        if (player == null) {
            return;
        }

        var inventory = player.getInventory();
        inventory.selected = (inventory.selected + 1) % Inventory.getSelectionSize();
        player.connection.send(new ServerboundSetCarriedItemPacket(inventory.selected));
    }

    /**
     * Opens the world once, and then fails the check if the client shows a screen that keeps the world closed, such as a
     * warning, or if the world closed again.
     *
     * @param minecraft the client
     */
    private void followWorld(Minecraft minecraft) {
        if (!this.worldOpened) {
            this.openWorldWhenReady(minecraft);
            return;
        }

        if (minecraft.getSingleplayerServer() == null && minecraft.screen != null && !(minecraft.screen instanceof GenericMessageScreen)) {
            this.failClosedWorld(minecraft);
        }
    }

    /**
     * Fails the step that the client waits for, because the world is not open.
     *
     * @param minecraft the client
     */
    private void failClosedWorld(Minecraft minecraft) {
        this.cancelPoll();
        this.verdict.failWaiting("The world " + WORLD_NAME + " is not open. The client shows " + ClientScript.describe(minecraft.screen));
    }

    /**
     * Creates and opens the flat world {@code joincheck} once the title screen is open and no overlay covers it. It
     * goes through the screen of a new world and its create button, as a player does, because only that path shows the
     * experimental settings warning for a world whose settings are not stable. A warning, or any other screen that
     * keeps the world closed, fails the check. In a single cell, the checks of {@link RefusedWorlds} run first, one for
     * each call. In the second run of a reopen cell, opens the world of the first run.
     *
     * @param minecraft the client
     */
    private void openWorldWhenReady(Minecraft minecraft) {
        if (minecraft.getOverlay() != null || !(minecraft.screen instanceof TitleScreen)) {
            return;
        }

        if (this.kind == CellKind.SINGLE && (!this.refusedWorlds.next(minecraft) || !this.verdict.isRunning())) {
            return;
        }

        this.worldOpened = true;
        if (this.kind == CellKind.REOPENED) {
            TridentLogger.info("The join check opens the world {}", WORLD_NAME);
            minecraft.createWorldOpenFlows().openWorld(WORLD_NAME, () -> this.failClosedWorld(minecraft));
            return;
        }

        TridentLogger.info("The join check creates the world {}", WORLD_NAME);

        CreateWorldScreen.openFresh(minecraft, new TitleScreen());
        if (minecraft.screen instanceof CreateWorldScreen screen) {
            ClientScript.create(screen);
        }

        if (minecraft.getSingleplayerServer() == null) {
            this.failClosedWorld(minecraft);
        }
    }

    /**
     * Sets up the flat world {@code joincheck} in creative mode on the screen of a new world, and presses its create
     * button.
     *
     * @param screen the screen of a new world
     */
    private static void create(CreateWorldScreen screen) {
        var state = screen.getUiState();
        state.setName(WORLD_NAME);
        state.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
        state.setDifficulty(Difficulty.PEACEFUL);
        state.setWorldType(new WorldCreationUiState.WorldTypeEntry(state.getSettings().worldgenLoadContext().registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT)));

        for (var child : screen.children()) {
            if (child instanceof Button button && button.getMessage().equals(CREATE)) {
                button.onPress();
                return;
            }
        }
    }

    /**
     * Describes a screen for a detail.
     *
     * @param screen the screen, or {@code null} for no screen
     * @return the class and the title of the screen, such as {@code ConfirmScreen "Experimental Settings"}
     */
    private static String describe(@Nullable Screen screen) {
        if (screen == null) {
            return "no screen";
        }

        return screen.getClass().getSimpleName() + " \"" + screen.getTitle().getString() + "\"";
    }

    /**
     * Records the join on a vanilla server once the client is in the game, checks the brand of the server, and starts
     * the hold.
     *
     * @param minecraft the client
     */
    private void recordVanillaJoin(Minecraft minecraft) {
        var listener = minecraft.getConnection();
        if (listener == null || minecraft.player == null || minecraft.level == null) {
            return;
        }

        var brand = listener.serverBrand();
        if (this.verdict.record(Steps.JOINED, VANILLA_BRAND.equals(brand), "The client is in the game on a server with the brand " + brand + ", " + this.verdict.millis() + " ms after the start")) {
            this.startHold(listener);
        } else {
            this.cancelPoll();
        }
    }

    /**
     * Starts the hold: from now, the client must stay in the game with the same connection for the hold time.
     *
     * @param listener the client listener of the connection that must stay
     */
    private void startHold(ClientPacketListener listener) {
        this.heldListener = listener;
        this.holdStartedAt = System.nanoTime();
        this.verdict.waitFor(Steps.HELD);
    }

    /**
     * Fails {@code held} when the client left the game during the hold. After the hold time, checks on a vanilla server
     * that Atlantis sent no frame to the server, records {@code held} and ends the client side.
     *
     * @param minecraft the client
     * @param held the client listener of the connection that must stay
     */
    private void followHold(Minecraft minecraft, ClientPacketListener held) {
        var connection = held.getConnection();
        if (minecraft.getConnection() != held || !connection.isConnected()) {
            this.cancelPoll();
            this.verdict.failWaiting("The client left the game " + this.millisHeld() + " ms after " + this.holdStart());
            return;
        }

        if (this.millisHeld() < this.properties.holdMillis()) {
            return;
        }

        this.cancelPoll();

        if (this.kind == CellKind.VANILLA_SERVER) {
            var frames = ((FrameConnection) connection).atlantis$existingFrames();
            var sent = frames == null ? 0L : frames.sentFrames();
            var detail = frames == null ? "The connection has no Atlantis frame state" : "Atlantis sent " + sent + " frames on the connection";
            if (!this.verdict.record(Steps.NOTHING_SENT, sent == 0L, detail)) {
                return;
            }
        }

        this.verdict.record(Steps.HELD, true, "The client stayed in the game " + this.millisHeld() + " ms after " + this.holdStart());
        this.verdict.finish();
    }

    /**
     * Records the ping, answers with the pong, and sends the echo request. Fails {@code synced_default} if no value
     * came from the server before the ping. Of a later ping, notes only that it came after the addon was off.
     *
     * @param ping the ping
     */
    private void onPing(JoinPing ping) {
        if (!this.verdict.isRunning()) {
            return;
        }

        if (this.nonce != null) {
            this.pingedAfterOff = this.readWhileOff != null;
            return;
        }

        var nonce = ping.nonce();
        this.nonce = nonce;

        if (!this.verdict.recorded(Steps.SYNCED_DEFAULT)) {
            this.verdict.record(Steps.SYNCED_DEFAULT, false, "The ping came before the first value from the server; the client reads " + this.value.local());
            return;
        }

        if (!this.verdict.record(Steps.TO_CLIENT, true, "The ping came with nonce " + nonce)) {
            return;
        }

        if (!Network.toServer(new JoinPong(nonce))) {
            TridentLogger.warn("The join check could not send the pong to the server");
        }

        Network.request(new JoinEcho(nonce)).whenComplete((reply, error) -> this.onReply(nonce, reply, error));
    }

    /**
     * Records the reply to the echo request. Runs on the client main thread.
     *
     * @param nonce the nonce of the ping
     * @param reply the reply, or {@code null} if the request failed
     * @param error why the request failed, or {@code null}
     */
    private void onReply(long nonce, @Nullable Long reply, @Nullable Throwable error) {
        if (reply == null) {
            var cause = error instanceof CompletionException completion && completion.getCause() != null ? completion.getCause() : error;
            this.verdict.record(Steps.REQUEST_REPLY, false, "The request failed: " + (cause == null ? "no reply" : cause.getMessage()));
            return;
        }

        this.verdict.record(Steps.REQUEST_REPLY, reply == nonce + 1, "The reply is " + reply + ", and the nonce is " + nonce);
        this.finishWhenDone();
    }

    /**
     * Records the values that come from the server: the first must be the default 0, which the server sends at the
     * join. Then it records 7, that 7 came again after the server turned the addon off and on, and after the
     * reconfiguration that 7 came again, and 9.
     *
     * @param newValue the new value
     */
    private void onValue(Integer newValue) {
        if (!this.verdict.isRunning()) {
            return;
        }

        if (!this.verdict.recorded(Steps.SYNCED_DEFAULT)) {
            this.verdict.record(Steps.SYNCED_DEFAULT, newValue == JoinCheck.DEFAULT_VALUE, "The first value from the server is " + newValue + ", and the ping did not come yet");
            return;
        }

        if (newValue == JoinCheck.SET_VALUE && !this.verdict.recorded(Steps.SYNCED_VALUE)) {
            this.verdict.record(Steps.SYNCED_VALUE, true, "The value " + newValue + " came from the server");
        } else if (newValue == JoinCheck.SET_VALUE && this.kind == CellKind.PAIR) {
            var read = this.readWhileOff;
            var on = Network.serverHasAddon(JoinCheck.ID);
            this.verdict.record(Steps.ADDON_OFF, read != null && read == JoinCheck.DEFAULT_VALUE && on && this.pingedAfterOff, read == null
                    ? "The value " + newValue + " came again, but the client never saw that the addon is off"
                    : "The client read " + read + " while the addon was off. The value " + newValue + " came again, and the addon is " + (on ? "on" : "off") + ". The message before it " + (this.pingedAfterOff ? "came" : "did not come"));
        } else if (newValue == JoinCheck.SET_VALUE) {
            this.sentAgain = true;
        } else if (newValue == JoinCheck.RECONFIGURED_VALUE && this.kind.reconfigures() && !this.verdict.recorded(Steps.SYNCED_AFTER_RECONFIGURE)) {
            var read = this.readAfterReconfiguration;
            var detail = read == null
                    ? "The value " + newValue + " came from the server before JoinReconfigured"
                    : "The value " + read + " came again after the reconfiguration, and then the value " + newValue + " came from the server";
            this.verdict.record(Steps.SYNCED_AFTER_RECONFIGURE, read != null, detail);
        }

        this.finishWhenDone();
    }

    /**
     * Reads the synced value after the reconfiguration. It must be 7, and must have come from the server again, because
     * the server sends this message after it sent the synced values again and before it sets 9. Only the first message
     * counts.
     *
     * @param message the message
     */
    private void onReconfigured(JoinReconfigured message) {
        if (!this.verdict.isRunning() || this.readAfterReconfiguration != null) {
            return;
        }

        var read = this.value.local();
        this.readAfterReconfiguration = read;
        if (read != JoinCheck.SET_VALUE || !this.sentAgain) {
            var detail = "After the reconfiguration the client reads " + read + ", and " + JoinCheck.SET_VALUE + (this.sentAgain ? " came" : " did not come") + " from the server again";
            this.verdict.record(Steps.SYNCED_AFTER_RECONFIGURE, false, detail);
        }
    }

    /**
     * Notes that the server passed all its steps.
     *
     * @param message the message
     */
    private void onDone(JoinDone message) {
        this.done = true;
        this.finishWhenDone();
    }

    /**
     * Starts the hold when each step before {@code held} passed and {@link JoinDone} came, or waits for
     * {@link JoinDone} when only that is left.
     */
    private void finishWhenDone() {
        if (!this.verdict.isRunning() || this.heldListener != null || !this.verdict.allPassedExcept(Steps.HELD)) {
            return;
        }

        if (!this.done) {
            this.verdict.waitFor(Steps.JOIN_DONE);
            return;
        }

        var listener = Minecraft.getInstance().getConnection();
        if (listener == null) {
            this.cancelPoll();
            this.verdict.failWaiting("The client is not in the game when JoinDone comes");
            return;
        }

        this.startHold(listener);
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
     * @return the time from the start of the hold, in milliseconds
     */
    private long millisHeld() {
        return (System.nanoTime() - this.holdStartedAt) / 1_000_000L;
    }

    /**
     * @return what started the hold, for a detail: the join on a vanilla server, else {@link JoinDone}
     */
    private String holdStart() {
        return this.kind == CellKind.VANILLA_SERVER ? "the join" : "JoinDone";
    }
}

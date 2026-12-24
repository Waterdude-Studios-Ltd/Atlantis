package de.waterdu.atlantis.client;

import com.mojang.blaze3d.vertex.PoseStack;
import de.waterdu.atlantis.client.event.ClientTickEventPayload;
import de.waterdu.atlantis.client.event.JoinServerEventPayload;
import de.waterdu.atlantis.client.event.LeaveServerEventPayload;
import de.waterdu.atlantis.client.event.RenderHudEventPayload;
import de.waterdu.atlantis.client.event.RenderLevelEventPayload;
import de.waterdu.atlantis.client.event.ResourcesReloadedEventPayload;
import de.waterdu.atlantis.client.event.ScreenOpenEventPayload;
import de.waterdu.atlantis.client.event.UClientEvent;
import de.waterdu.atlantis.client.keybind.KeyBinding;
import de.waterdu.atlantis.client.keybind.KeyBindings;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.ApiStatus;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * Gives client code the parts of the mod loader that are only on a client. Get it with {@link ClientMods#client()}.
 * The client entry point of each loader installs its implementation with {@link AtlantisClient#start(ClientDelegate)}.
 * The behavior is in the default methods; an implementation only connects what its loader needs.
 * <p>
 * The {@code on...} methods are the hooks of the client events of {@link UClientEvent}. Only the loader code of
 * Atlantis calls them, on the client main thread.
 */
public interface ClientDelegate {

    /**
     * Gets the event for the key, to listen to it or to emit it. The events have the same behavior, ownership and
     * teardown as the events of {@link de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate#event(Key)}. The keys
     * of the client events are in {@link UClientEvent}.
     *
     * @param key the key of the event
     * @param <P> the type of the payload of the event
     * @return the event
     */
    default <P extends EventPayload> UEvent<P> event(Key<UEvent<P>> key) {
        return ListenerEvent.of(key);
    }

    /**
     * Emits {@link UClientEvent#CLIENT_TICK_PRE}. The loader calls it at the start of each client tick.
     *
     * @param minecraft the client
     */
    @ApiStatus.Internal
    default void onClientTickPre(Minecraft minecraft) {
        this.event(UClientEvent.CLIENT_TICK_PRE).emit(new ClientTickEventPayload.Pre(minecraft));
    }

    /**
     * Emits {@link UClientEvent#CLIENT_TICK_POST}, then the press event of each key binding once for each click of its
     * key since the last tick ({@link KeyBinding#onPress}). The loader calls it at the end of each client tick.
     *
     * @param minecraft the client
     */
    @ApiStatus.Internal
    default void onClientTickPost(Minecraft minecraft) {
        this.event(UClientEvent.CLIENT_TICK_POST).emit(new ClientTickEventPayload.Post(minecraft));
        KeyBindings.firePresses(minecraft);
    }

    /**
     * Gives a key binding of an addon to the loader. {@link KeyBindings} calls it once for each binding, while the
     * {@code @Addon.Client} methods run, on the thread of that method. The loader creates the mapping with
     * {@link KeyBinding#createMapping()} on the client main thread before the game reads {@code options.txt}, and
     * registers it: Fabric at once, NeoForge in {@code RegisterKeyMappingsEvent}. The default throws, for a client
     * that cannot register key bindings.
     *
     * @param binding the key binding
     * @throws IllegalStateException if the loader cannot register the binding now
     */
    @ApiStatus.Internal
    default void registerKeyMapping(KeyBinding binding) {
        throw new IllegalStateException("Addon " + binding.addonId() + " cannot register the key binding " + binding.mappingName() + ": this client cannot register key bindings.");
    }

    /**
     * Emits {@link UClientEvent#RENDER_HUD}, with the {@code hideGui} option of the client as the hidden flag. The
     * loader calls it each frame after the game draws its HUD.
     *
     * @param graphics the graphics to draw with
     * @param deltaTracker the time since the last tick
     */
    @ApiStatus.Internal
    default void onRenderHud(GuiGraphics graphics, DeltaTracker deltaTracker) {
        var hidden = Minecraft.getInstance().options.hideGui;
        this.event(UClientEvent.RENDER_HUD).emit(new RenderHudEventPayload(graphics, deltaTracker, hidden));
    }

    /**
     * Emits {@link UClientEvent#RENDER_LEVEL_AFTER} with a new, empty pose stack. The loader calls it each frame right
     * after {@code LevelRenderer.renderLevel} returns, with the matrices that the game gave to that method.
     *
     * @param camera the camera of the frame
     * @param deltaTracker the time since the last tick
     * @param modelView the model-view matrix of the level
     * @param projection the projection matrix of the level
     */
    @ApiStatus.Internal
    default void onRenderLevel(Camera camera, DeltaTracker deltaTracker, Matrix4f modelView, Matrix4f projection) {
        this.event(UClientEvent.RENDER_LEVEL_AFTER).emit(new RenderLevelEventPayload(camera, deltaTracker, modelView, projection, new PoseStack()));
    }

    /**
     * Emits {@link UClientEvent#SCREEN_OPEN}. The loader calls it in {@code Minecraft.setScreen} when a screen opens,
     * and opens {@link ScreenOpenEventPayload#next()} unless the payload is cancelled.
     *
     * @param current the screen that is open now, or {@code null} if no screen is open
     * @param next the screen that opens
     * @return the payload after the listeners changed it
     */
    @ApiStatus.Internal
    default ScreenOpenEventPayload onScreenOpening(@Nullable Screen current, Screen next) {
        return this.event(UClientEvent.SCREEN_OPEN).emit(new ScreenOpenEventPayload(current, next));
    }

    /**
     * Emits {@link UClientEvent#JOIN_SERVER} for the connection, and remembers it as the joined connection. The loader
     * calls it when the server sends the login of the game. It does nothing for the connection that is joined already.
     * If another connection is still joined, which the loaders do not do, it first emits
     * {@link UClientEvent#LEAVE_SERVER} for that one, so that each join has one leave.
     *
     * @param connection the game connection
     * @param player the player of the client
     */
    @ApiStatus.Internal
    default void onJoinServer(ClientPacketListener connection, LocalPlayer player) {
        var joined = AtlantisClient.joinedServer();
        if (joined != null && joined.connection() == connection) {
            return;
        }

        if (joined != null) {
            this.onLeaveServer(joined.connection(), joined.player());
        }

        AtlantisClient.joinServer(connection, player);
        this.event(UClientEvent.JOIN_SERVER).emit(new JoinServerEventPayload(connection, player));
    }

    /**
     * Emits {@link UClientEvent#LEAVE_SERVER} if a connection is joined, and forgets it. A value that the loader does
     * not give is taken from the join. The loader calls it when the client leaves a server. It does nothing if no
     * connection is joined, or if the connection is not the joined one.
     *
     * @param connection the game connection, or {@code null} if the loader does not give it
     * @param player the player of the client, or {@code null} if the loader does not give it
     */
    @ApiStatus.Internal
    default void onLeaveServer(@Nullable ClientPacketListener connection, @Nullable LocalPlayer player) {
        var joined = AtlantisClient.leaveServer(connection);
        if (joined == null) {
            return;
        }

        var leftConnection = connection == null ? joined.connection() : connection;
        var leftPlayer = player == null ? joined.player() : player;
        this.event(UClientEvent.LEAVE_SERVER).emit(new LeaveServerEventPayload(leftConnection, leftPlayer));
    }

    /**
     * Emits {@link UClientEvent#LEAVE_SERVER} for the connection at the start of a reconfiguration, before the client
     * clears its level and player. A common client mixin calls it in
     * {@code ClientPacketListener.handleConfigurationStart}, on the client main thread. Neither loader fires its own
     * leave event there. The login of the new connection after the configuration then emits only
     * {@link UClientEvent#JOIN_SERVER}.
     *
     * @param connection the game connection that goes back into configuration
     * @param player the player of the client, or {@code null} if the client has none
     */
    @ApiStatus.Internal
    default void onConfigurationStart(ClientPacketListener connection, @Nullable LocalPlayer player) {
        this.onLeaveServer(connection, player);
    }

    /**
     * Emits {@link UClientEvent#LEAVE_SERVER} if the client clears its level while a connection is still joined. At a
     * reconfiguration {@link #onConfigurationStart} comes first, so this does nothing, unless another mod replaced the
     * method that calls it. It then logs one warning for the session. A common client mixin calls it at the start of
     * {@code Minecraft.clearClientLevel}, on the client main thread, while the old level and player exist.
     *
     * @param player the player of the client, or {@code null} if the client has none
     */
    @ApiStatus.Internal
    default void onClearClientLevel(@Nullable LocalPlayer player) {
        if (AtlantisClient.joinedServer() == null) {
            return;
        }

        AtlantisClient.warnMissedConfigurationStart();
        this.onLeaveServer(null, player);
    }

    /**
     * Emits {@link UClientEvent#RESOURCES_RELOADED}. The reload listener of the loader calls it in the apply phase of
     * each reload of the client resources.
     *
     * @param resourceManager the resource manager with the new resources
     */
    @ApiStatus.Internal
    default void onResourcesReloaded(ResourceManager resourceManager) {
        this.event(UClientEvent.RESOURCES_RELOADED).emit(new ResourcesReloadedEventPayload(resourceManager));
    }
}

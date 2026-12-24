package de.waterdu.atlantis.client;

import de.waterdu.atlantis.client.event.UClientEvent;
import de.waterdu.atlantis.client.keybind.KeyBinding;
import de.waterdu.atlantis.client.keybind.KeyBindings;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The {@link ClientDelegate} of NeoForge. {@link AtlantisNeoForgeClient} installs it. The behavior is in the default
 * methods of {@link ClientDelegate}; this class only connects what NeoForge needs.
 */
public final class NeoForgeClientDelegate implements ClientDelegate {

    private @Nullable List<KeyBinding> pendingBindings = new ArrayList<>();

    /**
     * Creates the delegate.
     */
    public NeoForgeClientDelegate() {
        super();
    }

    /**
     * Connects the client events of {@link UClientEvent} to the NeoForge events. Checked against NeoForge 21.1.265:
     * <ul>
     *     <li>{@link ClientTickEvent.Pre} and {@link ClientTickEvent.Post}, at the head and the tail of
     *     {@code Minecraft.tick}</li>
     *     <li>{@link RenderGuiEvent.Post}, after the layers of the HUD</li>
     *     <li>{@link RenderLevelStageEvent} at {@link RenderLevelStageEvent.Stage#AFTER_LEVEL}, which
     *     {@code GameRenderer.renderLevel} fires right after {@code LevelRenderer.renderLevel} returns, with the
     *     matrices that it gave to that method</li>
     *     <li>{@link ScreenEvent.Opening}, which the patched {@code Minecraft.setScreen} fires for a screen that is not
     *     {@code null}, after the title screen or death screen replaced {@code null}</li>
     *     <li>{@link ClientPlayerNetworkEvent.LoggingIn} from {@code ClientPacketListener.handleLogin}, and
     *     {@link ClientPlayerNetworkEvent.LoggingOut} from {@code Minecraft.disconnect}; NeoForge also fires the logout
     *     without a login, which {@link #onLeaveServer} ignores</li>
     *     <li>one reload listener, registered in {@link RegisterClientReloadListenersEvent} on the mod bus</li>
     *     <li>the mappings of the key bindings of the addons, registered in {@link RegisterKeyMappingsEvent} on the
     *     mod bus</li>
     * </ul>
     *
     * @param modBus the event bus of Atlantis
     */
    void listen(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Pre.class, __ -> this.onClientTickPre(Minecraft.getInstance()));
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, __ -> this.onClientTickPost(Minecraft.getInstance()));
        NeoForge.EVENT_BUS.addListener(RenderGuiEvent.Post.class, event -> this.onRenderHud(event.getGuiGraphics(), event.getPartialTick()));
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, this::onRenderLevelStage);
        NeoForge.EVENT_BUS.addListener(ScreenEvent.Opening.class, this::onScreenOpeningEvent);
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingIn.class, event -> this.onJoinServer(event.getPlayer().connection, event.getPlayer()));
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, event -> {
            var player = event.getPlayer();
            this.onLeaveServer(player == null ? null : player.connection, player);
        });
        modBus.addListener(RegisterClientReloadListenersEvent.class, event -> event.registerReloadListener((ResourceManagerReloadListener) this::onResourcesReloaded));
        modBus.addListener(RegisterKeyMappingsEvent.class, this::registerKeyMappings);
    }

    /**
     * Records the key binding for {@link RegisterKeyMappingsEvent}. It runs on the mod loading worker thread of the
     * {@code @Addon.Client} method, so it creates no mapping: the game keeps its mappings in maps that are not
     * thread-safe.
     *
     * @param binding the key binding
     * @throws IllegalStateException if {@link RegisterKeyMappingsEvent} fired already
     */
    @Override
    public synchronized void registerKeyMapping(KeyBinding binding) {
        var pending = this.pendingBindings;
        if (pending == null) {
            throw new IllegalStateException("Addon " + binding.addonId() + " cannot register the key binding " + binding.mappingName() + ": NeoForge registered the key mappings already.");
        }

        pending.add(binding);
    }

    /**
     * Creates the mapping of each recorded key binding and registers it with {@link KeyBindings#createMappings}, so that
     * a failure is logged and the other bindings still register. Checked against NeoForge 21.1.265:
     * {@code ClientHooks.initClientHooks} fires the event on the client main thread, after mod construction and
     * before {@code ClientModLoader.finishModLoading} loads {@code options.txt}, so the game reads the key of each
     * mapping. The patched {@code KeyMapping.compareTo} sorts a category that the game does not know.
     *
     * @param event the event of NeoForge
     */
    private void registerKeyMappings(RegisterKeyMappingsEvent event) {
        List<KeyBinding> bindings;
        synchronized (this) {
            bindings = this.pendingBindings == null ? List.of() : this.pendingBindings;
            this.pendingBindings = null;
        }

        KeyBindings.createMappings(bindings, event::register);
    }

    /**
     * Emits {@link UClientEvent#RENDER_LEVEL_AFTER} at the stage {@link RenderLevelStageEvent.Stage#AFTER_LEVEL}.
     *
     * @param event the event of the stage
     */
    private void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            this.onRenderLevel(event.getCamera(), event.getPartialTick(), event.getModelViewMatrix(), event.getProjectionMatrix());
        }
    }

    /**
     * Emits {@link UClientEvent#SCREEN_OPEN}, and gives the result to NeoForge: it cancels the opening, or replaces
     * the screen. It does nothing if another listener of NeoForge set the new screen to {@code null}.
     *
     * @param event the event of NeoForge
     */
    private void onScreenOpeningEvent(ScreenEvent.Opening event) {
        var next = event.getNewScreen();
        if (next == null) {
            return;
        }

        var payload = this.onScreenOpening(event.getCurrentScreen(), next);
        if (payload.cancelled()) {
            event.setCanceled(true);
            return;
        }

        if (payload.next() != next) {
            event.setNewScreen(payload.next());
        }
    }
}

package de.waterdu.atlantis.client;

import de.waterdu.atlantis.client.event.UClientEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * The {@link ClientDelegate} of NeoForge. {@link AtlantisNeoForgeClient} installs it. The behavior is in the default
 * methods of {@link ClientDelegate}; this class only connects what NeoForge needs.
 */
public final class NeoForgeClientDelegate implements ClientDelegate {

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

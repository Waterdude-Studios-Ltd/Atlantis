package de.waterdu.atlantis.client.event;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.java.ExceptionUtils;

/**
 * Holds the keys of the loader-neutral client events. Get an event with {@code ClientMods.client().event(KEY)}, only in
 * client code, such as the {@code @Addon.Client} method of an addon. All client events fire on the client main
 * thread. The events have the same behavior, ownership and teardown as the events of {@link UEvent}: a listener that an
 * addon adds belongs to the addon, and the teardown of the addon removes it.
 * <p>
 * NeoForge starts its game event bus only after mod loading, so on NeoForge the events of the loading screen, such as
 * the ticks and the screens before the first reload ends, do not fire. {@link #RESOURCES_RELOADED} fires on both
 * loaders from the first reload.
 * <p>
 * Each key binding has its own press event, {@link de.waterdu.atlantis.client.keybind.KeyBinding#event()}, which fires at the
 * end of the client tick, after {@link #CLIENT_TICK_POST}.
 * <p>
 * A dedicated server never loads this class or the payloads in this package.
 */
public final class UClientEvent {

    /**
     * Fires at the start of each client tick, also when no level is loaded.
     */
    public static final Key<UEvent<ClientTickEventPayload.Pre>> CLIENT_TICK_PRE = Key.of(Atlantis.ID, "client_event/tick/pre");

    /**
     * Fires at the end of each client tick, also when no level is loaded.
     */
    public static final Key<UEvent<ClientTickEventPayload.Post>> CLIENT_TICK_POST = Key.of(Atlantis.ID, "client_event/tick/post");

    /**
     * Fires each frame after the game draws its HUD, while a level is loaded. It also fires when the player hides the
     * HUD; see {@link RenderHudEventPayload#hidden()}.
     */
    public static final Key<UEvent<RenderHudEventPayload>> RENDER_HUD = Key.of(Atlantis.ID, "client_event/render_hud");

    /**
     * Fires each frame after the game draws the level, before it draws the hand of the player.
     */
    public static final Key<UEvent<RenderLevelEventPayload>> RENDER_LEVEL_AFTER = Key.of(Atlantis.ID, "client_event/render_level/after");

    /**
     * Fires before a screen opens. A listener can replace the screen or cancel the opening. See
     * {@link ScreenOpenEventPayload}.
     */
    public static final Key<UEvent<ScreenOpenEventPayload>> SCREEN_OPEN = Key.of(Atlantis.ID, "client_event/screen_open");

    /**
     * Fires when the client joins a server, also the server of single player. See {@link JoinServerEventPayload}.
     */
    public static final Key<UEvent<JoinServerEventPayload>> JOIN_SERVER = Key.of(Atlantis.ID, "client_event/join_server");

    /**
     * Fires when the client leaves a server that it joined, and when the server sends it back into configuration. See
     * {@link LeaveServerEventPayload}.
     */
    public static final Key<UEvent<LeaveServerEventPayload>> LEAVE_SERVER = Key.of(Atlantis.ID, "client_event/leave_server");

    /**
     * Fires after each reload of the client resources, also the first reload when the game starts.
     */
    public static final Key<UEvent<ResourcesReloadedEventPayload>> RESOURCES_RELOADED = Key.of(Atlantis.ID, "client_event/resources_reloaded");

    private UClientEvent() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }
}

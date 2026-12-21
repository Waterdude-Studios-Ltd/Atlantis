package de.waterdu.atlantis.client.event;

import de.waterdu.atlantis.mod.impl.common.event.Cancellable;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Holds the data of {@link UClientEvent#SCREEN_OPEN}. It fires on the client main thread in
 * {@code Minecraft.setScreen}, before the old screen closes, only when a screen opens: not when the game closes a
 * screen and shows the level. When the game asks for no screen without a level, or with a dead player, the game puts
 * the title screen or the death screen in its place first, and the event fires for that screen.
 * <p>
 * A listener can replace the screen with {@link #setNext(Screen)}; the listeners after it see the new screen. A
 * listener that cancels the event, or returns a result other than {@code InteractionResult.PASS}, stops the opening:
 * the current screen stays open, and the listeners after it do not run. Do not call {@code Minecraft.setScreen} in a
 * listener, because the event fires inside it; use {@link #setNext(Screen)} or cancel the event.
 */
public final class ScreenOpenEventPayload implements EventPayload, Cancellable {

    private final @Nullable Screen current;
    private Screen next;
    private boolean cancelled = false;

    /**
     * Creates the payload for a screen that opens.
     *
     * @param current the screen that is open now, or {@code null} if no screen is open
     * @param next the screen that opens
     */
    public ScreenOpenEventPayload(@Nullable Screen current, Screen next) {
        this.current = current;
        this.next = Objects.requireNonNull(next);
    }

    /**
     * @return {@link UClientEvent#SCREEN_OPEN}
     */
    @Override
    public Key<?> type() {
        return UClientEvent.SCREEN_OPEN;
    }

    /**
     * @return the screen that is open now, or {@code null} if no screen is open
     */
    public @Nullable Screen current() {
        return this.current;
    }

    /**
     * @return the screen that opens, after the changes of the listeners before
     */
    public Screen next() {
        return this.next;
    }

    /**
     * Replaces the screen that opens. To open no screen, cancel the event instead.
     *
     * @param next the screen to open
     */
    public void setNext(Screen next) {
        this.next = Objects.requireNonNull(next);
    }

    /**
     * Cancels the opening. The current screen stays open.
     */
    @Override
    public void cancel() {
        this.cancelled = true;
    }

    /**
     * @return {@code true} if the opening is cancelled
     */
    @Override
    public boolean cancelled() {
        return this.cancelled;
    }
}

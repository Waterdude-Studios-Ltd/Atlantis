package de.waterdu.atlantis.ui.api.button;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.ui.internal.PageClock;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Makes buttons for destructive actions that run only after a confirmation: a second click, or a shift click. Use them
 * on any page, for admins and for players. Give the texts from the lang file of the addon, or use the overloads with
 * the texts of the lang file of Atlantis.
 */
public final class ConfirmedButtons {

    private static final long LATENCY = 50;
    /**
     * The time of the last shift click of each online player on a button of {@link #shiftConfirmed}, in milliseconds.
     */
    private static final Map<UUID, Long> SHIFT_CLICKS = new ConcurrentHashMap<>();

    private ConfirmedButtons() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes a button that runs its action only on a second click, with the texts {@code button.click_twice_to_confirm}
     * and {@code button.click_again_to_confirm} of the lang file of Atlantis. See
     * {@link #confirmed(Button.Builder, Object, Object, Consumer)}.
     *
     * @param builder the button, with its name, item and index
     * @param action runs on the server thread after the second click
     * @return the button builder
     */
    public static Button.Builder confirmed(Button.Builder builder, Consumer<Click> action) {
        return ConfirmedButtons.confirmed(builder, Strings.Button.ClickTwiceToConfirm.format(), Strings.Button.ClickAgainToConfirm.format(), action);
    }

    /**
     * Makes a button that runs its action only on a second click. The first click arms the button for three seconds
     * and shows {@code armedName} as its name. A second click in that time runs the action and shows the name again.
     * When the time runs out, the name changes back. A click that comes less than about 0.3 seconds after the click
     * before it is ignored (more if the double-click delay of Atlantis is longer), and so is each part of a double
     * click, so quick clicks do not confirm. Only normal and shift clicks count. Each player arms the button only for
     * themself, also if more than one player sees the same button. Set the name of the button before the call.
     *
     * <pre>{@code
     * buttons.collect(ConfirmedButtons.confirmed(
     *         Button.builder().name(Strings.Queue.Leave.format()).item(Items.BARRIER).index(49),
     *         Strings.Queue.ClickTwice.format(),
     *         Strings.Queue.ClickAgain.format(),
     *         click -> QUEUE.leave(click.player())
     * ));
     * }</pre>
     *
     * @param builder the button, with its name, item and index
     * @param lore the lore line that tells the rule, as any value that {@link Button.Builder#loreLine(Object)} accepts,
     *     or {@code null} for no line
     * @param armedName the name while the button waits for the second click, as any value that
     *     {@link Button#setName(Object)} accepts
     * @param action runs on the server thread after the second click
     * @return the button builder
     */
    public static Button.Builder confirmed(Button.Builder builder, @Nullable Object lore, Object armedName, Consumer<Click> action) {
        var button = builder.build();
        var confirmation = new Confirmation(Confirmation.WINDOW);
        if (lore != null) {
            builder.loreLine(lore);
        }

        return builder
                .sync()
                .onClick(click -> click.style().isNormal() || click.style().isShift(), click -> {
                    var player = click.player().uuid();
                    switch (confirmation.click(player, click.time(), ConfirmedButtons.pause(), click.rate().isDouble())) {
                        case ARMED -> button.setViewerName(player, armedName);
                        case CONFIRMED -> {
                            button.setViewerName(player, null);
                            action.accept(click);
                        }
                        case IGNORED -> {}
                    }
                })
                .updateTask(5, (updated, tick, task) -> confirmation.expire(PageClock::millis).forEach(player -> button.setViewerName(player, null)));
    }

    /**
     * Gets the shortest time between two clicks that confirms. It is a little longer than the double-click delay,
     * because the network can bring the second click of a double click later than the player made it.
     *
     * @return the time in milliseconds, at most half of {@link Confirmation#WINDOW}
     */
    private static long pause() {
        return Math.min(Math.max(Settings.get().getDoubleClickDelay(), AtlantisContainerMenuInternal.CLIENT_DOUBLE_CLICK) + LATENCY, Confirmation.WINDOW / 2);
    }

    /**
     * Makes a button that runs its action only on a shift click, with the lore line
     * {@code button.shift_click_to_confirm} of the lang file of Atlantis. See
     * {@link #shiftConfirmed(Button.Builder, Object, Consumer)}.
     *
     * @param builder the button, with its name, item and index
     * @param action runs on the server thread after a shift click
     * @return the button builder
     */
    public static Button.Builder shiftConfirmed(Button.Builder builder, Consumer<Click> action) {
        return ConfirmedButtons.shiftConfirmed(builder, Strings.Button.ShiftClickToConfirm.format(), action);
    }

    /**
     * Makes a button that runs its action only on a shift click, with any mouse button. Other clicks do nothing. For a
     * shift double click, the client sends more shift clicks at the release, also for other slots that show the same item.
     * Thus, the action runs only if the last shift click of the player on any button of this method is at least the pause
     * of {@link #confirmed(Button.Builder, Object, Object, Consumer)} ago, and never for the second click of a double
     * click. Give the buttons of a list different names, or refresh the page in the action.
     *
     * <pre>{@code
     * buttons.collect(ConfirmedButtons.shiftConfirmed(teamButton, Strings.Team.ShiftClickToRemove.format(), click -> team.remove(pokemon)));
     * }</pre>
     *
     * @param builder the button, with its name, item and index
     * @param lore the lore line that tells the rule, as any value that {@link Button.Builder#loreLine(Object)} accepts,
     *     or {@code null} for no line
     * @param action runs on the server thread after a shift click
     * @return the button builder
     */
    public static Button.Builder shiftConfirmed(Button.Builder builder, @Nullable Object lore, Consumer<Click> action) {
        if (lore != null) {
            builder.loreLine(lore);
        }

        return builder
                .sync()
                .onClick(click -> click.style().isShift(), click -> {
                    if (ConfirmedButtons.isFirstShiftClick(click)) {
                        action.accept(click);
                    }
                });
    }

    /**
     * Records a shift click of a player, and checks if it is not a part of a shift double click.
     *
     * @param click the shift click
     * @return {@code true} if the player made no shift click a short time before
     */
    private static boolean isFirstShiftClick(Click click) {
        var pause = ConfirmedButtons.pause();
        var last = SHIFT_CLICKS.put(click.player().uuid(), click.time());
        return !click.rate().isDouble() && (last == null || click.time() - last >= pause);
    }

    /**
     * Forgets the last shift click of a player who logs out.
     *
     * @param player the UUID of the player
     */
    @ApiStatus.Internal
    public static void forget(UUID player) {
        SHIFT_CLICKS.remove(player);
    }
}

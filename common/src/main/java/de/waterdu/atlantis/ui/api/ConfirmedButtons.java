package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Tags;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Makes buttons for destructive actions that run only after a confirmation: a second click, or a shift click. Use them
 * on any page, for admins and for players. Give the texts from the lang file of the Tine, or use the overloads with the
 * English texts.
 */
public final class ConfirmedButtons {

    /**
     * The lore line that {@link #confirmed(Button.Builder, Consumer)} adds.
     */
    public static final String CLICK_TWICE = Tags.DARK_GRAY + "Click twice to confirm";
    /**
     * The name that {@link #confirmed(Button.Builder, Consumer)} shows while the button waits for the second click.
     */
    public static final String CLICK_AGAIN = Tags.RED + "Click again to confirm";
    /**
     * The lore line that {@link #shiftConfirmed(Button.Builder, Consumer)} adds.
     */
    public static final String SHIFT_CLICK = Tags.DARK_GRAY + "Shift click to confirm";

    private ConfirmedButtons() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes a button that runs its action only on a second click, with the English texts {@link #CLICK_TWICE} and
     * {@link #CLICK_AGAIN}. See {@link #confirmed(Button.Builder, Object, Object, Consumer)}.
     *
     * @param builder the button, with its name, item and index
     * @param action runs on the server thread after the second click
     * @return the button builder
     */
    public static Button.Builder confirmed(Button.Builder builder, Consumer<Click> action) {
        return ConfirmedButtons.confirmed(builder, CLICK_TWICE, CLICK_AGAIN, action);
    }

    /**
     * Makes a button that runs its action only on a second click. The first click arms the button for three seconds
     * and shows {@code armedName} as its name. A second click in that time runs the action and shows the name again.
     * When the time runs out, the name changes back. The second click of a double click is ignored, so a quick double
     * click does not confirm. Set the name of the button before the call.
     *
     * <pre>{@code
     * buttons.collect(ConfirmedButtons.confirmed(
     *         Button.builder().name(Config.format("leaveQueue")).item(Items.BARRIER).index(49),
     *         Config.format("clickTwice"),
     *         Config.format("clickAgain"),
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
        var name = button.name();
        var confirmation = new Confirmation(Confirmation.WINDOW);
        if (lore != null) {
            builder.loreLine(lore);
        }

        return builder
                .sync()
                .onClick(click -> !click.rate().isDouble(), click -> {
                    if (confirmation.press(System.currentTimeMillis())) {
                        button.setName(name);
                        action.accept(click);
                    } else {
                        button.setName(armedName);
                    }
                })
                .updateTask(5, (updated, tick, task) -> {
                    if (confirmation.expire(System.currentTimeMillis())) {
                        updated.setName(name);
                    }
                });
    }

    /**
     * Makes a button that runs its action only on a shift click, with the English lore line {@link #SHIFT_CLICK}. See
     * {@link #shiftConfirmed(Button.Builder, Object, Consumer)}.
     *
     * @param builder the button, with its name, item and index
     * @param action runs on the server thread after a shift click
     * @return the button builder
     */
    public static Button.Builder shiftConfirmed(Button.Builder builder, Consumer<Click> action) {
        return ConfirmedButtons.shiftConfirmed(builder, SHIFT_CLICK, action);
    }

    /**
     * Makes a button that runs its action only on a shift click, with any mouse button. Other clicks do nothing.
     *
     * <pre>{@code
     * buttons.collect(ConfirmedButtons.shiftConfirmed(teamButton, Config.format("shiftClickToRemove"), click -> team.remove(pokemon)));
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
                .onClick(click -> click.style().isShift(), action);
    }
}

package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

/**
 * Edits a number: an {@code int}, {@code long}, {@code double}, {@code float}, {@code short} or {@code byte}. The
 * page has up to three steps down and up, an optional minimum and maximum, and a click on the value to type it in
 * chat. Each change saves at once.
 *
 * <p>The page has one row: the value in the middle, slot 4, the steps down on its left and the steps up on its right.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new NumberPage<>("Turn Time", settings.field("turnTime"), this).steps(5, 10, 20).min(1));
 * }</pre>
 *
 * @param <T> the type of the number
 */
public final class NumberPage<T extends Number> extends EditorPage {

    static final int VALUE_INDEX = 4;

    private final Binding<T> binding;
    private double[] steps;
    private @Nullable Number min;
    private @Nullable Number max;
    private @Nullable Unit unit;

    /**
     * Creates a number page with the default steps: 1, 10 and 100, or 0.1, 1 and 10 for decimals.
     *
     * @param title the title of the page
     * @param binding the number
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @throws IllegalArgumentException if the value is not a number
     */
    public NumberPage(Object title, Binding<T> binding, @Nullable Page parent) {
        super(title, parent);
        if (!Numbers.isNumber(binding.type())) {
            throw new IllegalArgumentException("A number page needs a number, but " + binding.name() + " is " + binding.type().getSimpleName());
        }

        this.binding = binding;
        this.steps = Numbers.defaultSteps(binding.type());
    }

    /**
     * Sets the steps of the buttons, from the smallest to the largest.
     *
     * @param steps one to three positive steps
     * @return this page
     * @throws IllegalArgumentException if there are no steps, more than three, or a step that is not positive
     */
    public NumberPage<T> steps(double... steps) {
        if (steps.length == 0 || steps.length > 3 || Arrays.stream(steps).anyMatch(step -> !(step > 0))) {
            throw new IllegalArgumentException("A number page needs one to three positive steps");
        }

        this.steps = steps.clone();
        return this;
    }

    /**
     * Sets the lowest value.
     *
     * @param min the lowest value, or {@code null} for no minimum
     * @return this page
     */
    public NumberPage<T> min(@Nullable Number min) {
        this.min = min;
        return this;
    }

    /**
     * Sets the highest value.
     *
     * @param max the highest value, or {@code null} for no maximum
     * @return this page
     */
    public NumberPage<T> max(@Nullable Number max) {
        this.max = max;
        return this;
    }

    /**
     * Sets the lowest and the highest value.
     *
     * @param min the lowest value, or {@code null} for no minimum
     * @param max the highest value, or {@code null} for no maximum
     * @return this page
     */
    public NumberPage<T> range(@Nullable Number min, @Nullable Number max) {
        return this.min(min).max(max);
    }

    /**
     * Sets the unit that the value and the bounds show, the same after every number, such as {@code %}.
     *
     * @param unit the unit
     * @return this page
     */
    public NumberPage<T> unit(String unit) {
        return this.unit(unit, unit);
    }

    /**
     * Sets the unit that the value and the bounds show, such as {@code 1 second} and {@code 30 seconds}.
     *
     * @param singular the unit after 1
     * @param plural the unit after any other number
     * @return this page
     */
    public NumberPage<T> unit(String singular, String plural) {
        this.unit = new Unit(singular, plural);
        return this;
    }

    /**
     * Gets the number of rows: 1. The value and its steps fill the middle of the row.
     *
     * @return 1
     */
    @Override
    protected int rows() {
        return 1;
    }

    /**
     * Adds the value button and the step buttons.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var type = this.binding.type();
        var value = this.binding.get();
        var range = this.rangeText();
        buttons.collect(Button.builder()
                .name(Tags.YELLOW + Unit.format(this.unit, value))
                .doIf(!range.isEmpty(), builder -> builder.loreLine(Tags.GRAY + range))
                .loreLine(Tags.DARK_GRAY + "Click to type a value")
                .item(Blocks.YELLOW_STAINED_GLASS_PANE)
                .index(VALUE_INDEX)
                .sync()
                .onClick(click -> this.type(click.player()))
        );

        for (var i = 0; i < this.steps.length; i++) {
            var step = this.steps[i];
            buttons.collect(this.stepButton(type, value, -step, VALUE_INDEX - 1 - i));
            buttons.collect(this.stepButton(type, value, step, VALUE_INDEX + 1 + i));
        }
    }

    /**
     * Makes the button of one step. A step that cannot change the value, because the value is at a bound, is gray.
     *
     * @param type the type of the number
     * @param value the current value
     * @param step the step, negative to go down
     * @param index the index of the button
     * @return the button builder
     */
    private Button.Builder stepButton(Class<?> type, @Nullable Number value, double step, int index) {
        var label = (step < 0 ? "-" : "+") + Numbers.formatStep(type, step);
        var next = Numbers.step(type, value, step, this.min, this.max);
        if (next.equals(value)) {
            return Button.builder()
                    .name(Tags.GRAY + label)
                    .loreLine(Tags.DARK_GRAY + (step < 0 ? "At the minimum" : "At the maximum"))
                    .item(Blocks.LIGHT_GRAY_STAINED_GLASS_PANE)
                    .index(index);
        }

        return Button.builder()
                .name((step < 0 ? Tags.RED : Tags.GREEN) + label)
                .item(step < 0 ? Blocks.RED_STAINED_GLASS_PANE : Blocks.LIME_STAINED_GLASS_PANE)
                .index(index)
                .sync()
                .onClick(click -> this.change(click.player(), step));
    }

    /**
     * Adds a step to the current value, saves and shows the page again.
     *
     * @param player the player
     * @param step the step
     */
    @SuppressWarnings("unchecked")
    private void change(PlayerReference player, double step) {
        this.binding.set((T) Numbers.step(this.binding.type(), this.binding.get(), step, this.min, this.max));
        this.refresh(player);
    }

    /**
     * Asks the player to type the value in chat.
     *
     * @param player the player
     */
    @SuppressWarnings("unchecked")
    private void type(PlayerReference player) {
        var type = this.binding.type();
        var range = this.rangeText();
        var expected = (Numbers.isInteger(type) ? "a whole number" : "a number") + (range.isEmpty() ? "" : " " + Character.toLowerCase(range.charAt(0)) + range.substring(1));
        var prompt = ChatPrompt.builder()
                .message(Tags.GRAY + "Type " + expected + ", or " + Tags.WHITE + "cancel" + Tags.GRAY + ":")
                .validator(text -> Numbers.parse(type, text, this.min, this.max) == null ? Tags.RED + TextUtils.escape(text) + " is not " + expected + "!" : null)
                .build();
        this.ask(player, prompt, text -> this.binding.set((T) Numbers.parse(type, text, this.min, this.max)));
    }

    /**
     * Describes the bounds.
     *
     * @return {@code From 1 to 6}, {@code At least 1}, {@code At most 6}, or an empty string without bounds. The last
     *     number has the unit of the page.
     */
    private String rangeText() {
        if (this.min != null && this.max != null) {
            return "From " + Numbers.format(this.min) + " to " + Unit.format(this.unit, this.max);
        } else if (this.min != null) {
            return "At least " + Unit.format(this.unit, this.min);
        } else if (this.max != null) {
            return "At most " + Unit.format(this.unit, this.max);
        }

        return "";
    }
}

package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.function.Function;

/**
 * Edits a {@link String} or a {@link Text}. The value button shows the value with its formatting, and, for a value with
 * tags or color codes, the raw text in the lore. A click on it asks for a new value in chat. Each change saves at once.
 *
 * <p>The page has one row: the value in the middle, slot 4, and "Clear" in slot 6 when the page is clearable.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new TextPage("NPC Name", npc.field("name"), this).validator(text -> text.length() > 32 ? Tags.RED + "Too long!" : null));
 * }</pre>
 */
public final class TextPage extends EditorPage {

    private static final String MESSAGE = Tags.GRAY + "Type the new value, or " + Tags.WHITE + "cancel" + Tags.GRAY + ":";

    private final Binding<Object> binding;
    private @Nullable Function<String, @Nullable Object> validator;
    private @Nullable ChatPrompt prompt;
    private boolean clearable;

    /**
     * Creates a text page.
     *
     * @param title the title of the page
     * @param binding the text, of type {@link String} or {@link Text}
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @throws IllegalArgumentException if the value is not a {@link String} or a {@link Text}
     */
    @SuppressWarnings("unchecked")
    public TextPage(Object title, Binding<?> binding, @Nullable Page parent) {
        super(title, parent);
        this.binding = (Binding<Object>) TextPage.check(binding);
    }

    /**
     * Checks that a binding holds text.
     *
     * @param binding the binding
     * @return the binding
     * @throws IllegalArgumentException if the value is not a {@link String} or a {@link Text}
     */
    @ApiStatus.Internal
    public static Binding<?> check(Binding<?> binding) {
        if (!binding.is(String.class) && !binding.is(Text.class)) {
            throw new IllegalArgumentException("A text page needs a String or a Text, but " + binding.name() + " is " + binding.type().getSimpleName());
        }

        return binding;
    }

    /**
     * Sets the check of a typed value.
     *
     * @param validator gives an error message for an invalid value, or {@code null} for a valid one. Escape the value
     *     with {@link TextUtils#escape(String)} before you put it in the message.
     * @return this page
     */
    public TextPage validator(@Nullable Function<String, @Nullable Object> validator) {
        this.validator = validator;
        return this;
    }

    /**
     * Sets the prompt that asks for the value in chat, for example with a message of the addon, a hint about
     * {@code /atlantis prompt append} for a long text, or {@link ChatPrompt.Builder#keepWhiteSpace()} for a text that
     * ends with a space. The validator of the page also applies, after the validator of the prompt.
     *
     * <pre>{@code
     * fields.text("Greeting", npc.field("greeting")).configure(page -> page.prompt(LONG_TEXT));
     * }</pre>
     *
     * @param prompt the prompt, or {@code null} for the default prompt
     * @return this page
     */
    public TextPage prompt(@Nullable ChatPrompt prompt) {
        this.prompt = prompt;
        return this;
    }

    /**
     * Adds a "Clear" button that sets the value to empty text.
     *
     * @return this page
     */
    public TextPage clearable() {
        this.clearable = true;
        return this;
    }

    /**
     * Gets the number of rows: 1.
     *
     * @return 1
     */
    @Override
    protected int rows() {
        return 1;
    }

    /**
     * Adds the value button and, if the page is clearable, the "Clear" button.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var raw = TextPage.raw(this.binding.get());
        buttons.collect(Button.builder()
                .name(raw.isEmpty() ? Tags.GRAY + "Empty" : Tags.WHITE + raw)
                .doIf(TextPage.isFormatted(raw), builder -> builder.loreLine(Tags.GRAY + "Raw: " + Tags.WHITE + TextUtils.escape(raw)))
                .loreLine(Tags.DARK_GRAY + "Click to type a value")
                .item(Blocks.PURPLE_STAINED_GLASS_PANE)
                .index(NumberPage.VALUE_INDEX)
                .sync()
                .onClick(click -> this.type(click.player()))
        );

        if (this.clearable) {
            buttons.collect(Button.builder()
                    .name(Tags.RED + "Clear")
                    .item(Blocks.RED_STAINED_GLASS_PANE)
                    .index(NumberPage.VALUE_INDEX + 2)
                    .sync()
                    .onClick(click -> {
                        this.binding.set(this.convert(""));
                        this.refresh(click.player());
                    })
            );
        }
    }

    /**
     * Asks the player to type the value in chat.
     *
     * @param player the player
     */
    private void type(PlayerReference player) {
        this.ask(player, this.typingPrompt(), text -> this.binding.set(this.convert(text)));
    }

    /**
     * Makes the prompt that asks for the value: the prompt of the page, or the default prompt, with the validator of
     * the page after its own.
     *
     * @return the prompt
     */
    ChatPrompt typingPrompt() {
        var prompt = this.prompt;
        var builder = prompt == null ? ChatPrompt.builder().message(MESSAGE) : prompt.toBuilder();
        var validator = this.validator;
        if (validator != null) {
            builder.andValidator(validator);
        }

        return builder.build();
    }

    /**
     * Converts typed text to the type of the value.
     *
     * @param text the text
     * @return the text as a {@link String} or a {@link Text}
     */
    private Object convert(String text) {
        return this.binding.is(Text.class) ? Text.of(text) : text;
    }

    /**
     * Gets the raw text of a value.
     *
     * @param value the value, or {@code null}
     * @return the text with its tags and color codes, or an empty string for {@code null}
     */
    @ApiStatus.Internal
    public static String raw(@Nullable Object value) {
        return value == null ? "" : TextUtils.asString(value);
    }

    /**
     * Checks if raw text has tags or color codes, so that it shows other than it reads.
     *
     * @param raw the raw text
     * @return {@code true} if the shown text differs from the raw text
     */
    static boolean isFormatted(String raw) {
        return !raw.isEmpty() && !TextUtils.plain(raw).equals(raw);
    }
}

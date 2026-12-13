package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.function.Function;

/**
 * Edits a {@link String} or a {@link Text}. The value button shows the value with its formatting, and the raw text in
 * the lore. A click on it asks for a new value in chat. Each change saves at once.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new TextPage("NPC Name", npc.field("name"), this).validator(text -> text.length() > 32 ? "<red>Too long!" : null));
 * }</pre>
 */
public final class TextPage extends EditorPage {

    private final Binding<Object> binding;
    private @Nullable Function<String, @Nullable Object> validator;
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
    static Binding<?> check(Binding<?> binding) {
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
     * Adds a "Clear" button that sets the value to empty text.
     *
     * @return this page
     */
    public TextPage clearable() {
        this.clearable = true;
        return this;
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
                .name(raw.isEmpty() ? "<gray>Empty" : "<white>" + raw)
                .doIf(!raw.isEmpty(), builder -> builder.loreLine("<gray>Raw: <white>" + TextUtils.escape(raw)))
                .loreLine("<dark_gray>Click to type a value")
                .item(Blocks.PURPLE_STAINED_GLASS_PANE)
                .index(NumberPage.VALUE_INDEX)
                .sync()
                .onClick(click -> this.type(click.player()))
        );

        if (this.clearable) {
            buttons.collect(Button.builder()
                    .name("<red>Clear")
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
        var prompt = ChatPrompt.builder().message("<gray>Type the new value, or <white>cancel<gray>:");
        var validator = this.validator;
        if (validator != null) {
            prompt.validator(validator);
        }

        this.ask(player, prompt.build(), text -> this.binding.set(this.convert(text)));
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
    static String raw(@Nullable Object value) {
        return value == null ? "" : TextUtils.asString(value);
    }
}

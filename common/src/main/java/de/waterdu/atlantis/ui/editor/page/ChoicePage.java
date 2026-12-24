package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorButtons;
import de.waterdu.atlantis.ui.editor.EditorFields;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.Items;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Picks one value of a list, such as a constant of an enum or one of the battle AIs of the Pokémon mod. The values
 * fill the page, on more pages if needed, and the current value glows. A click sets the value and saves.
 *
 * <pre>{@code
 * AtlantisUI.open(player, ChoicePage.of("Battle Format", battle.field("format"), this));
 * AtlantisUI.open(player, new ChoicePage<>("Battle AI", battle.field("ai"), ais, ai -> ai.isEmpty() ? "Default" : ai, this));
 * }</pre>
 *
 * @param <T> the type of the values
 */
public final class ChoicePage<T> extends EditorPage {

    private final Binding<T> binding;
    private final List<T> values;
    private final Function<? super T, ?> label;
    private @Nullable Function<? super T, ?> icon;

    /**
     * Creates a choice page.
     *
     * @param title the title of the page
     * @param binding the value
     * @param values the values to pick from
     * @param label gives the name of a value, as text
     * @param parent the page that "Go Back" opens, or {@code null} to close
     */
    public ChoicePage(Object title, Binding<T> binding, List<? extends T> values, Function<? super T, ?> label, @Nullable Page parent) {
        super(title, parent);
        this.binding = binding;
        this.values = new ArrayList<>(values);
        this.label = label;
    }

    /**
     * Creates a choice page for an enum. The names of the constants are made readable with {@link #label(Enum)}.
     *
     * @param title the title of the page
     * @param binding the value, of an enum type
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @return the page
     * @throws IllegalArgumentException if the value is not of an enum type
     */
    @SuppressWarnings("unchecked")
    public static ChoicePage<Enum<?>> of(Object title, Binding<? extends Enum<?>> binding, @Nullable Page parent) {
        return new ChoicePage<>(title, (Binding<Enum<?>>) binding, ChoicePage.constants(binding), value -> value == null ? "None" : ChoicePage.label(value), parent);
    }

    /**
     * Gets the constants of the enum type of a binding.
     *
     * @param binding the binding
     * @return the constants, in order
     * @throws IllegalArgumentException if the value is not of an enum type
     */
    @ApiStatus.Internal
    public static List<Enum<?>> constants(Binding<?> binding) {
        var constants = binding.type().getEnumConstants();
        if (constants == null) {
            throw new IllegalArgumentException("A choice of an enum needs an enum, but " + binding.name() + " is " + binding.type().getSimpleName());
        }

        var list = new ArrayList<Enum<?>>();
        for (var constant : constants) {
            list.add((Enum<?>) constant);
        }

        return list;
    }

    /**
     * Sets the item of each value. Without it, each value is paper.
     *
     * @param icon gives the item of a value: an {@code Item}, a {@code Block}, an {@code ItemStack}, an item ID or a
     *     {@code ConfigurableItemStack}
     * @return this page
     */
    public ChoicePage<T> icon(@Nullable Function<? super T, ?> icon) {
        this.icon = icon;
        return this;
    }

    /**
     * Gets the number of rows: one for each nine values, from 1 to 6. The page buttons and "Go Back" are below the
     * chest.
     *
     * @return the rows
     */
    @Override
    protected int rows() {
        return ChoicePage.rowsFor(this.values.size());
    }

    /**
     * Adds a button for each value, on pages, and the page buttons.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var current = this.binding.get();
        var navigation = this.navigation();
        var pages = EditorButtons.paged(buttons, this.values, EditorButtons.slots(navigation.contentSlots()), (value, slot) -> {
            var selected = Objects.equals(value, current);
            var builder = Button.builder()
                    .name((selected ? Tags.GREEN : Tags.WHITE) + TextUtils.asString(this.label.apply(value)))
                    .effect(selected)
                    .index(slot)
                    .sync()
                    .onClick(click -> {
                        this.binding.set(value);
                        this.refresh(click.player());
                    });
            return EditorFields.item(builder, this.icon == null ? Items.PAPER : this.icon.apply(value));
        });
        EditorButtons.pageButtons(buttons, pages, navigation);
    }

    /**
     * Gets the rows of a choice page for a number of values.
     *
     * @param values the number of values
     * @return one row for each nine values, from 1 to 6
     */
    static int rowsFor(int values) {
        return Math.clamp((values + 8) / 9, 1, 6);
    }

    /**
     * Makes the name of an enum constant readable. A constant whose {@code toString} is not its name keeps its
     * {@code toString}.
     *
     * @param value the constant
     * @return the words of the name, each with a capital letter, such as {@code Battle Ai} for {@code BATTLE_AI}
     */
    public static String label(Enum<?> value) {
        var text = value.toString();
        if (!text.equals(value.name())) {
            return text;
        }

        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("_"))
                .filter(word -> !word.isEmpty())
                .map(StringUtils::capitalize)
                .collect(Collectors.joining(" "));
    }
}

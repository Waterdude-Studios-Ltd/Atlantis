package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Colors;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.world.item.DyeColor;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * Picks a color. For a {@link String} value it shows the 16 named color tags of {@link Colors} as wool, and for a
 * {@link DyeColor} value the 16 dye colors as glass panes. The current color glows. A click sets the color and saves.
 *
 * <p>The page has two rows of eight colors, four on each side of the middle column, so that each light color tag is
 * below its dark color tag.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new ColorPage("Gym Color", gym.field("color"), this));
 * }</pre>
 */
public final class ColorPage extends EditorPage {

    private static final int COLORS_PER_ROW = 8;

    private final Binding<Object> binding;

    /**
     * Creates a color page.
     *
     * @param title the title of the page
     * @param binding the color: a color tag such as {@code <gold>}, or a {@link DyeColor}
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @throws IllegalArgumentException if the value is not a {@link String} or a {@link DyeColor}
     */
    @SuppressWarnings("unchecked")
    public ColorPage(Object title, Binding<?> binding, @Nullable Page parent) {
        super(title, parent);
        this.binding = (Binding<Object>) ColorPage.check(binding);
    }

    /**
     * Checks that a binding holds a color.
     *
     * @param binding the binding
     * @return the binding
     * @throws IllegalArgumentException if the value is not a {@link String} or a {@link DyeColor}
     */
    @ApiStatus.Internal
    public static Binding<?> check(Binding<?> binding) {
        if (!binding.is(String.class) && !binding.is(DyeColor.class)) {
            throw new IllegalArgumentException("A color page needs a String or a DyeColor, but " + binding.name() + " is " + binding.type().getSimpleName());
        }

        return binding;
    }

    /**
     * Gets the number of rows: 2.
     *
     * @return 2
     */
    @Override
    protected int rows() {
        return 2;
    }

    /**
     * Adds a button for each color, in the slots of {@link #slot(int)}.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var current = this.binding.get();
        List<?> colors = this.binding.is(DyeColor.class) ? List.of(DyeColor.values()) : Colors.named();
        for (var i = 0; i < colors.size(); i++) {
            var color = colors.get(i);
            buttons.collect(ColorPage.button(color, ColorPage.matches(color, current))
                    .index(ColorPage.slot(i))
                    .sync()
                    .onClick(click -> {
                        this.binding.set(color);
                        this.refresh(click.player());
                    })
            );
        }
    }

    /**
     * Gets the slot of a color: eight colors in each row, four on each side of the empty middle column.
     *
     * @param position the position of the color in its list, from 0 to 15
     * @return the slot, from 0 to 3 and 5 to 8 in the first row, and from 9 to 12 and 14 to 17 in the second row
     */
    static int slot(int position) {
        var column = position % COLORS_PER_ROW;
        return position / COLORS_PER_ROW * 9 + (column < COLORS_PER_ROW / 2 ? column : column + 1);
    }

    /**
     * Makes the button that shows a color, without an index.
     *
     * @param color a color tag or a {@link DyeColor}
     * @param selected {@code true} to make the button glow
     * @return the button builder
     */
    static Button.Builder button(Object color, boolean selected) {
        if (color instanceof DyeColor dye) {
            return Button.builder()
                    .name(Tags.WHITE + Colors.friendlyName(dye))
                    .item(Colors.pane(dye))
                    .effect(selected);
        }

        var tag = color.toString();
        return Button.builder()
                .name(tag + Colors.friendlyName(tag))
                .item(Colors.wool(tag))
                .effect(selected);
    }

    /**
     * Checks if a color is the current value. Tags match in any case.
     *
     * @param color a color tag or a {@link DyeColor}
     * @param current the current value, or {@code null}
     * @return {@code true} if they are the same color
     */
    static boolean matches(Object color, @Nullable Object current) {
        if (current == null) {
            return false;
        }

        if (color instanceof String tag) {
            return tag.equals(current.toString().toLowerCase(Locale.ROOT));
        }

        return color == current;
    }
}

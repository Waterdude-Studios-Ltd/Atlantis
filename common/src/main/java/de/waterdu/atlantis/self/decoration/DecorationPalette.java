package de.waterdu.atlantis.self.decoration;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Lets the player choose a brush for a {@link DecorationEditor}. Pinned items show first, then every other item.
 *
 * @param parent the editor that gets the brush
 */
public record DecorationPalette(DecorationEditor parent) implements Page {

    private static final int ROWS = 6;
    private static final int PER_PAGE = ROWS * 9;
    private static final Text LORE_A = Text.of(Tags.GRAY + "Left click to select brush");
    private static final Text LORE_B = Text.of(Tags.GRAY + "Right click to pin brush");
    private static final Text LORE_C = Text.of(Tags.RED + "Right click to unpin brush");

    /**
     * Gets the options of the palette: six rows, a fixed title and a hidden inventory, whose section holds the
     * navigation.
     *
     * @param player the player that views the page
     * @return the page options
     */
    @Override
    public PageOptions options(PlayerReference player) {
        return PageOptions.builder()
                .title("Choose a brush")
                .rows(ROWS)
                .inventoryNavigation()
                .build();
    }

    /**
     * Adds the page arrows and "Go Back" to the editor on the navigation bar, a button that clears the brush at the
     * start of the action row, and a button for each pinned item and each registered item. The item buttons fill the
     * 54 chest slots of each page.
     *
     * @param player the player that views the page
     * @param buttons the collector for the buttons
     */
    @Override
    public void addButtons(PlayerReference player, ButtonCollector buttons) {
        var navigation = Navigation.of(ROWS);
        buttons.collect(
                Button.builder().index(navigation.previousPage()).item(Items.ARROW).name(Tags.BLUE + "Previous Page").prevPage().build(),
                Button.builder().index(navigation.nextPage()).item(Items.ARROW).name(Tags.BLUE + "Next Page").nextPage().build(),
                Button.builder()
                        .index(navigation.back())
                        .item(Items.BLUE_STAINED_GLASS_PANE)
                        .name(Tags.BLUE + "Go Back")
                        .navigation()
                        .onLeftClick(click -> click.open(this.editor(this.parent.brush)))
                        .build(),
                Button.builder()
                        .index(navigation.action(0))
                        .item(Items.BARRIER)
                        .name(Tags.WHITE + "Clear")
                        .loreLine(DecorationPalette.LORE_A)
                        .onLeftClick(click -> click.open(this.editor(ItemStack.EMPTY)))
                        .build()
        );

        var pins = Settings.get().getParsedPinnedDecorations();

        var page = 0;
        var slot = 0;

        for (var item : pins) {
            if (item == Items.AIR) {
                continue;
            }

            this.addItemButton(buttons, item, true, page, slot++);

            if (slot >= PER_PAGE) {
                slot = 0;
                page++;
            }
        }

        for (var item : Registries.ITEM.registryFromRegistryKey()) {
            if (item == Items.AIR) {
                continue;
            }

            this.addItemButton(buttons, item, false, page, slot++);

            if (slot >= PER_PAGE) {
                slot = 0;
                page++;
            }
        }
    }

    /**
     * Checks the permission again, as the editor does.
     *
     * @param player the player that clicked
     * @param button the clicked button
     * @return {@code true} if the player may still edit decorations
     */
    @Override
    public boolean acceptsClick(PlayerReference player, Button button) {
        return DecorationEditor.mayEdit(player);
    }

    /**
     * Saves the decorations and maps them, as the editor does, because the admin can leave the editor through the
     * palette.
     *
     * @param player the admin who closed the palette
     */
    @Override
    public void afterClose(PlayerReference player) {
        this.parent.afterClose(player);
    }

    /**
     * Makes the editor of the decorations again, with a brush.
     *
     * @param brush the item to paint, or {@link ItemStack#EMPTY} to clear slots
     * @return the editor
     */
    private DecorationEditor editor(ItemStack brush) {
        return new DecorationEditor(this.parent.clazz, this.parent.name, brush, 0, this.parent.decorations, 0);
    }

    /**
     * Adds a button for an item. A left click opens the editor with the item as the brush. A right click pins or
     * unpins the item in {@link Settings} and opens the palette again.
     *
     * @param buttons the collector for the button
     * @param item the item of the button
     * @param pinned {@code true} if the item is pinned
     * @param page the page of the button
     * @param slot the slot of the button on its page
     */
    private void addItemButton(ButtonCollector buttons, Item item, boolean pinned, int page, int slot) {
        var stack = new ItemStack(item);
        var name = Text.of(Tags.WHITE + TextUtils.escape(item.getName(stack).getString()));
        buttons.collect(Button.builder()
                .item(stack)
                .name(name)
                .index(slot)
                .page(page)
                .singlePress()
                .loreLine(DecorationPalette.LORE_A)
                .loreLine(pinned ? DecorationPalette.LORE_C : DecorationPalette.LORE_B)
                .onLeftClick(click -> click.open(this.editor(stack)))
                .onRightClick(click -> {
                    var settings = Settings.get();
                    if (pinned) {
                        settings.getPinnedDecorations().removeIf(c -> c.item().equals(item));
                    } else {
                        settings.getPinnedDecorations().add(ConfigurableItemStack.of(item));
                    }

                    settings.save();
                    click.open(this);
                })
                .build()
        );
    }
}

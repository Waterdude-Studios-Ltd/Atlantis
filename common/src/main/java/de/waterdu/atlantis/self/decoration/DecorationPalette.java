package de.waterdu.atlantis.self.decoration;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.ui.api.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.Text;
import net.minecraft.ChatFormatting;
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

    private static final Text LORE_A = Text.of(ChatFormatting.GRAY + "Left click to select brush");
    private static final Text LORE_B = Text.of(ChatFormatting.GRAY + "Right click to pin brush");
    private static final Text LORE_C = Text.of(ChatFormatting.RED + "Right click to unpin brush");

    /**
     * Gets the options of the palette: six rows, a fixed title and a hidden inventory.
     *
     * @param player the player that views the page
     * @return the page options
     */
    @Override
    public PageOptions options(PlayerReference player) {
        return PageOptions.builder()
                .title("Choose a brush")
                .rows(6)
                .inventoryHidden(true)
                .build();
    }

    /**
     * Adds the page arrows, a button that clears the brush, and a button for each pinned item and each registered
     * item. The item buttons fill 54 slots on each page.
     *
     * @param player the player that views the page
     * @param buttons the collector for the buttons
     */
    @Override
    public void addButtons(PlayerReference player, ButtonCollector buttons) {
        buttons.collect(
                Button.builder().index(64).item(Items.ARROW).name(ChatFormatting.YELLOW + "<-").prevPage().build(),
                Button.builder().index(70).item(Items.ARROW).name(ChatFormatting.YELLOW + "->").nextPage().build(),
                Button.builder()
                        .index(67)
                        .item(Items.BARRIER)
                        .name(ChatFormatting.WHITE + "Clear")
                        .loreLine(DecorationPalette.LORE_A)
                        .onLeftClick(click ->
                                click.open(
                                        new DecorationEditor(this.parent.clazz, this.parent.name, ItemStack.EMPTY, 0, this.parent.decorations, 0)
                                )
                        )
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

            if (slot >= 54) {
                slot = 0;
                page++;
            }
        }

        for (var item : Registries.ITEM.registryFromRegistryKey()) {
            if (item == Items.AIR) {
                continue;
            }

            this.addItemButton(buttons, item, false, page, slot++);

            if (slot >= 54) {
                slot = 0;
                page++;
            }
        }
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
        var name = Text.of(ChatFormatting.RESET + "" + ChatFormatting.WHITE + item.getName(stack).getString());
        buttons.collect(Button.builder()
                .item(stack)
                .name(name)
                .index(slot)
                .page(page)
                .singlePress()
                .loreLine(DecorationPalette.LORE_A)
                .loreLine(pinned ? DecorationPalette.LORE_C : DecorationPalette.LORE_B)
                .onLeftClick(click ->
                        click.open(new DecorationEditor(this.parent.clazz, this.parent.name, stack, 0, this.parent.decorations, 0))
                )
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

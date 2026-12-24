package de.waterdu.atlantis.ui.test;

import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageKey;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

/**
 * Shows a test page with a sprite button and ten pages of grouped buttons.
 */
@PageKey("atlantis:test")
public class TestPage implements Page {

    private static final Item[] ITEMS = new Item[]{
            Items.OAK_PLANKS,
            Items.CRAFTING_TABLE,
            Items.WOODEN_PICKAXE,
            Items.COBBLESTONE,
            Items.STONE_PICKAXE,
            Items.IRON_ORE,
            Items.IRON_INGOT,
            Items.IRON_PICKAXE,
            Items.DIAMOND,
            Items.DIAMOND_PICKAXE,
    };

    /**
     * Gets the options of the page: the title {@code Test Page}, three rows and a hidden inventory.
     *
     * @param player the player who views the page
     * @return the page options
     */
    @Override
    public PageOptions options(PlayerReference player) {
        return PageOptions.builder()
                .title("Test Page")
                .rows(3)
                .inventoryHidden(true)
                .build();
    }

    /**
     * Adds a Pikachu sprite button at index 9 and nine button groups with ten pages each. A left click shows the next
     * page of a group and a right click shows the previous page.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    public void addButtons(PlayerReference player, ButtonCollector buttons) {
        var cis = ConfigurableItemStack.of("#sprite Pikachu gender:male shiny #end glow");
        var item = cis.newStack();
        var tag = new CompoundTag();
        tag.putInt("test", 1);
        item.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        buttons.collect(Button.builder().item(item).name(Tags.YELLOW + "Sprite Test").index(9));

        for (var page = 0; page < 10; page++) {
            for (var i = 0; i < 9; i++) {
                buttons.collect(Button.builder()
                        .name(Tags.WHITE + "Group " + (i + 1) + ", page " + (page + 1))
                        .item(ConfigurableItemStack.of(ITEMS[page]))
                        .hideTooltips()
                        .index(i)
                        .page(page)
                        .group(i)
                        .onLeftClick(Click::next)
                        .onRightClick(Click::previous)
                        .build()
                );
            }
        }
    }
}

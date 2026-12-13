package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Picks an item for a {@link ConfigurableItemStack}. The page lists the items of the registry on pages, and can use
 * the item in the main hand of the player, with all its data, or search the items by ID and name. A click sets the
 * item and saves.
 *
 * <p>Slots: 0 to 44 the items, 45 previous page, 46 the current item, 47 "Use the Item in Your Hand", 49 "Go Back",
 * 51 "Search by Name", 52 "Clear the Search", 53 next page.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new ItemPage("Warp Button", settings.field("warpButtonItem"), this));
 * }</pre>
 */
public final class ItemPage extends EditorPage {

    private static final int PER_PAGE = 45;

    private final Binding<ConfigurableItemStack> binding;
    private String filter = "";

    /**
     * Creates an item page.
     *
     * @param title the title of the page
     * @param binding the item
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @throws IllegalArgumentException if the value is not a {@link ConfigurableItemStack}
     */
    public ItemPage(Object title, Binding<ConfigurableItemStack> binding, @Nullable Page parent) {
        super(title, parent);
        this.binding = binding.require(ConfigurableItemStack.class, "item page");
    }

    /**
     * Gets the number of rows: 6.
     *
     * @return 6
     */
    @Override
    protected int rows() {
        return 6;
    }

    /**
     * Adds the items of the current search on pages, and the buttons of the last row.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var items = this.items();
        var pages = EditorButtons.paged(buttons, items, EditorButtons.slots(PER_PAGE), (item, slot) -> Button.builder()
                .item(item)
                .index(slot)
                .sync()
                .onClick(click -> this.pick(click.player(), ConfigurableItemStack.of(item)))
        );
        EditorButtons.pageButtons(buttons, pages, 45, 53);

        var current = this.binding.get();
        var shown = current == null || current.stack().isEmpty() ? null : current;
        buttons.collect(Button.builder()
                .name("<aqua>Current Item")
                .loreLines("<gray>" + (shown == null ? "None" : TextUtils.escape(shown.originalString())))
                .doIf(shown == null, builder -> builder.item(Blocks.BARRIER))
                .doIf(shown != null, builder -> builder.item(shown))
                .index(46)
        );

        buttons.collect(Button.builder()
                .name("<green>Use the Item in Your Hand")
                .item(Items.ITEM_FRAME)
                .index(47)
                .sync()
                .onClick(click -> {
                    var entity = click.player().entityDirect();
                    if (entity == null) {
                        return;
                    }

                    if (entity.getMainHandItem().isEmpty()) {
                        click.player().send("<red>Hold an item in your main hand!");
                        return;
                    }

                    this.pick(click.player(), ConfigurableItemStack.of(entity.getMainHandItem().copy()));
                })
        );

        buttons.collect(Button.builder()
                .name("<yellow>Search by Name")
                .doIf(!this.filter.isEmpty(), builder -> builder.loreLine("<gray>Search: <white>" + TextUtils.escape(this.filter)))
                .item(Items.SPYGLASS)
                .index(51)
                .sync()
                .onClick(click -> this.search(click.player()))
        );

        if (!this.filter.isEmpty()) {
            buttons.collect(Button.builder()
                    .name("<red>Clear the Search")
                    .item(Blocks.RED_STAINED_GLASS_PANE)
                    .index(52)
                    .sync()
                    .onClick(click -> {
                        this.filter = "";
                        this.refresh(click.player());
                    })
            );
        }
    }

    /**
     * Sets the item, saves, and shows the page again.
     *
     * @param player the player
     * @param item the new item
     */
    private void pick(PlayerReference player, ConfigurableItemStack item) {
        this.binding.set(item);
        this.refresh(player);
    }

    /**
     * Asks the player for a search in chat. The page opens again on its first page.
     *
     * @param player the player
     */
    private void search(PlayerReference player) {
        var prompt = ChatPrompt.builder()
                .message("<gray>Type a part of the item ID or name, or <white>cancel<gray>:")
                .build();
        this.ask(player, prompt, text -> this.filter = text);
    }

    /**
     * Gets the items of the registry that match the search, without air.
     *
     * @return the items
     */
    private List<Item> items() {
        var items = new ArrayList<Item>();
        for (var item : BuiltInRegistries.ITEM) {
            if (item != Items.AIR && ItemPage.matches(BuiltInRegistries.ITEM.getKey(item).toString(), item.getDescription().getString(), this.filter)) {
                items.add(item);
            }
        }

        return items;
    }

    /**
     * Checks if an item matches a search. Each word of the search must be in the ID or in the name, in any case.
     *
     * @param id the ID of the item, such as {@code minecraft:diamond_sword}
     * @param name the name of the item, such as {@code Diamond Sword}
     * @param filter the search, or an empty string to match every item
     * @return {@code true} if the item matches
     */
    static boolean matches(String id, String name, String filter) {
        var lowerId = id.toLowerCase(Locale.ROOT);
        var lowerName = name.toLowerCase(Locale.ROOT);
        for (var word : filter.toLowerCase(Locale.ROOT).trim().split("\\s+")) {
            if (!word.isEmpty() && !lowerId.contains(word) && !lowerName.contains(word)) {
                return false;
            }
        }

        return true;
    }
}

package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorButtons;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.item.PokemonItems;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Picks an item for a {@link ConfigurableItemStack}. The page lists the items of the registry on pages, and can use
 * the item in the main hand of the player, with all its data, or search the items by ID and name. A click sets the
 * item and saves.
 *
 * <p>Every chest row holds items. The action row below the chest holds the current item, "Use the Item in Your Hand",
 * "Search by Name", "Clear the Search" and, with a Pokémon mod, "Show Pokémon Items", from the left, and the navigation
 * bar the page buttons and "Go Back" ({@link Navigation}). "Show Pokémon Items" lists only the items of
 * {@link PokemonItems} that the installed mod has.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new ItemPage("Warp Button", settings.field("warpButtonItem"), this));
 * }</pre>
 */
public final class ItemPage extends EditorPage {

    private final Binding<ConfigurableItemStack> binding;
    private String filter = "";
    private boolean pokemonOnly = false;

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
     * Adds the items of the current search on pages, the page buttons and the actions.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var navigation = this.navigation();
        var items = this.items();
        var pages = EditorButtons.paged(buttons, items, EditorButtons.slots(navigation.contentSlots()), (item, slot) -> Button.builder()
                .item(item)
                .index(slot)
                .sync()
                .onClick(click -> this.pick(click.player(), ConfigurableItemStack.of(item)))
        );
        EditorButtons.pageButtons(buttons, pages, navigation);

        var current = this.binding.get();
        var shown = current == null || current.stack().isEmpty() ? null : current;
        buttons.collect(Button.builder()
                .name(Tags.AQUA + "Current Item")
                .loreLines(Tags.GRAY + (shown == null ? "None" : TextUtils.escape(shown.originalString())))
                .doIf(shown == null, builder -> builder.item(Blocks.BARRIER))
                .doIf(shown != null, builder -> builder.item(shown))
                .index(navigation.action(0))
        );

        buttons.collect(Button.builder()
                .name(Tags.GREEN + "Use the Item in Your Hand")
                .item(Items.ITEM_FRAME)
                .index(navigation.action(1))
                .sync()
                .onClick(click -> {
                    var entity = click.player().entity();
                    if (entity == null) {
                        return;
                    }

                    if (entity.getMainHandItem().isEmpty()) {
                        click.player().send(Tags.RED + "Hold an item in your main hand!");
                        return;
                    }

                    this.pick(click.player(), ConfigurableItemStack.of(entity.getMainHandItem().copy()));
                })
        );

        buttons.collect(Button.builder()
                .name(Tags.YELLOW + "Search by Name")
                .doIf(!this.filter.isEmpty(), builder -> builder.loreLine(Tags.GRAY + "Search: " + Tags.WHITE + TextUtils.escape(this.filter)))
                .item(Items.SPYGLASS)
                .index(navigation.action(2))
                .sync()
                .onClick(click -> this.search(click.player()))
        );

        if (!this.filter.isEmpty()) {
            buttons.collect(Button.builder()
                    .name(Tags.RED + "Clear the Search")
                    .item(Blocks.RED_STAINED_GLASS_PANE)
                    .index(navigation.action(3))
                    .sync()
                    .onClick(click -> {
                        this.filter = "";
                        this.refresh(click.player());
                    })
            );
        }

        if (PokemonItems.all().stream().anyMatch(item -> !item.isFallback())) {
            buttons.collect(Button.builder()
                    .name(Tags.YELLOW + (this.pokemonOnly ? "Show All Items" : "Show Pokémon Items"))
                    .item(PokemonItems.POKE_BALL.stack())
                    .index(navigation.action(4))
                    .sync()
                    .onClick(click -> {
                        this.pokemonOnly = !this.pokemonOnly;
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
                .message(Tags.GRAY + "Type a part of the item ID or name, or " + Tags.WHITE + "cancel" + Tags.GRAY + ":")
                .build();
        this.ask(player, prompt, text -> this.filter = text);
    }

    /**
     * Gets the items that match the search, without air: the items of the registry, or only the items of
     * {@link PokemonItems} that an installed mod has.
     *
     * @return the items
     */
    private List<Item> items() {
        var candidates = new LinkedHashSet<Item>();
        if (this.pokemonOnly) {
            PokemonItems.all().stream().filter(item -> !item.isFallback()).forEach(item -> candidates.add(item.item()));
        } else {
            BuiltInRegistries.ITEM.forEach(candidates::add);
        }

        var items = new ArrayList<Item>();
        for (var item : candidates) {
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

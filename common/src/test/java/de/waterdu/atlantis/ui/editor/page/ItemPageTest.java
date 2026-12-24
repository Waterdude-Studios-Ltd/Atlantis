package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.util.item.PokemonItems;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the "Show Pokémon Items" action of {@link ItemPage}.
 */
class ItemPageTest {

    /**
     * Starts each test with the mod loader of the test kit and no Pokémon mod.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
    }

    /**
     * Removes the mod loader of the test kit and the Pokémon mods.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that the page has no "Show Pokémon Items" action without a Pokémon mod.
     */
    @Test
    void withoutAPokemonModThereIsNoPokemonAction() {
        var page = ItemPageTest.page();

        assertThat(ItemPageTest.find(AddonTesting.buttons(page, AddonTesting.operator()), "Show Pokémon Items")).isNull();
    }

    /**
     * Checks that the action lists only the items of {@code PokemonItems} and that a second click shows all items again.
     * The test registry has no item of the mod, so each constant shows its fallback item.
     */
    @Test
    void thePokemonActionListsOnlyTheNamedItems() {
        Mods.activateForTesting(Mods.COBBLEMON);
        var page = ItemPageTest.page();
        var operator = AddonTesting.operator();
        var show = ItemPageTest.find(AddonTesting.buttons(page, operator), "Show Pokémon Items");

        assertThat(show).isNotNull();
        assertThat(show.item().getItem()).isEqualTo(PokemonItems.POKE_BALL.item());
        assertThat(AddonTesting.click(page, operator, show)).isTrue();

        var buttons = AddonTesting.buttons(page, operator);
        var items = buttons.stream().filter(button -> button.index() < 54).map(button -> button.item().getItem()).toList();
        assertThat(items).contains(Items.SNOWBALL, Items.LIGHTNING_ROD).doesNotContain(Items.DIAMOND_SWORD).doesNotHaveDuplicates();

        var all = ItemPageTest.find(buttons, "Show All Items");
        assertThat(all).isNotNull();
        AddonTesting.click(page, operator, all);
        assertThat(ItemPageTest.find(AddonTesting.buttons(page, operator), "Show Pokémon Items")).isNotNull();
    }

    /**
     * Creates an item page for a test value.
     *
     * @return the page
     */
    private static ItemPage page() {
        return new ItemPage("Item", Binding.target(new KitNavigationTest.Values(), () -> {}).field("item"), null);
    }

    /**
     * Finds a button by its plain name.
     *
     * @param buttons the buttons
     * @param name the plain name
     * @return the button, or {@code null} if none has the name
     */
    private static @Nullable Button find(List<Button> buttons, String name) {
        return buttons.stream().filter(button -> TextUtils.plain(TextUtils.asString(button.name())).equals(name)).findFirst().orElse(null);
    }
}

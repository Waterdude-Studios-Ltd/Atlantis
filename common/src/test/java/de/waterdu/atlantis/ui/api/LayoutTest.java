package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.Placeholder;
import de.waterdu.atlantis.util.text.Text;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link Layout} and its button data.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class LayoutTest {

    /**
     * Checks that the copy methods of the button data use their arguments.
     */
    @Test
    void dataCopiesUseTheirArguments() {
        var data = Layout.Data.of(1, 0, Layout.ActionKey.NONE, "minecraft:stone", "name");
        var item = ConfigurableItemStack.of("minecraft:dirt");

        assertThat(data.action(Layout.ActionKey.NEXT_PAGE).action()).isEqualTo(Layout.ActionKey.NEXT_PAGE);
        assertThat(data.item(item).item()).isSameAs(item);
    }

    /**
     * Checks that the title, the name and the lore of a layout fill their named placeholders.
     */
    @Test
    void titleAndButtonsFillTheirPlaceholders() {
        var player = Placeholder.of("player");
        var gym = Placeholder.of("gym");
        var layout = Layout.of(3, "%player%'s %gym% Team", Layout.Data.of(4, 0, Layout.ActionKey.NONE, "minecraft:stone", "%gym%", "Led by %player%", "%1"));

        var button = layout.buttonAt(0, player.with("Steve"), gym.with("Rock")).build();

        assertThat(layout.title(player.with("Steve"), gym.with("Rock")).getString()).isEqualTo("Steve's Rock Team");
        assertThat(layout.title().get()).isEqualTo("%player%'s %gym% Team");
        assertThat(button.name().get()).isEqualTo("Rock");
        assertThat(button.lore()).extracting(Text::get).containsExactly("Led by Steve", "%1");
    }

    /**
     * Checks that each caller of {@link LayoutGroup#get} gets its own actions, and that a custom action replaces the
     * default action with the same key.
     */
    @Test
    void eachCallerGetsItsOwnActions() {
        var group = new LayoutGroup();
        var key = Key.<Page>of("atlantis_test:layout");
        group.add(key, Layout.of(3, "title"));
        Layout.Action<Page> first = new Layout.Action<>(Layout.ActionKey.NEXT_PAGE, false, (page, click) -> {});
        Layout.Action<Page> second = new Layout.Action<>(Layout.ActionKey.NEXT_PAGE, false, (page, click) -> {});

        var firstLayout = group.get(key, first);
        var secondLayout = group.get(key, second);

        assertThat(firstLayout.action(Layout.ActionKey.NEXT_PAGE)).isSameAs(first);
        assertThat(secondLayout.action(Layout.ActionKey.NEXT_PAGE)).isSameAs(second);
        assertThat(secondLayout.action(Layout.ActionKey.CLOSE_PAGE)).as("default action").isNotNull();
    }

    /**
     * Checks that a default action replaces the default action with the same key, so the winner does not depend on
     * the order of a set.
     */
    @Test
    void aDefaultActionReplacesTheOneWithItsKey() {
        java.util.function.BiConsumer<Page, Click> custom = (page, click) -> {};
        Layout.addDefaultAction(Layout.ActionKey.CLOSE_PAGE, true, custom);
        try {
            var layout = Layout.<Page>of(3, "title").withActions();

            assertThat(layout.action(Layout.ActionKey.CLOSE_PAGE).sync()).isTrue();
        } finally {
            Layout.addDefaultAction(Layout.ActionKey.CLOSE_PAGE, false, (page, click) -> click.closePage());
        }
    }
}

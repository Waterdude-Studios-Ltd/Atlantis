package de.waterdu.atlantis.client;

import de.waterdu.atlantis.client.keybind.KeyBinding;
import net.minecraft.client.KeyMapping;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests how {@link FabricClientDelegate} registers the mapping of a key binding.
 */
class FabricClientDelegateTest {

    private static final int KEY = 310;

    /**
     * Takes the mappings of the tests out of the maps of the game.
     */
    @AfterEach
    void clearMappings() throws ReflectiveOperationException {
        FabricClientDelegateTest.all().keySet().removeIf(name -> name.startsWith("key.a."));
        KeyMapping.resetMapping();
    }

    /**
     * Checks that a refusal of Fabric API becomes the documented {@link IllegalStateException}, and that the game keeps
     * no mapping of the binding: neither its name nor its key.
     */
    @Test
    void aRefusedBindingLeavesNoMapping() throws ReflectiveOperationException {
        var all = FabricClientDelegateTest.all();
        var before = new HashMap<>(all);
        var refused = new KeyBinding("a", "open_menu", KEY, "key.categories.a");

        assertThatThrownBy(() -> FabricClientDelegate.register(refused, FabricClientDelegateTest::refuse, all))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Addon a cannot register the key binding key.a.open_menu: refused")
                .hasCauseInstanceOf(IllegalArgumentException.class);

        assertThat(all).isEqualTo(before);
    }

    /**
     * Checks that a mapping of another mod with the same name is in the map of the game again after the refusal, and
     * still gets the clicks of its key.
     */
    @Test
    void aRefusedBindingKeepsTheMappingOfAnotherMod() throws ReflectiveOperationException {
        var all = FabricClientDelegateTest.all();
        var other = new KeyMapping("key.a.open_menu", KEY, "key.categories.misc");
        var refused = new KeyBinding("a", "open_menu", KEY, "key.categories.a");

        assertThatThrownBy(() -> FabricClientDelegate.register(refused, FabricClientDelegateTest::refuse, all)).isInstanceOf(IllegalStateException.class);

        assertThat(all.get("key.a.open_menu")).isSameAs(other);
        KeyMapping.click(other.getDefaultKey());
        assertThat(other.consumeClick()).isTrue();
    }

    /**
     * Refuses a mapping as Fabric API refuses a second mapping with the same name.
     *
     * @param mapping the mapping
     */
    private static void refuse(KeyMapping mapping) {
        throw new IllegalArgumentException("refused");
    }

    /**
     * @return the live map of the mappings of the game, by name
     */
    @SuppressWarnings("unchecked")
    private static Map<String, KeyMapping> all() throws ReflectiveOperationException {
        var field = KeyMapping.class.getDeclaredField("ALL");
        field.setAccessible(true);
        return (Map<String, KeyMapping>) field.get(null);
    }
}

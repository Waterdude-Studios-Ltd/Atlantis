package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonFeature;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorFields;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.ui.editor.page.SettingsPage;
import de.waterdu.atlantis.util.config.DatabaseSettings;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the test kit of addons as an addon test uses it: without the test environment of Atlantis, so that only
 * {@link AddonTesting} gives Atlantis its mod loader.
 */
class AddonTestingTest {

    private static final String NODE = "example.editor";

    /**
     * Starts each test without a mod loader, as an addon test starts.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
    }

    /**
     * Removes the mod loader of the kit, so that the other tests of Atlantis start as before.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that Atlantis has a mod loader without a server after the bootstrap.
     */
    @Test
    void theBootstrapGivesALoaderWithoutAServer() {
        assertThat(Mods.<ModLoaderDelegate>modLoader()).isInstanceOf(TestLoader.class);
        assertThat(ServerUtils.server()).isNull();
        assertThat(Mods.modLoader().configDir()).isDirectory();
    }

    /**
     * Checks that a test player has its nodes and the nodes that its operator level allows.
     */
    @Test
    void aTestPlayerHasItsNodesAndTheNodesOfItsLevel() {
        var player = AddonTesting.player(NODE);
        var operator = AddonTesting.operator();

        assertThat(player.permission(NODE, PermissionDefault.NONE)).isTrue();
        assertThat(player.permission("example.other", PermissionDefault.GAMEMASTER)).isFalse();
        assertThat(player.permission("example.other", PermissionDefault.ALL)).isTrue();
        assertThat(operator.permission("example.other", PermissionDefault.OWNER)).isTrue();
        assertThat(operator.permission("example.other", PermissionDefault.NONE)).isFalse();
        assertThat(PlayerReference.get(java.util.UUID.randomUUID()).permission("example.other", PermissionDefault.ALL)).as("a player who is not a test player").isFalse();
    }

    /**
     * Checks that a page with a gate builds its fields for a player with the node, and a barrier for one without it.
     */
    @Test
    void aGatedPageBuildsForAPlayerWithTheNode() {
        var allowed = AddonTestingTest.names(new Gated(), AddonTesting.operator());
        var denied = AddonTestingTest.names(new Gated(), AddonTesting.player());

        assertThat(allowed).contains("Amount", "Icon", "Go Back").doesNotContain("No Permission");
        assertThat(denied).containsExactlyInAnyOrder("No Permission", "Go Back");
    }

    /**
     * Checks that an item string gives its item, and that the settings of Atlantis give their defaults.
     */
    @Test
    void itemsAndTheSettingsOfAtlantisWork() {
        var stack = ConfigurableItemStack.of("minecraft:diamond x3").stack();

        assertThat(stack.getItem()).isEqualTo(Items.DIAMOND);
        assertThat(stack.getCount()).isEqualTo(3);
        assertThat(Settings.get()).isNotNull();
        assertThat(new DatabaseSettings.Explicit("127.0.0.1", 3306, "root", "admin")).isNotNull();
    }

    /**
     * Checks that the Pokémon mod of the tests gives the features and names of the test, and throws for the rest.
     */
    @Test
    void theTestPokemonModGivesTheFeaturesOfTheTest() {
        assertThatThrownBy(Mods::pokemon).isInstanceOf(IllegalStateException.class);

        AddonTesting.pokemon().supports(PokemonFeature.BATTLE_AI).trainerAIs("one", "two");
        PokemonDelegate pokemon = Mods.pokemon();

        assertThat(pokemon.supports(PokemonFeature.BATTLE_AI)).isTrue();
        assertThat(pokemon.supports(PokemonFeature.BOSS_TIERS)).isFalse();
        assertThat(pokemon.trainerAIs()).containsExactly("one", "two");
        assertThat(pokemon.bossTiers()).isEmpty();
        assertThatThrownBy(pokemon::allSpecies).isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("allSpecies");

        AddonTesting.pokemon().supportsAll();
        assertThat(Mods.<PokemonDelegate>pokemon().supports(PokemonFeature.BOSS_TIERS)).isTrue();
        assertThat(Mods.<PokemonDelegate>pokemon().trainerAIs()).as("a new call starts from none").isEmpty();

        AddonTesting.noPokemon();
        assertThat(Mods.isDelegatePresent(PokemonDelegate.class)).isFalse();
        assertThat(Mods.<ModLoaderDelegate>modLoader()).isInstanceOf(TestLoader.class);
    }

    /**
     * Builds a page with {@link AddonTesting#buttons} and gives the plain names of its buttons.
     *
     * @param page the page
     * @param player the player who views the page
     * @return the names
     */
    private static List<String> names(EditorPage page, PlayerReference player) {
        return AddonTesting.buttons(page, player).stream().map(button -> TextUtils.asString(button.name()).replaceAll("<[^>]+>", "")).toList();
    }

    /**
     * A settings page with a gate, a number and an item.
     */
    private static final class Gated extends SettingsPage {

        private int amount = 3;
        private ConfigurableItemStack icon = ConfigurableItemStack.of("minecraft:emerald");

        /**
         * Creates the page.
         */
        private Gated() {
            super("Gated", null);
            this.requires(NODE, PermissionDefault.GAMEMASTER);
        }

        @Override
        protected void addFields(PlayerReference player, EditorFields fields) {
            var target = Binding.target(this, () -> {});
            fields.number("Amount", target.field("amount"));
            fields.item("Icon", target.field("icon"));
        }
    }
}

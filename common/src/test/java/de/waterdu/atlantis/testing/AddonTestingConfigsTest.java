package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.auto.BasicConfiguration;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.lang.Message;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Placeholder;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the configs in memory of {@link AddonTesting} as an addon test uses them: a page of an addon reads its
 * settings, its menu texts, its data and the player data of the viewer through the accessors of the addon.
 */
class AddonTestingConfigsTest {

    private static final String MOD = "addon_testing_example";
    private static final AtlantisConfigProxy.Impl CONFIG = AtlantisConfigProxy.of(MOD);

    /**
     * Starts each test without a mod loader and with the configs of the example addon.
     */
    @BeforeEach
    void configs() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
        AddonTesting.configs(ShopSettings.class, ShopMenu.class, ShopItem.class, ShopPlayer.class);
    }

    /**
     * Removes the configs and the mod loader, so that the other tests of Atlantis start as before.
     */
    @AfterEach
    void reset() {
        AddonTesting.clearConfigs();
        Mods.resetForTesting();
    }

    /**
     * Checks that a page builds from the settings, the menu texts, the data and the player data of the addon.
     */
    @Test
    void aPageReadsTheConfigsOfTheAddon() {
        var viewer = AddonTesting.player();
        AddonTesting.playerData(viewer, new ShopPlayer()).coins = 12;
        AddonTesting.put(new ShopItem("apple", 3));
        AddonTesting.put(new ShopItem("bread", 5));

        var page = new ShopUI(viewer);
        var names = AddonTesting.buttons(page, viewer).stream().map(button -> TextUtils.plain(button.name())).toList();

        assertThat(page.options(viewer).rows()).isEqualTo(2);
        assertThat(TextUtils.plain(page.options(viewer).title())).isEqualTo("Shop of " + viewer.name());
        assertThat(viewer.name()).startsWith("Player");
        assertThat(names).containsExactly("apple for 3", "bread for 5", "You have 12 coins", "Go Back");
        assertThat(AddonTesting.navigationInChest(page, viewer)).isEmpty();
        assertThat(CONFIG.isLoading()).isFalse();
        assertThat(CONFIG.loaded()).isCompletedWithValue(true);
    }

    /**
     * Checks that a put replaces the settings and the menu texts, and that the page shows the new texts.
     */
    @Test
    void aPutReplacesTheSettingsAndTheMenu() {
        var viewer = AddonTesting.player();
        var settings = new ShopSettings();
        settings.rows = 4;
        var menu = new ShopMenu();
        menu.back = "<red>Close";

        assertThat(AddonTesting.put(settings)).isSameAs(CONFIG.get(ShopSettings.class));
        assertThat(AddonTesting.put(menu)).isSameAs(CONFIG.get(ShopMenu.class));

        var names = AddonTesting.buttons(new ShopUI(viewer), viewer).stream().map(button -> TextUtils.plain(button.name())).toList();
        assertThat(CONFIG.get(ShopSettings.class).rows).isEqualTo(4);
        assertThat(names).containsExactly("You have 0 coins", "Close");
    }

    /**
     * Checks that a new call of {@link AddonTesting#configs} starts from the defaults, and that
     * {@link AddonTesting#clearConfigs()} removes the configs.
     */
    @Test
    void eachRegistrationStartsFromTheDefaults() {
        AddonTesting.put(new ShopItem("apple", 3));
        CONFIG.get(ShopSettings.class).rows = 5;

        AddonTesting.configs(ShopSettings.class, ShopItem.class);

        assertThat(CONFIG.all(ShopItem.class)).isEmpty();
        assertThat(CONFIG.get(ShopSettings.class).rows).isEqualTo(2);

        AddonTesting.clearConfigs();

        assertThat(CONFIG.internal().ready()).isFalse();
        assertThatThrownBy(() -> CONFIG.config(ShopSettings.class)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> AddonTesting.put(new ShopItem("pear", 1))).isInstanceOf(IllegalStateException.class).hasMessageContaining("AddonTesting.configs(ShopItem.class)");
    }

    /**
     * Checks that a save writes no file, and that the settings of Atlantis still give their defaults.
     */
    @Test
    void aSaveWritesNoFile() throws Exception {
        var item = AddonTesting.put(new ShopItem("apple", 3));
        item.price = 4;
        item.save();
        CONFIG.save(ShopSettings.class);

        try (var files = java.nio.file.Files.walk(Mods.modLoader().configDir())) {
            assertThat(files.filter(java.nio.file.Files::isRegularFile).toList()).isEmpty();
        }

        assertThat(CONFIG.all(ShopItem.class)).containsExactly(item);
        assertThat(Settings.get()).isNotNull();
    }

    /**
     * Checks that a class without a config annotation is refused.
     */
    @Test
    void aClassWithoutAnAnnotationIsRefused() {
        assertThatThrownBy(() -> AddonTesting.configs(NotAConfig.class)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no config annotation");
    }

    /**
     * The settings of the example addon.
     */
    @BasicConfiguration(mod = MOD)
    public static final class ShopSettings implements Configuration {

        private int rows = 2;
    }

    /**
     * The menu texts of the example addon.
     */
    @BasicConfiguration(mod = MOD)
    public static final class ShopMenu implements Configuration {

        public String title = "<gold>Shop of %owner%";
        public String item = "<white>%item% for %price%";
        public Message coins = Message.of("<yellow>You have %coins% coins");
        public String back = "<gray>Go Back";
    }

    /**
     * The placeholders of the example addon, each declared once.
     */
    public static final class ShopPlaceholders {

        public static final Placeholder OWNER = Placeholder.of("owner");
        public static final Placeholder ITEM = Placeholder.of("item");
        public static final Placeholder PRICE = Placeholder.of("price");
        public static final Placeholder COINS = Placeholder.of("coins");

        private ShopPlaceholders() {
            ExceptionUtils.throwCannotInstantiateClassException();
        }
    }

    /**
     * An item of the example addon, one file each.
     */
    @FileBackedObject(mod = MOD, path = "items")
    public static final class ShopItem implements Data {

        private UUID uuid = UUID.randomUUID();
        private String name = "";
        private int price;

        /**
         * Creates the default instance.
         */
        public ShopItem() {}

        /**
         * Creates an item.
         *
         * @param name the name of the item
         * @param price the price of the item
         */
        ShopItem(String name, int price) {
            this.name = name;
            this.price = price;
        }

        @Override
        public UUID uuid() {
            return this.uuid;
        }

        @Override
        public void setUUID(UUID uuid) {
            this.uuid = uuid;
        }

        @Override
        public String identifier() {
            return this.name;
        }

        @Override
        public int hashCode() {
            return this.defaultHashCode();
        }

        @Override
        public boolean equals(Object obj) {
            return this.defaultEquals(obj);
        }
    }

    /**
     * The player data of the example addon. Its name is {@code null} until it is set, as in many addons.
     */
    @FileBackedObject(mod = MOD, path = "players", providerClass = ShopSettings.class, providerMethod = "noSuchStorage")
    public static final class ShopPlayer implements PlayerData {

        private UUID uuid;
        private String name;
        private int coins;

        @Override
        public UUID uuid() {
            return this.uuid;
        }

        @Override
        public void setUUID(UUID uuid) {
            this.uuid = uuid;
        }

        @Override
        public String identifier() {
            return this.uuid.toString();
        }

        @Override
        public String name() {
            return this.name;
        }

        @Override
        public void setName(String name) {
            this.name = name;
        }

        @Override
        public void onLogin(ServerPlayer player) {}

        @Override
        public void onLogout(ServerPlayer player) {}
    }

    /**
     * A class without a config annotation.
     */
    public static final class NotAConfig implements Configuration {}

    /**
     * A page of the example addon: its rows come from the settings, its texts from the menu, one button for each item
     * and one for the coins of the viewer.
     */
    private static final class ShopUI implements Page {

        private final PlayerReference owner;

        /**
         * Creates the page.
         *
         * @param owner the player whose shop it is
         */
        private ShopUI(PlayerReference owner) {
            this.owner = owner;
        }

        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder()
                    .title(TextUtils.format(CONFIG.get(ShopMenu.class).title, ShopPlaceholders.OWNER.with(this.owner.name())))
                    .rows(CONFIG.get(ShopSettings.class).rows)
                    .inventoryNavigation()
                    .build();
        }

        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {
            var navigation = Navigation.of(CONFIG.get(ShopSettings.class).rows);
            var menu = CONFIG.get(ShopMenu.class);
            var items = CONFIG.all(ShopItem.class).stream().sorted(Comparator.comparing(ShopItem::identifier)).toList();
            for (var i = 0; i < items.size(); i++) {
                var item = items.get(i);
                var name = TextUtils.format(menu.item, ShopPlaceholders.ITEM.with(item.name), ShopPlaceholders.PRICE.with(item.price));
                buttons.collect(Button.builder().name(name).item(Items.APPLE).index(i));
            }

            var data = CONFIG.loadedData(ShopPlayer.class, this.owner.uuid());
            var coins = data == null ? 0 : data.coins;
            buttons.collect(Button.builder().name(menu.coins.get(false, false, ShopPlaceholders.COINS.with(coins))).item(Items.GOLD_INGOT).index(navigation.action(0)));
            buttons.collect(Button.builder().name(TextUtils.format(menu.back)).item(Items.BARRIER).index(navigation.back()).navigation());
        }
    }
}

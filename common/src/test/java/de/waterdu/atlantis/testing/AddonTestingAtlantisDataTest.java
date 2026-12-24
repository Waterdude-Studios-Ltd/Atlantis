package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.file.auto.BasicConfiguration;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the player data of Atlantis in the tests of an addon: the name and the head of each test player, and the state
 * of the configs of Atlantis after {@link AddonTesting#clearConfigs()}.
 */
class AddonTestingAtlantisDataTest {

    private static final String MOD = "addon_testing_heads";
    private static final AtlantisConfigProxy.Impl CONFIG = AtlantisConfigProxy.of(MOD);

    /**
     * Starts each test without a mod loader, as an addon test starts.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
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
     * Checks that a page shows the head of a test player with the name and the UUID of the player, and a plain head for
     * a player who is not a test player.
     */
    @Test
    void aPageShowsTheHeadOfATestPlayer() {
        var leader = AddonTesting.player();
        var buttons = AddonTesting.buttons(new LeaderPage(leader), AddonTesting.player());

        assertThat(TextUtils.plain(buttons.getFirst().name())).isEqualTo(leader.name());
        AddonTestingAtlantisDataTest.assertHeadOf(buttons.getFirst().item(), leader);
        assertThat(AtlantisData.headItem(UUID.randomUUID()).get(DataComponents.PROFILE)).as("a player who is not a test player").isNull();
    }

    /**
     * Checks that a page that takes the player it is about as a {@link PlayerReference} builds for a test player, who is
     * not online: it shows the name, the head and the online state of the player.
     */
    @Test
    void aPageAboutAPlayerTakesAPlayerReference() {
        var target = AddonTesting.player();
        var page = new BadgesPage(target);
        var buttons = AddonTesting.buttons(page, AddonTesting.operator());

        assertThat(TextUtils.plain(page.options(target).title())).isEqualTo("Badges of " + target.name());
        assertThat(TextUtils.plain(buttons.getFirst().name())).isEqualTo(target.name() + " (offline)");
        AddonTestingAtlantisDataTest.assertHeadOf(buttons.getFirst().item(), target);
    }

    /**
     * Checks that {@link AddonTesting#clearConfigs()} gives Atlantis back the configs that it had before
     * {@link AddonTesting#configs(Class[])} replaced them, and makes Atlantis not ready again, so that the settings of
     * Atlantis give their defaults in the next test.
     */
    @Test
    void clearConfigsRestoresTheConfigsOfAtlantis() {
        var leader = AddonTesting.player();
        AddonTesting.configs(Settings.class, AtlantisPlayer.class);

        assertThat(Atlantis.CONFIG.internal().ready()).isTrue();
        assertThat(AtlantisData.headItem(leader.uuid()).get(DataComponents.PROFILE)).as("the new config of the test has no data").isNull();

        AddonTesting.clearConfigs();

        assertThat(Atlantis.CONFIG.internal().ready()).isFalse();
        assertThat(Settings.get()).isNotNull();
        AddonTestingAtlantisDataTest.assertHeadOf(AtlantisData.headItem(leader.uuid()), leader);
    }

    /**
     * Checks that a config of an addon that a second call of {@link AddonTesting#configs(Class[])} replaced comes back
     * only as it was before the first call: the addon has no configs and is not ready.
     */
    @Test
    void clearConfigsRestoresTheStateBeforeTheFirstCall() {
        AddonTesting.configs(HeadSettings.class);
        CONFIG.get(HeadSettings.class).rows = 5;
        AddonTesting.configs(HeadSettings.class);

        assertThat(CONFIG.get(HeadSettings.class).rows).isEqualTo(3);

        AddonTesting.clearConfigs();

        assertThat(CONFIG.internal().ready()).isFalse();
        assertThat(CONFIG.orElse(HeadSettings.class, null)).isNull();
    }

    /**
     * Checks that an item is the head of a player.
     *
     * @param item the item
     * @param player the player
     */
    private static void assertHeadOf(ItemStack item, PlayerReference player) {
        var profile = item.get(DataComponents.PROFILE);

        assertThat(item.getItem()).isEqualTo(Items.PLAYER_HEAD);
        assertThat(profile).isNotNull();
        assertThat(profile.id()).contains(player.uuid());
        assertThat(profile.name()).contains(player.name());
    }

    /**
     * The settings of an addon.
     */
    @BasicConfiguration(mod = MOD)
    public static final class HeadSettings implements Configuration {

        private int rows = 3;
    }

    /**
     * A page about another player, such as a page that gives the player badges. It takes the player as a
     * {@link PlayerReference}, so it needs no online player to build.
     */
    private static final class BadgesPage implements Page {

        private final PlayerReference target;

        /**
         * Creates the page.
         *
         * @param target the player whose badges the page shows
         */
        private BadgesPage(PlayerReference target) {
            this.target = target;
        }

        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().title("Badges of " + this.target.name()).rows(1).build();
        }

        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {
            var state = this.target.entity() == null ? " (offline)" : "";
            buttons.collect(Button.builder().name(this.target.name() + state).item(this.target.skull()).index(4));
        }
    }

    /**
     * A page that shows the head of a leader.
     */
    private static final class LeaderPage implements Page {

        private final PlayerReference leader;

        /**
         * Creates the page.
         *
         * @param leader the leader
         */
        private LeaderPage(PlayerReference leader) {
            this.leader = leader;
        }

        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().title("Leaders").rows(1).build();
        }

        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {
            buttons.collect(Button.builder().name(this.leader.name()).item(this.leader.skull()).index(4));
        }
    }
}

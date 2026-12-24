package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorFields;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the groups and the rows of a settings page: the summary of a group, groups in groups, gates, a group with one
 * setting or none, and the slots of rows.
 */
class GroupsTest {

    private static final String DENIED = "atlantis.test.groups.denied";

    /**
     * Starts each test with the mod loader of the test kit.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
    }

    /**
     * Removes the mod loader of the test kit.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that a group is one button with the values of its first four settings and the number of the others.
     */
    @Test
    void aGroupShowsTheValuesOfItsFirstSettings() {
        var values = new Values();
        var buttons = GroupsTest.build((page, fields) -> fields.group("Battle", (group, battle) -> GroupsTest.six(battle, values)), AddonTesting.operator());

        assertThat(buttons).hasSize(1);
        assertThat(TextUtils.asString(buttons.getFirst().name())).isEqualTo("<yellow>Battle");
        assertThat(buttons.getFirst().item().is(Items.CHEST)).isTrue();
        assertThat(SettingsFieldsTest.lore(buttons.getFirst())).containsExactly(
                "<gray>Level Cap: <white>50 levels",
                "<gray>Maximize PP: <red>No",
                "<gray>Name: <gray>Empty",
                "<gray>Greeting: <white>A very long greeting that does…",
                "<dark_gray>+2 more"
        );
    }

    /**
     * Checks that a group without values shows the number of its settings, and that the addon can give the value and
     * the icon of a group.
     */
    @Test
    void aGroupShowsACountOrTheValueOfTheAddon() {
        var buttons = GroupsTest.build((page, fields) -> {
            fields.group("Lists", (group, lists) -> {
                lists.page("First", () -> null);
                lists.page("Second", () -> null);
            });
            fields.group("Rewards", (group, rewards) -> {
                rewards.page("First", () -> null);
                rewards.page("Second", () -> null);
            }).value(Tags.WHITE + "2 lists").icon(Items.EMERALD);
        }, AddonTesting.operator());

        assertThat(SettingsFieldsTest.lore(buttons.get(0))).containsExactly("<white>2 settings");
        assertThat(SettingsFieldsTest.lore(buttons.get(1))).containsExactly("<white>2 lists");
        assertThat(buttons.get(1).item().is(Items.EMERALD)).isTrue();
    }

    /**
     * Checks that a group with one setting that the player may use shows that setting in its place, and that a group
     * without settings takes no slot.
     */
    @Test
    void aGroupWithOneSettingShowsItAndAnEmptyGroupTakesNoSlot() {
        var values = new Values();
        BiConsumer<SettingsPage, EditorFields> fields = (page, settings) -> {
            var target = Binding.target(values, () -> {});
            settings.group("Empty", (group, empty) -> {});
            settings.group("Badge", (group, badge) -> {
                badge.text("Badge Name", target.field("name"));
                badge.toggle("Gate the Warp", target.field("maxPp")).requires(DENIED, PermissionDefault.NONE);
            });
        };

        var player = GroupsTest.build(fields, AddonTesting.player());
        var allowed = GroupsTest.build(fields, AddonTesting.player(DENIED));

        assertThat(player).hasSize(1);
        assertThat(player.getFirst().index()).isZero();
        assertThat(KitPagesTest.name(player.getFirst())).isEqualTo("Badge Name");
        assertThat(KitPagesTest.name(allowed.getFirst())).isEqualTo("Badge");
    }

    /**
     * Checks that a gate on a group shows a barrier, and that a group whose settings the player may not use shows a
     * barrier too.
     */
    @Test
    void gatesCoverTheGroup() {
        var values = new Values();
        var gated = GroupsTest.build((page, fields) -> fields.group("Battle", (group, battle) -> GroupsTest.six(battle, values)).requires(DENIED, PermissionDefault.NONE), AddonTesting.operator());
        var inside = GroupsTest.build((page, fields) -> fields.group("Battle", (group, battle) -> {
            battle.number("Level Cap", Binding.target(values, () -> {}).field("level")).requires(DENIED, PermissionDefault.NONE);
            battle.toggle("Maximize PP", Binding.target(values, () -> {}).field("maxPp")).requires(DENIED, PermissionDefault.NONE);
        }), AddonTesting.operator());

        assertThat(KitPagesTest.name(gated.getFirst())).isEqualTo("No Permission");
        assertThat(KitPagesTest.name(inside.getFirst())).isEqualTo("No Permission");
    }

    /**
     * Checks that groups in groups have pages of their own, counted with their title paths, and that a group with one
     * setting has no page.
     */
    @Test
    void groupsNestAndCountTheirSettings() {
        var values = new Values();
        var page = SettingsPage.of("Gym Data", null, 3, (settings, fields) -> {
            fields.group("Battle", (group, battle) -> {
                GroupsTest.six(battle, values);
                battle.group("Rules", (rulesGroup, rules) -> {
                    rules.page("Vs Player", () -> null);
                    rules.page("Vs NPC", () -> null);
                });
            });
            fields.group("Badge", (group, badge) -> badge.page("Requirements", () -> null));
            fields.gap();
        });

        assertThat(AddonTesting.fieldCounts(page, AddonTesting.operator())).containsExactly(
                Map.entry("Gym Data", 2),
                Map.entry("Gym Data > Battle", 7),
                Map.entry("Gym Data > Battle > Rules", 2)
        );
        page.requires(DENIED, PermissionDefault.NONE);
        assertThat(AddonTesting.fieldCounts(page, AddonTesting.operator())).containsExactly(Map.entry("Gym Data", 0));
    }

    /**
     * Checks that a new row starts at the next row, that a row of its own ends with a new row, and that a new row at
     * the start of a row does nothing.
     */
    @Test
    void rowsStartAtTheFirstSlotOfARow() {
        var values = new Values();
        var buttons = GroupsTest.build((page, fields) -> {
            var target = Binding.target(values, () -> {});
            fields.newRow();
            fields.toggle("A", target.field("maxPp"));
            fields.newRow();
            fields.toggle("B", target.field("maxPp"));
            fields.row(row -> {
                row.toggle("C", target.field("maxPp"));
                row.toggle("D", target.field("maxPp"));
            });
            fields.toggle("E", target.field("maxPp"));
        }, AddonTesting.operator());

        assertThat(buttons).extracting(Button::index).containsExactly(0, 9, 18, 19, 27);
        assertThat(EditorFields.rows(0)).isEqualTo(1);
        assertThat(EditorFields.rows(9)).isEqualTo(1);
        assertThat(EditorFields.rows(10)).isEqualTo(2);
        assertThat(EditorFields.rows(100)).isEqualTo(6);
    }

    /**
     * Adds six settings.
     *
     * @param fields the fields
     * @param values the values
     */
    private static void six(EditorFields fields, Values values) {
        var target = Binding.target(values, () -> {});
        fields.number("Level Cap", target.field("level")).unit("level", "levels");
        fields.toggle("Maximize PP", target.field("maxPp"));
        fields.text("Name", target.field("name"));
        fields.text("Greeting", target.field("greeting"));
        fields.text("Other", target.field("name"));
        fields.unsupported("Boss Mode");
    }

    /**
     * Builds the settings of a page for a player.
     *
     * @param fields adds the settings
     * @param player the player who views the page
     * @return the buttons of the settings, without "Go Back"
     */
    private static List<Button> build(BiConsumer<SettingsPage, EditorFields> fields, PlayerReference player) {
        var buttons = AddonTesting.buttons(SettingsPage.of("Settings", null, 6, fields), player);
        return buttons.stream().filter(button -> button.index() < 45).toList();
    }

    /**
     * The values that the settings edit.
     */
    static final class Values {

        int level = 50;
        boolean maxPp;
        String name = "";
        String greeting = "A very long greeting that does not fit";
    }
}

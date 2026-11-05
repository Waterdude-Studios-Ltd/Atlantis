package de.waterdu.atlantis.gametest.file;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link Settings} values that need the item registry of the running server.
 */
public final class SettingsGameTest {

    private static final String BATCH = "atlantis_settings";

    private SettingsGameTest() {}

    /**
     * Checks that empty and air entries are left out of the parsed pinned decorations, and that a new list replaces
     * the cached result.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = BATCH)
    public static void pinnedDecorationsSkipEmptyEntriesAndFollowChanges(GameTestHelper helper) {
        var settings = new Settings();
        settings.setPinnedDecorations(new ArrayList<>(List.of(ConfigurableItemStack.of("minecraft:stone"))));
        helper.assertValueEqual(settings.getParsedPinnedDecorations(), List.of(Items.STONE), "first decorations");

        var changed = new ArrayList<ConfigurableItemStack>();
        changed.add(null);
        changed.add(ConfigurableItemStack.of("minecraft:air"));
        changed.add(ConfigurableItemStack.of("minecraft:dirt"));
        settings.setPinnedDecorations(changed);

        helper.assertValueEqual(settings.getParsedPinnedDecorations(), List.of(Items.DIRT), "changed decorations");
        helper.succeed();
    }
}

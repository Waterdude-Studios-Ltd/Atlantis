package de.waterdu.atlantis.client;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.trident.AddonProblem;
import de.waterdu.atlantis.trident.TridentMessage;
import de.waterdu.atlantis.trident.WorldGuard;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the text of the screen of {@link WorldGuardScreens}.
 */
@MinecraftBootstrapped
class WorldGuardScreensTest {

    /**
     * Checks that the text names each addon with its reason and the setting, and shows tags of a reason as they are.
     */
    @Test
    void namesTheAddonsAndTheSetting() {
        var text = WorldGuardScreens.message(new WorldGuard.Refusal(List.of(
                AddonProblem.of("a", TridentMessage.text("its setup failed: <red>[x]")),
                AddonProblem.ofFile(Path.of("mods/b.addon"), TridentMessage.text("it has no addon.json"))
        ))).getString();

        assertThat(text).isEqualTo("""
                These addons are not complete, so the world can lose their levels, blocks and items:

                a: its setup failed: <red>[x]
                mods/b.addon: it has no addon.json

                Fix them, then restart the game. To open worlds without them, set trident_require_all_addons to false in atlantis.aon, then restart.""");
    }

    /**
     * Checks that the text stays short: it shows four addons and the number of the others, and cuts a long reason.
     */
    @Test
    void staysShort() {
        var problems = IntStream.range(0, 6).mapToObj(index -> AddonProblem.of("addon" + index, TridentMessage.text("x\n".repeat(200)))).toList();

        var lines = WorldGuardScreens.message(new WorldGuard.Refusal(problems)).getString().split("\n");

        assertThat(lines).filteredOn(line -> line.startsWith("addon")).hasSize(4).allSatisfy(line -> assertThat(line).hasSizeLessThan(135).endsWith("…"));
        assertThat(lines).contains("In the log: 2 more addons");
        assertThat(WorldGuardScreens.message(new WorldGuard.Refusal(problems.subList(0, 5))).getString().split("\n")).contains("In the log: 1 more addon");
    }
}

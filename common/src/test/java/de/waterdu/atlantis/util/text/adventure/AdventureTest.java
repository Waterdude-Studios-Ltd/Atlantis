package de.waterdu.atlantis.util.text.adventure;

import com.google.gson.GsonBuilder;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.text.ShownText;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Tests how {@link Adventure} reads MiniMessage strings that hold legacy codes.
 */
@MinecraftBootstrapped
class AdventureTest {

    /**
     * Checks that a {@code §} code in a MiniMessage string becomes a style, and that {@code &} stays text.
     */
    @Test
    void parseReadsSectionCodesAsStyles() {
        assertThat(ShownText.of(Adventure.compile("<red>§bHi"))).isEqualTo("aqua\"Hi\"");
        assertThat(ShownText.of(Adventure.compile("<red>A §lb</red> c"))).isEqualTo("red\"A \" red+bold\"b\" none\" c\"");
        assertThat(ShownText.of(Adventure.compile("§aHi"))).isEqualTo("green\"Hi\"");
        assertThat(ShownText.of(Adventure.compile("<red>&bHi"))).isEqualTo("red\"&bHi\"");
        assertThat(Adventure.plain(Adventure.parse("<red>§bHi"))).isEqualTo("Hi");
    }

    /**
     * Checks that a {@code §} in the value of an event stays in the event.
     */
    @Test
    void parseKeepsSectionCodesInEvents() {
        var click = Adventure.parse("<click:run_command:'/say §cHi'>Click").clickEvent();
        var hover = Adventure.parse("<hover:show_text:'<red>§bHi'>Hover").hoverEvent();

        assertThat(click).isEqualTo(ClickEvent.runCommand("/say §cHi"));
        assertThat(hover).isNotNull();
        assertThat(hover.action()).isEqualTo(HoverEvent.Action.SHOW_TEXT);
        assertThat(Adventure.plain((Component) hover.value())).isEqualTo("§bHi");
    }

    /**
     * Checks that a config component whose text holds a {@code §} code can be written and read again.
     */
    @Test
    void aComponentWithASectionCodeCanBeWrittenAndRead() {
        var gson = new GsonBuilder().registerTypeHierarchyAdapter(Component.class, new Adventure.ComponentTypeAdapter()).create();
        var json = gson.toJson(Component.text("§aHi"), Component.class);

        assertThat(ShownText.of(Adventure.toNative(gson.fromJson(json, Component.class)))).isEqualTo("green\"Hi\"");
    }

    /**
     * Checks over many generated mixes of tags, escapes and codes that {@link Adventure#parse} and
     * {@link Adventure#compile} never throw.
     */
    @Test
    void generatedMixesNeverThrow() {
        var parts = List.of(
                "<red>", "</red>", "<bold>", "<reset>", "<gradient:red:blue>", "</gradient>", "<gradient:§c:blue>", "<rainbow>",
                "<transition:red:blue:0.5>", "<font:uniform>", "<font:§a>", "<newline>", "<click:run_command:'/say §cme'>",
                "<click:§c:x>", "</click>", "<hover:show_text:'§cHi <red>x'>", "<hover:show_text:§c>", "<hover:show_item:diamond:2>",
                "<hover:show_item:§a>", "<hover:show_entity:pig:nope>", "</hover>", "<insert:§ax>", "<key:key.§a>", "<lang:a.b:'§cx':'<red>y'>",
                "<lang_or:a.b:'§cx':y>", "<selector:@a:'§c'>", "<score:§a:b>", "<nbt:entity:@s:'§a'>", "<unknown>", "<", ">", "'", "\"",
                "\\", "\\\\", "\\<", "&", "&a", "&#ff0000", "§", "§§", "§c", "§K", "§r", "§x", "§#00ff00", "\uFDD0", "\uFDD0c", "a", "Bob", " ", "\n", "\uD83D\uDE00"
        );
        var random = new Random(20261221);
        for (var i = 0; i < 40_000; i++) {
            var mix = new StringBuilder();
            var count = random.nextInt(8);
            for (var part = 0; part < count; part++) {
                mix.append(parts.get(random.nextInt(parts.size())));
            }

            var text = mix.toString();
            assertThatCode(() -> Adventure.compile(text)).as("'%s'", text).doesNotThrowAnyException();
        }
    }
}

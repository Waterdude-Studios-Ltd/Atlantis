package de.waterdu.atlantis.util.text;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link Text} and {@link Text.Immutable}.
 */
@MinecraftBootstrapped
class TextTest {

    private final Gson gson = new GsonBuilder()
            .registerTypeAdapter(Text.class, new Text.TypeAdapter())
            .registerTypeAdapter(Text.Immutable.class, new Text.Immutable.TypeAdapter())
            .registerTypeAdapter(Text.Compiled.class, new Text.Compiled.TypeAdapter())
            .create();

    /**
     * Checks that the factory methods read strings, components and other objects, that {@code null} gives an empty
     * text, and which factories give immutable text.
     */
    @Test
    void factories() {
        assertThat(Text.of("value").get()).isEqualTo("value");
        assertThat(Text.of(Component.literal("component")).get()).isEqualTo("component");
        assertThat(Text.of((Object) 5).get()).isEqualTo("5");
        assertThat(Text.of((Object) null).get()).isEmpty();
        assertThat((Object) Text.empty()).isInstanceOf(Text.Immutable.class);
        assertThat(Text.empty().isEmpty()).isTrue();
        assertThat((Object) Text.of(Text.of("mutable"))).isInstanceOf(Text.Immutable.class).isEqualTo(Text.of("mutable"));
    }

    /**
     * Checks that the changing methods of mutable text change the text itself and return it.
     */
    @Test
    void mutableTextChangesInPlace() {
        var text = Text.of("b");

        assertThat((Object) text.append("c").prepend("a")).isSameAs(text);
        assertThat(text.get()).isEqualTo("abc");
        assertThat(text.append(Text.of("d")).prepend(Text.of("_")).get()).isEqualTo("_abcd");
        assertThat(text.set("x").get()).isEqualTo("x");
        assertThat(text.set(Text.of("y")).get()).isEqualTo("y");
        assertThat(text.clear().isEmpty()).isTrue();
    }

    /**
     * Checks that the changing methods of immutable text return changed copies and leave the original unchanged.
     */
    @Test
    void immutableTextReturnsCopies() {
        var text = Text.Immutable.of("b");

        assertThat(text.append("c").get()).isEqualTo("bc");
        assertThat(text.prepend("a").get()).isEqualTo("ab");
        assertThat(text.append(Text.of("c")).get()).isEqualTo("bc");
        assertThat(text.prepend(Text.of("a")).get()).isEqualTo("ab");
        assertThat(text.set("x").get()).isEqualTo("x");
        assertThat(text.set(Text.of("x")).get()).isEqualTo("x");
        assertThat(text.clear().isEmpty()).isTrue();
        assertThat(text.get()).isEqualTo("b");
    }

    /**
     * Checks that {@code raw}, {@code compiled} and {@code translatable} return copies, and that the flags control
     * color codes and translation when the text compiles.
     */
    @Test
    void immutableFlagsReturnCopies() {
        var text = Text.Immutable.of("&aGreen");

        var raw = text.raw();

        assertThat((Object) raw).isNotSameAs(text);
        assertThat(raw.compile().getString()).isEqualTo("&aGreen");
        assertThat(text.compile().getString()).isEqualTo("§aGreen");
        assertThat(raw.compiled().compile().getString()).isEqualTo("§aGreen");
        assertThat(text.translatable().compile().getContents()).isInstanceOf(TranslatableContents.class);
        assertThat(text.compile().getContents()).isNotInstanceOf(TranslatableContents.class);
    }

    /**
     * Checks that {@code mutable}, {@code immutable} and {@code copy} give text of the correct kind with the same
     * value.
     */
    @Test
    void mutableAndImmutableConversions() {
        var immutable = Text.Immutable.of("value");

        assertThat((Object) immutable.mutable()).isNotInstanceOf(Text.Immutable.class).isEqualTo(immutable);
        assertThat((Object) Text.of("value").immutable()).isInstanceOf(Text.Immutable.class);
        assertThat((Object) Text.of("value").copy()).isEqualTo(Text.of("value")).isNotSameAs(immutable);
    }

    /**
     * Checks that the string methods give the same results as on {@link String}, and that they do not change the
     * text.
     */
    @Test
    void stringOperations() {
        var text = Text.of("Hello World");

        assertThat(text.contains("lo W")).isTrue();
        assertThat(text.startsWith("Hello")).isTrue();
        assertThat(text.startsWith(Text.of("World"), 6)).isTrue();
        assertThat(text.startsWith("World", 6)).isTrue();
        assertThat(text.startsWith(Text.of("Hello"))).isTrue();
        assertThat(text.endsWith("World")).isTrue();
        assertThat(text.endsWith(Text.of("World"))).isTrue();
        assertThat(text.equalsIgnoreCase("hello world")).isTrue();
        assertThat(text.equalsIgnoreCase(Text.of("HELLO WORLD"))).isTrue();
        assertThat(text.split(" ")).containsExactly("Hello", "World");
        assertThat(text.split(Text.of("o"))).containsExactly("Hell", " W", "rld");
        assertThat(text.replace("World", "There").get()).isEqualTo("Hello There");
        assertThat(text.toLowerCase().get()).isEqualTo("hello world");
        assertThat(text.toUpperCase().get()).isEqualTo("HELLO WORLD");
        assertThat(Text.of("  padded ").trim().get()).isEqualTo("padded");
        assertThat(text.get()).isEqualTo("Hello World");
    }

    /**
     * Checks the {@link CharSequence} methods, {@code compareTo}, and that text equals and hashes like its string.
     */
    @Test
    void charSequenceAndComparison() {
        var text = Text.of("abc");

        assertThat(text.length()).isEqualTo(3);
        assertThat(text.charAt(1)).isEqualTo('b');
        assertThat(text.subSequence(1, 3).toString()).isEqualTo("bc");
        assertThat(text.chars().toArray()).containsExactly('a', 'b', 'c');
        assertThat(text.codePoints().count()).isEqualTo(3);
        assertThat(text.toString()).isEqualTo("abc");
        assertThat(text.compareTo(Text.of("abd"))).isNegative();
        assertThat((Object) text).isEqualTo(Text.of("abc")).hasSameHashCodeAs("abc");
        assertThat(text.equals("abc")).isTrue();
    }

    /**
     * Checks that {@code format} fills named placeholders such as {@code %player%}, and leaves a numbered {@code %1}
     * as text.
     */
    @Test
    void format() {
        var player = Placeholder.of("player");
        var points = Placeholder.of("points");

        assertThat(Text.of("%player% has %points% points, %1 total").format(player.with("Steve"), points.with(5)).get())
                .isEqualTo("Steve has 5 points, %1 total");
    }

    /**
     * Checks that empty text compiles to a space, unless {@code compile(false)} is used.
     */
    @Test
    void compileEmptyTextAddsASpaceUnlessAsked() {
        assertThat(Text.of("").compile().getString()).isEqualTo(" ");
        assertThat(Text.of("").compile(false).getString()).isEmpty();
    }

    /**
     * Checks that {@code compileWithEvent} and {@code compileWithEvents} put click and hover events on the style of
     * plain text.
     */
    @Test
    void compileWithEventsAppliesToPlainText() {
        var click = Text.of("click").compileWithEvent(ClickEvent.Action.RUN_COMMAND, "/atlantis");
        var hover = Text.of("hover").compileWithEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("tip"));
        var both = Text.of("both").compileWithEvents(ClickEvent.Action.SUGGEST_COMMAND, "/x", HoverEvent.Action.SHOW_TEXT, Component.literal("tip"));

        assertThat(click.getStyle().getClickEvent()).isEqualTo(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/atlantis"));
        assertThat(hover.getStyle().getHoverEvent()).isEqualTo(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("tip")));
        assertThat(both.getStyle().getClickEvent()).isEqualTo(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/x"));
        assertThat(both.getStyle().getHoverEvent()).isNotNull();
    }

    /**
     * Checks that a click event is put on the root and on each sibling of text with hex colors.
     */
    @Test
    void compileWithEventsAppliesToEverySegment() {
        var component = Text.of("&#ff0000Red &#00ff00Green").compileWithEvent(ClickEvent.Action.RUN_COMMAND, "/x");

        assertThat(component.getStyle().getClickEvent()).isNotNull();

        for (var sibling : component.getSiblings()) {
            assertThat(sibling.getStyle().getClickEvent()).isEqualTo(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/x"));
        }
    }

    /**
     * Checks that text is written as a JSON string, and that immutable text with a flag set is written as an object
     * that reads back with the same flags.
     */
    @Test
    void typeAdapters() {
        assertThat(this.gson.toJson(Text.of("value"), Text.class)).isEqualTo("\"value\"");
        assertThat(this.gson.fromJson("\"value\"", Text.class).get()).isEqualTo("value");

        assertThat(this.gson.toJson(Text.Immutable.of("value"), Text.Immutable.class)).isEqualTo("\"value\"");
        var flagged = (Text.Immutable) Text.Immutable.of("value");
        flagged.raw = true;
        var json = this.gson.toJson(flagged, Text.Immutable.class);
        assertThat(json).isEqualTo("{\"value\":\"value\",\"raw\":true,\"translate\":false}");
        var parsed = this.gson.fromJson(json, Text.Immutable.class);
        assertThat(parsed.raw).isTrue();
        assertThat(parsed.translate).isFalse();
        assertThat(this.gson.fromJson("\"plain\"", Text.Immutable.class).raw).isFalse();

        var miniMessage = this.gson.toJson(Text.of("<red>value").miniMessage(), Text.class);
        assertThat(JsonParser.parseString(miniMessage)).isEqualTo(JsonParser.parseString("{\"value\":\"<red>value\",\"miniMessage\":true}"));
        assertThat(this.gson.fromJson(miniMessage, Text.class).miniMessage).isTrue();
        var flaggedMiniMessage = (Text.Immutable) Text.Immutable.of("<red>value");
        flaggedMiniMessage.miniMessage = true;
        var immutableMiniMessage = this.gson.toJson(flaggedMiniMessage, Text.Immutable.class);
        assertThat(JsonParser.parseString(immutableMiniMessage)).isEqualTo(JsonParser.parseString("{\"value\":\"<red>value\",\"raw\":false,\"translate\":false,\"miniMessage\":true}"));
        assertThat(this.gson.fromJson(immutableMiniMessage, Text.Immutable.class).miniMessage).isTrue();
    }

    /**
     * Checks that a compiled text keeps its component in a file, in a field of each text type and in a list, that its
     * literal text is not read as tags or codes later, and that the file holds the plain text too.
     */
    @Test
    void typeAdaptersKeepACompiledText() {
        var component = Component.literal("<red>&aNo tag ").withStyle(ChatFormatting.GOLD)
                .append(Component.translatable("block.minecraft.stone", "x", Component.literal("y").withStyle(ChatFormatting.BOLD)))
                .append(Component.keybind("key.jump"));
        var saved = new Saved();
        saved.text = Text.Compiled.of(component);
        saved.immutable = Text.Compiled.of(component);
        saved.compiled = Text.Compiled.of(component);
        saved.texts = List.of(Text.of("&aplain"), Text.Compiled.of(Component.literal("<red>x")));

        var json = this.gson.toJson(saved);
        var read = this.gson.fromJson(json, Saved.class);

        assertThat(read.text.compile()).isEqualTo(component);
        assertThat(read.immutable.compile()).isEqualTo(component);
        assertThat(read.compiled.compile()).isEqualTo(component);
        assertThat(read.texts.get(0).get()).isEqualTo("&aplain");
        assertThat(read.texts.get(1).compile()).isEqualTo(Component.literal("<red>x"));
        var texts = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("texts");
        assertThat(texts.get(0).getAsString()).isEqualTo("&aplain");
        assertThat(texts.get(1).getAsJsonObject().get("value").getAsString()).isEqualTo("<red>x");
        assertThat(texts.get(1).getAsJsonObject().get("component").getAsString()).isEqualTo("\"<red>x\"");
        assertThat(texts.get(1).getAsJsonObject().get("data_version").getAsInt()).isEqualTo(SharedConstants.getCurrentVersion().getDataVersion().getVersion());
        assertThat(this.gson.toJson(read)).isEqualTo(json);
        assertThat(this.gson.fromJson("\"&ahand made\"", Text.Compiled.class).compile()).isEqualTo(Text.of("&ahand made").compile());
    }

    /**
     * Checks that a component that cannot be read, such as one with contents of a mod that was removed, gives the plain text
     * as literal text with one warning, that the next save keeps the component, and that a component without plain text is
     * refused.
     */
    @Test
    void aComponentThatCannotBeReadGivesThePlainText() {
        try (var log = LogCapture.atlantis()) {
            var json = "{\"value\":\"<red>Sword\",\"component\":\"{\\\"type\\\":\\\"gone:item\\\"}\",\"data_version\":1}";
            var read = this.gson.fromJson(json, Text.class);

            assertThat(read.compile()).isEqualTo(Component.literal("<red>Sword"));
            assertThat(log.events(Level.WARN)).hasSize(1);
            assertThat(JsonParser.parseString(this.gson.toJson(read, Text.class))).isEqualTo(JsonParser.parseString(json));
        }

        assertThatThrownBy(() -> this.gson.fromJson("{\"component\": \"broken {\"}", Text.class)).isInstanceOf(JsonParseException.class);
    }

    /**
     * Checks that the next save keeps the object of a newer game, whose component can hold more than this game reads.
     */
    @Test
    void aComponentOfANewerGameIsKept() {
        var newer = SharedConstants.getCurrentVersion().getDataVersion().getVersion() + 1;
        var json = "{\"value\":\"Sword\",\"component\":\"{\\\"text\\\":\\\"Sword\\\",\\\"later_key\\\":1}\",\"data_version\":" + newer + "}";
        var read = this.gson.fromJson(json, Text.class);

        assertThat(read.compile()).isEqualTo(Component.literal("Sword"));
        assertThat(JsonParser.parseString(this.gson.toJson(read, Text.class))).isEqualTo(JsonParser.parseString(json));
    }

    /**
     * A data object with texts.
     */
    private static final class Saved {

        private Text text;
        private Text.Immutable immutable;
        private Text.Compiled compiled;
        private List<Text> texts;
    }
}

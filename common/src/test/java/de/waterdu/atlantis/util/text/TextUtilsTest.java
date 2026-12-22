package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import java.util.Random;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Tests {@link TextUtils}.
 */
@MinecraftBootstrapped
class TextUtilsTest {

    /**
     * Flattens a component and its siblings into a list of styled segments. Segments with no text are left out.
     *
     * @param component the component to flatten
     * @return a copy of each segment with its own style, in order
     */
    private static List<Component> segments(Component component) {
        var segments = new ArrayList<Component>();
        var own = component.plainCopy().withStyle(component.getStyle());
        if (!own.getString().isEmpty()) {
            segments.add(own);
        }

        for (var sibling : component.getSiblings()) {
            segments.addAll(segments(sibling));
        }

        return segments;
    }

    /**
     * Gets the RGB value of the color of a component. Throws a {@link NullPointerException} if the component has no
     * color.
     *
     * @param component the component to read
     * @return the RGB value
     */
    private static int color(Component component) {
        return component.getStyle().getColor().getValue();
    }

    /**
     * Checks that {@link TextUtils#colorize} changes {@code &} codes to {@code §} codes and leaves plain and empty text
     * unchanged.
     */
    @Test
    void legacyColorCodesAreKept() {
        assertThat(TextUtils.colorize("&aGreen &lBold").getString()).isEqualTo("§aGreen §lBold");
        assertThat(TextUtils.colorize("plain").getString()).isEqualTo("plain");
        assertThat(TextUtils.colorize("").getString()).isEmpty();
    }

    /**
     * Checks that a style code after a color code keeps the color, also with text between them and directly after
     * each other, as the client shows the codes of one string.
     */
    @Test
    void aStyleCodeKeepsTheColorBeforeIt() {
        assertThat(ShownText.of(TextUtils.colorize("&aGreen &lBold"))).isEqualTo("green\"Green \" green+bold\"Bold\"");
        assertThat(ShownText.of(TextUtils.colorize("&b&lHeader&f value"))).isEqualTo("aqua+bold\"Header\" white\" value\"");
        assertThat(ShownText.of(Text.of("&b&lHeader").compile())).isEqualTo("aqua+bold\"Header\"");
        assertThat(ShownText.of(TextUtils.colorize("&#ff0000Red&lBold"))).isEqualTo("#ff0000\"Red\" none+bold\"Bold\"");
    }

    /**
     * Checks that a {@code &#rrggbb} code is removed from the text and sets the color.
     */
    @Test
    void hexColor() {
        var component = TextUtils.colorize("&#ff0000Red");

        assertThat(component.getString()).isEqualTo("Red");
        assertThat(color(segments(component).getFirst())).isEqualTo(0xff0000);
    }

    /**
     * Checks that text before a hex code stays uncolored and the text after it gets the color.
     */
    @Test
    void hexColorAfterPlainText() {
        var component = TextUtils.colorize("Plain &#00ff00Green");
        var segments = segments(component);

        assertThat(component.getString()).isEqualTo("Plain Green");
        assertThat(segments).hasSize(2);
        assertThat(segments.getFirst().getStyle().getColor()).isNull();
        assertThat(color(segments.get(1))).isEqualTo(0x00ff00);
    }

    /**
     * Checks that each hex code starts a new segment with its own color, and that a legacy code after them is kept.
     */
    @Test
    void consecutiveHexColors() {
        var segments = segments(TextUtils.colorize("&#ff0000Red&#0000ffBlue&aLegacy"));

        assertThat(segments).extracting(Component::getString).containsExactly("Red", "Blue", "§aLegacy");
        assertThat(color(segments.get(0))).isEqualTo(0xff0000);
        assertThat(color(segments.get(1))).isEqualTo(0x0000ff);
    }

    /**
     * Checks that style codes in brackets after a hex code apply only the given styles.
     */
    @Test
    void hexStyles() {
        var component = TextUtils.colorize("&#ff0000[lo]Styled");
        var styled = segments(component).getFirst();

        assertThat(component.getString()).isEqualTo("Styled");
        assertThat(styled.getStyle().isBold()).isTrue();
        assertThat(styled.getStyle().isItalic()).isTrue();
        assertThat(styled.getStyle().isUnderlined()).isFalse();
    }

    /**
     * Checks that brackets after a color code are text unless they hold only style codes, and that {@code \[} and
     * empty brackets give a literal {@code [}.
     */
    @Test
    void bracketsAfterAColorCodeAreTextUnlessTheyHoldStyles() {
        assertThat(TextUtils.colorize("&#FFAA00[VIP] Steve").getString()).isEqualTo("[VIP] Steve");
        assertThat(TextUtils.colorize("&#@FF0000-0000FF[Admin] Bob").getString()).isEqualTo("[Admin] Bob");
        assertThat(TextUtils.colorize("&#FFAA00\\[lo] Steve").getString()).isEqualTo("[lo] Steve");
        assertThat(TextUtils.colorize("&#FFAA00[][lo] Steve").getString()).isEqualTo("[lo] Steve");
        assertThat(segments(TextUtils.colorize("&#FF0000[Admin] Bob")).getFirst().getStyle().isUnderlined()).isFalse();
    }

    /**
     * Checks that a gradient with three colors has each color at its place, for any text length, and never throws.
     */
    @Test
    void gradientsWithThreeColorsHitEachColor() {
        for (var text : List.of("Hello World", "HelloWorld", "AB", "ABC")) {
            var segments = segments(TextUtils.colorize("&#@FF0000-00FF00-0000FF" + text));

            assertThat(segments).hasSize(text.length());
            assertThat(color(segments.getFirst())).isEqualTo(0xFF0000);
            assertThat(color(segments.getLast())).isEqualTo(0x0000FF);
        }

        var odd = segments(TextUtils.colorize("&#@FF0000-00FF00-0000FFABCDE"));
        assertThat(color(odd.get(2))).isEqualTo(0x00FF00);
    }

    /**
     * Checks that a one-character gradient has its first color, and that a gradient with one color is a solid color.
     */
    @Test
    void shortGradientsUseTheFirstColor() {
        assertThat(color(segments(TextUtils.colorize("&#@ff0000-0000ffA")).getFirst())).isEqualTo(0xff0000);
        var solid = segments(TextUtils.colorize("&#@00ff00abc"));
        assertThat(solid).extracting(Component::getString).containsExactly("abc");
        assertThat(color(solid.getFirst())).isEqualTo(0x00ff00);
    }

    /**
     * Checks that malformed hex and gradient codes are text and never throw.
     */
    @Test
    void malformedCodesAreText() {
        assertThat(TextUtils.colorize("&#1 Player").getString()).isEqualTo("&#1 Player");
        assertThat(TextUtils.colorize("&#@FF00").getString()).isEqualTo("&#@FF00");
        assertThat(TextUtils.colorize("&#@FF0000abc").getString()).isEqualTo("abc");
        assertThat(TextUtils.colorize("&#@FF0000Hello World").getString()).isEqualTo("Hello World");
        assertThat(TextUtils.colorize("&#@FF0000xABCDEFghij").getString()).isEqualTo("xABCDEFghij");
    }

    /**
     * Checks that a {@code -} after the last color of a gradient is text, unless 6 hex digits follow it, and that
     * empty brackets end the colors.
     */
    @Test
    void aDashAfterTheLastGradientColorIsText() {
        assertThat(TextUtils.colorize("&#@FF0000-0000FF-1 lives").getString()).isEqualTo("-1 lives");
        assertThat(TextUtils.colorize("&#@FF0000-0000FF- Title").getString()).isEqualTo("- Title");
        assertThat(TextUtils.colorize("&#@FF0000-0000FF-Facade!").getString()).isEqualTo("!");
        assertThat(TextUtils.colorize("&#@FF0000-0000FF[]-Facade").getString()).isEqualTo("-Facade");
    }

    /**
     * Checks that {@code &r} after a leading hex code resets to an empty style.
     */
    @Test
    void resetAfterALeadingHexCodeClearsTheStyle() {
        var component = TextUtils.colorize("&#FF0000[l]Title&r plain");

        assertThat(component.getStyle().isEmpty()).isTrue();
        assertThat(component.getSiblings()).hasSize(2);
        assertThat(component.getSiblings().get(1).getStyle().getColor()).isNull();
        assertThat(component.getSiblings().get(1).getString()).isEqualTo("§r plain");
    }

    /**
     * Checks that a {@code &} that does not start a code is text, that {@code &&} is a literal {@code &}, and that
     * {@link TextUtils#escape} keeps text as it is.
     */
    @Test
    void ampersandsThatStartNoCodeAreText() {
        assertThat(TextUtils.colorize("Tom & Jerry").getString()).isEqualTo("Tom & Jerry");
        assertThat(TextUtils.colorize("AT&&T &&a").getString()).isEqualTo("AT&T &a");
        assertThat(TextUtils.colorize("trailing &").getString()).isEqualTo("trailing &");
        assertThat(TextUtils.colorize("&#FF0000" + TextUtils.escape("[lo] &aRock &#1")).getString()).isEqualTo("[lo] &aRock &#1");
    }

    /**
     * Checks that a {@code #} that is not part of a hex code stays in the text.
     */
    @Test
    void leadingHashIsKept() {
        assertThat(TextUtils.colorize("#1 Player").getString()).isEqualTo("#1 Player");
        assertThat(TextUtils.colorize("#1 &#ff0000Player").getString()).isEqualTo("#1 Player");
    }

    /**
     * Checks that a gradient code gives one segment for each character, from the start color to the end color.
     */
    @Test
    void gradientRunsFromStartToEndColor() {
        var component = TextUtils.colorize("&#@ff0000-0000ffABCD");
        var segments = segments(component);

        assertThat(component.getString()).isEqualTo("ABCD");
        assertThat(segments).hasSize(4);
        assertThat(color(segments.getFirst())).isEqualTo(0xff0000);
        assertThat(color(segments.getLast())).isEqualTo(0x0000ff);
    }

    /**
     * Checks that style codes after a gradient code apply to each segment of the gradient.
     */
    @Test
    void gradientWithStyles() {
        var segments = segments(TextUtils.colorize("&#@ff0000-0000ff[n]AB"));

        assertThat(segments).isNotEmpty().allSatisfy(segment -> assertThat(segment.getStyle().isUnderlined()).isTrue());
    }

    /**
     * Checks that {@link TextUtils#getStyleArray} sets a flag for each style code in any case, and ignores other
     * codes.
     *
     * @param codes the style codes
     * @param obfuscated the expected obfuscated flag
     * @param bold the expected bold flag
     * @param strikethrough the expected strikethrough flag
     * @param underlined the expected underlined flag
     * @param italic the expected italic flag
     */
    @ParameterizedTest
    @CsvSource({
            "klmno, true,  true,  true,  true,  true",
            "LO,    false, true,  false, false, true",
            "lr,    false, false, false, false, false",
            "x,     false, false, false, false, false",
    })
    void styleArray(String codes, boolean obfuscated, boolean bold, boolean strikethrough, boolean underlined, boolean italic) {
        assertThat(TextUtils.getStyleArray(codes)).containsExactly(obfuscated, bold, strikethrough, underlined, italic);
    }

    /**
     * Checks that {@link TextUtils#applyStyleArray} applies the styles to the component and to its siblings.
     */
    @Test
    void applyStyleArrayReachesSiblings() {
        var component = Component.literal("a").append(Component.literal("b"));

        TextUtils.applyStyleArray(component, new boolean[]{false, true, false, false, false});

        assertThat(component.getStyle().isBold()).isTrue();
        assertThat(component.getSiblings().getFirst().getStyle().isBold()).isTrue();
    }

    /**
     * Checks that {@link TextUtils#combine} joins strings, components and other objects with no separator.
     */
    @Test
    void combine() {
        assertThat(TextUtils.combine("a", Component.literal("b"), 3).getString()).isEqualTo("ab3");
    }

    /**
     * Checks the start index, end index and separator of the {@code concat} methods, and the {@code concatExcept} and
     * {@code join} methods.
     */
    @Test
    void concat() {
        var words = new String[]{"a", "b", "c", "d"};

        assertThat(TextUtils.concat(words)).isEqualTo("a b c d");
        assertThat(TextUtils.concat(1, ",", words)).isEqualTo("b,c,d");
        assertThat(TextUtils.concat(1, 3, "-", words)).isEqualTo("b-c");
        assertThat(TextUtils.concat(5, " ", words)).isEmpty();
        assertThat(TextUtils.concatExcept(2, "X", " ", words)).isEqualTo("a b X d");
        assertThat(TextUtils.join(new String[]{"a"}, "b", "c")).containsExactly("a", "b", "c");
    }

    /**
     * Checks that {@code stripNewlines} removes only real newlines, and that {@code stripSpecialCharacters} removes
     * accented characters but keeps spaces.
     */
    @Test
    void stripping() {
        assertThat(TextUtils.stripNewlines("a\nb\\nc")).isEqualTo("ab\\nc");
        assertThat(TextUtils.stripSpecialCharacters("héllo wörld")).isEqualTo("hllo wrld");
    }

    /**
     * Checks that {@link TextUtils#capitalizeEachWord} capitalizes each word except the given minor words, and always
     * capitalizes the first word.
     */
    @Test
    void capitalizeEachWord() {
        assertThat(TextUtils.capitalizeEachWord("THE lord OF the rings")).isEqualTo("The Lord of the Rings");
        assertThat(TextUtils.capitalizeEachWord("a tale", Set.of())).isEqualTo("A Tale");
        assertThat(TextUtils.capitalizeEachWord("tale of a tale", Set.of("tale"))).isEqualTo("Tale Of A tale");
        assertThat(TextUtils.capitalizeEachWord(Text.of("of mice")).get()).isEqualTo("Of Mice");
    }

    /**
     * Checks that {@code asText}, {@code asComponent}, {@code asString}, {@code toArray} and {@code toMutableArray}
     * convert each kind of object, and return text and components unchanged where possible.
     */
    @Test
    void textConversions() {
        var text = Text.of("text");

        assertThat((Object) TextUtils.asText(text)).isSameAs(text);
        assertThat(TextUtils.asText(Component.literal("component")).get()).isEqualTo("component");
        assertThat(TextUtils.asText(null).get()).isEmpty();
        assertThat(TextUtils.asText(42).get()).isEqualTo("42");

        MutableComponent component = Component.literal("c");
        assertThat(TextUtils.asComponent(component)).isSameAs(component);
        assertThat(TextUtils.asComponent(Text.of("&aX")).getString()).isEqualTo("§aX");
        assertThat(TextUtils.asComponent(7).getString()).isEqualTo("7");

        assertThat(TextUtils.asString(component)).isEqualTo("c");
        assertThat(TextUtils.asString(text)).isEqualTo("text");
        assertThat(TextUtils.asString(7)).isEqualTo("7");

        var array = TextUtils.toArray(new Object[]{"a", Text.Immutable.of("b")});
        assertThat(array).extracting(Text::get).containsExactly("a", "b");
        assertThat((Object) TextUtils.toMutableArray(new Object[]{Text.Immutable.of("b")})[0]).isNotInstanceOf(Text.Immutable.class);
    }

    /**
     * Checks that with no placeholder provider, the placeholder methods leave the placeholders in the text.
     */
    @Test
    void placeholdersWithoutAProviderLeaveTextUnchanged() {
        assertThat(TextUtils.asTextWithPlaceholders("%player%", new Object()).get()).isEqualTo("%player%");
        assertThat(TextUtils.asTextWithPlaceholders("%player%", List.<Object>of("context")).get()).isEqualTo("%player%");
        assertThat(TextUtils.asComponentWithPlaceholders("&aHi", new Object()).getString()).isEqualTo("§aHi");
        assertThat(Text.of("%x%").formatPlaceholders(1, 2).get()).isEqualTo("%x%");
    }

    /**
     * Checks that {@code countCharOccurrence} counts a character, and that {@code countCharOccurrenceDifference} gives
     * the difference between the counts of two characters.
     */
    @Test
    void counting() {
        assertThat(TextUtils.countCharOccurrence("a(b(c))", '(')).isEqualTo(2);
        assertThat(TextUtils.countCharOccurrenceDifference("a(b(c)", '(', ')')).isEqualTo(1);
    }

    /**
     * Checks that {@code isNumber} accepts only digits, that {@code isNumberParsable} accepts any parsable number and
     * that {@code isNumeral} accepts only a digit.
     */
    @Test
    void numbers() {
        assertThat(TextUtils.isNumber("0123")).isTrue();
        assertThat(TextUtils.isNumber("1.5")).isFalse();
        assertThat(TextUtils.isNumber("-1")).isFalse();
        assertThat(TextUtils.isNumberParsable("-1.5e3")).isTrue();
        assertThat(TextUtils.isNumberParsable("abc")).isFalse();
        assertThat(TextUtils.isNumeral('7')).isTrue();
        assertThat(TextUtils.isNumeral('x')).isFalse();
    }

    /**
     * Checks that {@link TextUtils#empty()} gives a component that holds one space.
     */
    @Test
    void emptyIsASpace() {
        assertThat(TextUtils.empty().getString()).isEqualTo(" ");
    }

    /**
     * Checks that a count uses the singular noun only for one.
     */
    @Test
    void countUsesTheSingularOnlyForOne() {
        assertThat(TextUtils.count(0, "player", "players")).isEqualTo("0 players");
        assertThat(TextUtils.count(1, "player", "players")).isEqualTo("1 player");
        assertThat(TextUtils.count(2, "entity", "entities")).isEqualTo("2 entities");
    }

    /**
     * Checks that {@link TextUtils#compile} gives the same component as {@link TextUtils#colorize} for strings without
     * formatting tags, including strings with angle brackets and tags that are not formatting tags.
     *
     * @param in the string to compile
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "", "plain", "&aGreen &lBold", "&#ff0000Red", "&#@FF0000-0000FF[Admin] Bob", "AT&&T &&a", "Tom & Jerry",
            "I <3 you", "a < b > c", "<", "<>", "<click:run_command:/op me>Click", "<hover:show_text:'x'>Hover",
            "<unknown>tag", "&c<3 &#FFAA00[lo]Steve", "%player% <not a tag>"
    })
    void compileWithoutTagsIsColorize(String in) {
        assertThat(TextUtils.compile(in)).isEqualTo(TextUtils.colorize(in));
    }

    /**
     * Checks that {@link TextUtils#compile} applies formatting tags and the color codes between them.
     */
    @Test
    void compileAppliesFormattingTags() {
        var red = segments(TextUtils.compile("<red>Red</red> plain"));
        assertThat(red.getFirst().getString()).isEqualTo("Red");
        assertThat(color(red.getFirst())).isEqualTo(0xFF5555);
        assertThat(red.getLast().getString()).isEqualTo(" plain");
        assertThat(red.getLast().getStyle().getColor()).isNull();

        var mixed = segments(TextUtils.compile("<bold>&#00ff00Green</bold>"));
        assertThat(mixed.getFirst().getString()).isEqualTo("Green");
        assertThat(color(mixed.getFirst())).isEqualTo(0x00FF00);
        assertThat(TextUtils.compile("<bold>&#00ff00Green</bold>").getStyle().isBold()).isTrue();

        assertThat(TextUtils.compile("<#123456>Hex").getString()).isEqualTo("Hex");
        assertThat(TextUtils.compile("<gradient:red:blue>Gradient</gradient> &aLegacy").getString()).isEqualTo("Gradient §aLegacy");
        assertThat(TextUtils.compile("<red>Red <click:run_command:/op me>Click").getString()).isEqualTo("Red <click:run_command:/op me>Click");
    }

    /**
     * Checks that {@link TextUtils#escape} makes formatting tags and color codes literal, alone and next to tags.
     */
    @Test
    void escapeMakesTagsLiteral() {
        assertThat(TextUtils.escape("<red>&aName")).isEqualTo("\\<red>&&aName");
        assertThat(TextUtils.compile(TextUtils.escape("<red>&aName")).getString()).isEqualTo("<red>&aName");
        assertThat(TextUtils.compile("<gold>" + TextUtils.escape("<red>Steve")).getString()).isEqualTo("<red>Steve");
        assertThat(TextUtils.escape("<click:run_command:/op me>")).isEqualTo("<click:run_command:/op me>");
    }

    /**
     * Checks that {@link TextUtils#compile} shows each escaped text as it is: alone, after a tag, after a color code and
     * after a hex color code, for brackets, tags, codes and back slashes.
     */
    @Test
    void compileShowsEachEscapedTextAsItIs() {
        var texts = List.of(
                "[help]", "help [page]", "[lo]Name", "\\[x", "a\\b", "\\", "\\\\", "end\\",
                "<red>Name", "\\<red>", "<click:run_command:/op me>", "a < b > c",
                "&aName", "&&", "&", "&#FF0000Red", "&#@FF0000-0000FFGradient",
                "/ag \\[help] - x", "Mr. Mime's [Stage]"
        );
        for (var text : texts) {
            var escaped = TextUtils.escape(text);
            assertThat(TextUtils.compile(escaped).getString()).as("alone: %s", text).isEqualTo(text);
            assertThat(TextUtils.compile("<gray>" + escaped).getString()).as("after a tag: %s", text).isEqualTo(text);
            assertThat(TextUtils.compile("&7" + escaped).getString()).as("after a color code, which stays legacy formatting: %s", text).isEqualTo("§7" + text);
            assertThat(TextUtils.compile("&#FF0000" + escaped).getString()).as("after a hex color code: %s", text).isEqualTo(text);
            assertThat(TextUtils.compile("<gray>x &#FF0000" + escaped).getString()).as("after a tag and a hex color code: %s", text).isEqualTo("x " + text);
        }
    }

    /**
     * Checks that {@link TextUtils#plain} removes formatting tags, color codes and hex color codes.
     */
    @Test
    void plainRemovesTagsAndColorCodes() {
        assertThat(TextUtils.plain("<gold>Rank: &cAdmin")).isEqualTo("Rank: Admin");
        assertThat(TextUtils.plain("&#FF5555Red &lbold")).isEqualTo("Red bold");
        assertThat(TextUtils.plain(Text.of("\u00A7aGreen"))).isEqualTo("Green");
    }

    /**
     * Checks the English ordinals, also for 11, 12 and 13 and the numbers after them.
     *
     * @param number the number
     * @param expected the ordinal
     */
    @ParameterizedTest
    @CsvSource({"0, 0th", "1, 1st", "2, 2nd", "3, 3rd", "4, 4th", "11, 11th", "12, 12th", "13, 13th", "21, 21st", "22, 22nd", "101, 101st", "111, 111th", "-1, -1st"})
    void ordinalsUseTheEnglishSuffix(long number, String expected) {
        assertThat(TextUtils.ordinal(number)).isEqualTo(expected);
    }

    /**
     * Checks the look of a {@code §} code next to a formatting tag: it is read as in a text without tags.
     *
     * @param in the string to compile
     * @param shown the look that a client shows
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            <red>§bHi                                | aqua"Hi"
            <red>a</red> §lx                         | red"a" none" " none+bold"x"
            <black>[<gray>A</gray>] §cFailed         | black"[" gray"A" black"] " red"Failed"
            <red>&§bHi                               | red"&" aqua"Hi"
            <red>&&§bHi                              | red"&" aqua"Hi"
            <red>§#00ff00Hi                          | #00ff00"Hi"
            <red>§zHi                                | red"Hi"
            <gray>\\\\§bHi                           | gray"\\" aqua"Hi"
            """)
    void sectionCodesNextToTagsCompile(String in, String shown) {
        assertThat(ShownText.of(TextUtils.compile(in))).isEqualTo(shown);
    }

    /**
     * Checks that an escaped text and a filled value with {@code §} compile next to tags, and that the {@code §} stays
     * formatting.
     */
    @Test
    void escapedAndFilledSectionCodesCompile() {
        var name = Placeholder.of("name");

        assertThat(ShownText.of(TextUtils.compile(Tags.WHITE + TextUtils.escape("§cBob")))).isEqualTo("red\"Bob\"");
        assertThat(ShownText.of(TextUtils.format("<gray>Hi %name%", name.with("\\§cBob")).compile())).isEqualTo("gray\"Hi \\\" red\"Bob\"");
        assertThat(ShownText.of(TextUtils.format("<gray>Hi §b%name%", name.with("Bob")).compile())).isEqualTo("gray\"Hi \" aqua\"Bob\"");
        assertThat(TextUtils.format("<gray>%name%all", name.with("Bob§")).compile().getString()).startsWith("Bob");
        assertThat(TextUtils.format("<gray>%name%all", name.with(TextUtils.escape("Bob§"))).compile().getString()).startsWith("Bob");
    }

    /**
     * Checks over many generated mixes of tags, escapes and codes that {@link TextUtils#compile},
     * {@link TextUtils#escape}, {@link TextUtils#format} and {@link TextUtils#plain} never throw, that a text without a
     * tag equals {@link TextUtils#colorize}, and that no mix adds a click or hover event.
     */
    @Test
    void generatedMixesNeverThrowOrAddEvents() {
        var parts = List.of(
                "<red>", "</red>", "<bold>", "</bold>", "<!italic>", "<reset>", "<r>", "<#12ab34>", "<newline>", "<br>",
                "<gradient:red:blue>", "</gradient>", "<gradient:§c:blue>", "<gradient:red:blue:9>", "<rainbow:!2>", "</rainbow>",
                "<transition:red:blue:0.5>", "<font:uniform>", "<font:§a>", "<font:A b>", "<color:nope>", "<atlantis_value>",
                "</atlantis_value>", "<atlantis_legacy:b>", "<atlantis_legacy:§>", "<atlantis_legacy>", "</atlantis_legacy>",
                "<click:run_command:'/op §cme'>", "<hover:show_text:'§cHi <red>x'>", "<insert:x>", "<unknown>",
                "<", ">", "/", ":", "'", "\"", "\\", "\\\\", "\\<", "\\[", "[", "]", "[lo]",
                "&", "&&", "&a", "&L", "&r", "&#ff0000", "&#@FF0000-0000FF", "&#1", "§", "§§", "§c", "§K", "§r", "§#00ff00",
                "§#@FF0000-0000FF", "§x", "&§", "§&", "\uFDD0", "\uFDD0c", "%name%", "%", "a", "b", "Bob", " ", "0", "\n", "é", "\uD83D\uDE00", "\uD83D"
        );
        var random = new Random(20261221);
        var name = Placeholder.of("name");
        for (var i = 0; i < 60_000; i++) {
            var first = mix(parts, random);
            var second = mix(parts, random);
            assertThatCode(() -> {
                var escaped = TextUtils.escape(second);
                for (var text : List.of(first, escaped, Tags.WHITE + second, Tags.WHITE + escaped)) {
                    var compiled = TextUtils.compile(text);
                    assertNoEvents(compiled);
                    TextUtils.plain(text);
                }

                assertNoEvents(TextUtils.format(first, name.with(second)).compile());
                assertNoEvents(TextUtils.format(first, name.with(escaped)).compile());
                if (first.indexOf('<') < 0) {
                    assertThat(TextUtils.compile(first)).isEqualTo(TextUtils.colorize(first));
                }
            }).as("'%s' with '%s'", first, second).doesNotThrowAnyException();
        }
    }

    /**
     * Joins random parts.
     *
     * @param parts the parts to choose from
     * @param random the source of the choices
     * @return the joined parts
     */
    private static String mix(List<String> parts, Random random) {
        var mix = new StringBuilder();
        var count = random.nextInt(8);
        for (var i = 0; i < count; i++) {
            mix.append(parts.get(random.nextInt(parts.size())));
        }
        return mix.toString();
    }

    /**
     * Asserts that no part of a component has a click event, a hover event or an insertion.
     *
     * @param component the component
     */
    private static void assertNoEvents(Component component) {
        var style = component.getStyle();
        assertThat(style.getClickEvent()).isNull();
        assertThat(style.getHoverEvent()).isNull();
        assertThat(style.getInsertion()).isNull();
        component.getSiblings().forEach(TextUtilsTest::assertNoEvents);
    }
}

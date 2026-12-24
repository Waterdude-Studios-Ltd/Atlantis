package de.waterdu.atlantis.self;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.lang.AtlantisLangTesting;
import de.waterdu.atlantis.lang.LangFile;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.lang.Message;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionCheck;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionStatus;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ConfirmedButtons;
import de.waterdu.atlantis.ui.editor.EditorButtons;
import de.waterdu.atlantis.util.server.command.AddonCommand;
import de.waterdu.atlantis.util.text.ShownText;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the look of the texts that Atlantis builds itself: the color, the decorations and the text of each part, as a
 * client shows them. Each test stands for one kind of text. The texts moved from {@link ChatFormatting} and legacy
 * codes to tags and to the lang file of Atlantis, and these tests show that they look the same.
 */
class TextPinsTest {

    private static final String BRACKETS = "black\"[\" #3079ff\"A\" #2d83fa\"t\" #2a8df5\"l\" #2797f0\"a\" #23a0eb\"n\" #20aae6\"t\" #1db4e1\"i\" #1abedc\"s\" black\"]\"";
    private static final String PREFIX = BRACKETS + " gray\" \"";
    private static final String WARNING = BRACKETS + " red\" ";
    private static final Style LORE = Style.EMPTY.withColor(ChatFormatting.DARK_PURPLE).withItalic(true);

    /**
     * Starts each test with the mod loader of the test kit and the texts of Atlantis.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
        AtlantisLangTesting.load();
    }

    /**
     * Removes the texts of Atlantis and the mod loader of the test kit.
     */
    @AfterEach
    void reset() {
        LangRegistry.remove(Atlantis.ID);
        Mods.resetForTesting();
    }

    /**
     * Pins a reply of an admin command: the prefix, a red sentence and a white value.
     */
    @Test
    void anAdminReplyHasThePrefixAndAWhiteValue() {
        var reply = AtlantisCommand.prefixed(Tags.RED + "There is no runtime level " + Tags.WHITE + "minecraft:test" + Tags.RED + "!");

        assertThat(ShownText.of(reply)).isEqualTo(PREFIX + " red\"There is no runtime level \" white\"minecraft:test\" red\"!\"");
    }

    /**
     * Checks that a reply of an admin command takes the prefix from the lang file of Atlantis, and has no prefix while
     * the lang file is not loaded.
     */
    @Test
    void anAdminReplyTakesThePrefixFromTheLangFile() {
        LangRegistry.set(Atlantis.ID, LangFile.PREFIX, Message.of("<gold>[A] "));
        var changed = AtlantisCommand.prefixed(Tags.RED + "Fehler!");
        LangRegistry.remove(Atlantis.ID);

        assertThat(ShownText.of(changed)).isEqualTo("gold\"[A] \" red\"Fehler!\"");
        assertThat(ShownText.of(AtlantisCommand.prefixed(Tags.RED + "Fehler!"))).isEqualTo("red\"Fehler!\"");
    }

    /**
     * Pins a bold header of an admin command whose value after it is not bold.
     */
    @Test
    void aBoldHeaderEndsBeforeItsValue() {
        var header = AtlantisCommand.prefixed(Tags.AQUA + Tags.BOLD + "Runtime Level: " + Tags.close(Tags.BOLD) + Tags.WHITE + "minecraft:test");
        var levelInfo = AtlantisCommand.prefixed(Tags.AQUA + Tags.BOLD + "Level Info");

        assertThat(ShownText.of(header)).isEqualTo(PREFIX + " aqua+bold\"Runtime Level: \" white\"minecraft:test\"");
        assertThat(ShownText.of(levelInfo)).isEqualTo(PREFIX + " aqua+bold\"Level Info\"");
    }

    /**
     * Pins a line of a list that an admin command sends without the prefix.
     */
    @Test
    void aListLineHasNoPrefix() {
        var line = TextUtils.asComponent(Tags.GRAY + " - " + Tags.WHITE + "example 1.0.0" + Tags.GRAY + "  reloadable: " + Tags.GREEN + "yes");

        assertThat(ShownText.of(line)).isEqualTo("gray\" - \" white\"example 1.0.0\" gray\"  reloadable: \" green\"yes\"");
    }

    /**
     * Pins a value that an admin reply shows as it is, though it holds signs of tags and codes.
     */
    @Test
    void aValueShowsAsItIs() {
        var reply = AtlantisCommand.prefixed(Tags.RED + "Could not create " + Tags.WHITE + "atlantis:a" + Tags.RED + ": " + Tags.GRAY + TextUtils.escape("bad <red> & &c \\ path"));

        assertThat(ShownText.of(reply)).isEqualTo(PREFIX + " red\"Could not create \" white\"atlantis:a\" red\": \" gray\"bad <red> & &c \\ path\"");
    }

    /**
     * Pins the name of a mod in the mod list, its hover text and its click.
     */
    @Test
    void aModNameHasItsColorHoverAndClick() {
        var mod = new ModInfo("example", "Example Mod", "1.0.0", List.of("Water"), "https://example.com/issues", () -> null);
        var outdated = new VersionCheck(VersionStatus.OUTDATED, "1.1.0", "https://example.com", Map.of("1.1.0", "Fixes a bug\nmore"));
        var beta = new VersionCheck(VersionStatus.BETA, null);

        var name = AtlantisCommand.describe(mod, outdated);
        var betaName = AtlantisCommand.describe(mod, beta);

        assertThat(ShownText.of(name)).isEqualTo("red\"Example Mod\"");
        assertThat(name.getStyle().getClickEvent()).isEqualTo(new ClickEvent(ClickEvent.Action.OPEN_URL, "https://example.com"));
        assertThat(ShownText.of(TextPinsTest.hover(name))).isEqualTo("gray\"Name: \" white\"Example Mod\n\" gray\"ID: \" white\"example\n\n\" gray\"Version: \" red\"1.0.0\n\" gray\"Latest: \" white\"1.1.0\n\" gray\"Homepage: \" white\"https://example.com\n\n\" red+bold\"✗\" red\" Outdated\n\n\" gray\"Changes:\n\" white\"1.1.0\" gray\": Fixes a bug\n\n\" aqua\"Click to open homepage\"");
        assertThat(ShownText.of(betaName)).isEqualTo("green\"Example Mod\"");
        assertThat(betaName.getStyle().getClickEvent()).isEqualTo(new ClickEvent(ClickEvent.Action.OPEN_URL, "https://example.com/issues"));
        assertThat(ShownText.of(AtlantisCommand.listMods(Tags.GRAY + "Mods: ", Tags.GRAY, List.of(name, betaName)))).isEqualTo(BRACKETS + " gray\" Mods: \" red\"Example Mod\" gray\", \" green\"Example Mod\"");
        assertThat(ShownText.of(AtlantisCommand.listMods(Tags.DARK_RED + "Out of date mods: ", Tags.DARK_RED, List.of(name)))).isEqualTo(PREFIX + " dark_red\"Out of date mods: \" red\"Example Mod\"");
        assertThat(ShownText.of(TextPinsTest.hover(betaName))).isEqualTo("gray\"Name: \" white\"Example Mod\n\" gray\"ID: \" white\"example\n\n\" gray\"Version: \" green\"1.0.0\n\" gray\"Latest: \" white\"1.0.0\n\n\" light_purple+bold\"β\" light_purple\" Up to date (beta)\n\n\" aqua\"Click to open issue tracker\"");
    }

    /**
     * Checks that the mod list has each mod while the version checks run, and says so until the last one is done.
     */
    @Test
    void theModListIsThereWhileTheChecksRun() {
        var check = new AtomicReference<>(VersionCheck.PENDING);
        var mods = List.of(
                new ModInfo("first", "First", "1.0.0", List.of(), null, () -> VersionCheck.NO_URL),
                new ModInfo("second", "Second", "1.0.0", List.of(), null, check::get)
        );

        assertThat(ShownText.of(AtlantisCommand.modList(mods))).isEqualTo(BRACKETS + " gray\" Mods (checking for updates): \" yellow\"First\" gray\", \" yellow\"Second\"");

        check.set(new VersionCheck(VersionStatus.UP_TO_DATE, null));
        assertThat(ShownText.of(AtlantisCommand.modList(mods))).isEqualTo(BRACKETS + " gray\" Mods: \" yellow\"First\" gray\", \" green\"Second\"");
    }

    /**
     * Pins the reply of {@code /atlantis} and the message when Water joins, with and without mods by Water.
     */
    @Test
    void theBrandingMessagesHaveTheirGradients() {
        var names = List.of("Pixelmon", "AquaGyms");
        var pixelmon = "aqua\"P\" #49f3f3\"i\" #3de7e7\"x\" #31dbdb\"e\" #24cece\"l\" #18c2c2\"m\" #0cb6b6\"o\" dark_aqua\"n\"";
        var mods = pixelmon + " #73dcff\" and \" aqua\"A\" #49f3f3\"q\" #3de7e7\"u\" #31dbdb\"a\" #24cece\"G\" #18c2c2\"y\" #0cb6b6\"m\" dark_aqua\"s\"";
        var about = AtlantisCommand.aboutMessage(names);

        assertThat(ShownText.of(about)).isEqualTo(PREFIX + " #73dcff\"By Water, powered by Atlantis: \" " + mods + " #73dcff\". \" #73dcff+bold\"Click for more information!\"");
        assertThat(about.getStyle().getClickEvent()).isEqualTo(new ClickEvent(ClickEvent.Action.OPEN_URL, "https://www.discord.gg/Ff3bEwb"));
        assertThat(ShownText.of(TextPinsTest.hover(about))).isEqualTo("#73dcff\"Click to visit Atlantis Development!\"");
        assertThat(ShownText.of(AtlantisCommand.aboutMessage(List.of()))).isEqualTo(PREFIX + " #73dcff\"Powered by Atlantis. \" #73dcff+bold\"Click for more information!\"");
        assertThat(ShownText.of(AtlantisCommand.waterJoinedMessage(names))).isEqualTo(PREFIX + " #73dcff\"Water, the developer of \" " + mods + " #73dcff\", has joined!\"");
        assertThat(ShownText.of(AtlantisCommand.waterJoinedMessage(List.of("Pixelmon")))).isEqualTo(PREFIX + " #73dcff\"Water, the developer of \" " + pixelmon + " #73dcff\", has joined!\"");
        assertThat(ShownText.of(AtlantisCommand.waterJoinedMessage(List.of()))).isEqualTo(PREFIX + " #73dcff\"Water has joined!\"");
    }

    /**
     * Checks that the messages about Water take their texts from the lang file of Atlantis.
     */
    @Test
    void theBrandingMessagesTakeTheirTextsFromTheLangFile() {
        LangRegistry.set(Atlantis.ID, "credits.water_joined_with_mods", Message.of("<aqua>Water ist da: %mods%"));
        LangRegistry.set(Atlantis.ID, "credits.powered_by", Message.of("<aqua>Mit Atlantis."));
        LangRegistry.set(Atlantis.ID, "format.mod_name", Message.of("<green>%mod%"));
        LangRegistry.set(Atlantis.ID, "format.list_last_separator", Message.of(" und "));

        assertThat(TextUtils.plain(AtlantisCommand.waterJoinedMessage(List.of("Pixelmon", "AquaGyms")))).isEqualTo("[Atlantis] Water ist da: Pixelmon und AquaGyms");
        assertThat(ShownText.of(AtlantisCommand.aboutMessage(List.of()))).isEqualTo(PREFIX + " aqua\"Mit Atlantis.\"");
    }

    /**
     * Pins the texts that players see in chat: the error after a failed page task and the wait before a level. Both
     * have the warning prefix.
     */
    @Test
    void theChatTextsOfPlayersKeepTheirColors() {
        assertThat(ShownText.of(TextUtils.asComponent(Strings.General.Error.warning()))).isEqualTo(WARNING + "An error occurred in Atlantis!\"");
        assertThat(ShownText.of(TextUtils.asComponent(Strings.Level.WaitToEnter.warning()))).isEqualTo(WARNING + "Please wait a moment before you enter this level!\"");
    }

    /**
     * Pins the clickable chips of the page logging.
     */
    @Test
    void theChipsOfThePageLoggingKeepTheirColors() {
        var copy = Text.of(Tags.BLACK + "[" + Tags.YELLOW + "Copy" + Tags.BLACK + "]");
        var opened = Component.empty().append(TextUtils.asComponent(" " + Tags.GRAY + "Just opened: " + Tags.WHITE + TextUtils.escape("a.b.Page")));

        assertThat(ShownText.of(copy.compile())).isEqualTo("black\"[\" yellow\"Copy\" black\"]\"");
        assertThat(ShownText.of(Text.of(Tags.GOLD + "Click to open decoration editor").compile())).isEqualTo("gold\"Click to open decoration editor\"");
        assertThat(ShownText.of(opened)).isEqualTo("none\" \" gray\"Just opened: \" white\"a.b.Page\"");
    }

    /**
     * Pins the names and the lore of buttons that Atlantis makes: the decoration palette, the test page, the default
     * navigation and the confirmed buttons.
     */
    @Test
    void theButtonsKeepTheirNamesAndLore() {
        var player = AddonTesting.player();
        var brush = Button.builder().item(Items.STONE)
                .name(Text.of(Tags.WHITE + TextUtils.escape("Stone")))
                .lore(List.of(Text.of(Tags.GRAY + "Left click to select brush"), Text.of(Tags.RED + "Right click to unpin brush")))
                .build();
        var epic = Button.builder().item(Items.ENCHANTED_GOLDEN_APPLE).name(Text.of(Tags.WHITE + "Apple")).build();
        var group = Button.builder().item(Items.STONE).name(Tags.WHITE + "Group 1, page 1").build();
        var sprite = Button.builder().item(Items.STONE).name(Tags.YELLOW + "Sprite Test").build();
        var confirmed = ConfirmedButtons.confirmed(Button.builder().item(Items.BARRIER).name("Delete"), click -> {}).build();
        var shift = ConfirmedButtons.shiftConfirmed(Button.builder().item(Items.BARRIER).name("Delete"), click -> {}).build();

        assertThat(TextPinsTest.name(brush.display(player))).isEqualTo("white\"Stone\"");
        assertThat(TextPinsTest.name(epic.display(player))).isEqualTo("white\"Apple\"");
        assertThat(TextPinsTest.name(Button.builder().item(Items.ENCHANTED_GOLDEN_APPLE).name("Apple").build().display(player))).isEqualTo("light_purple\"Apple\"");
        assertThat(TextPinsTest.lore(brush.display(player))).containsExactly("gray\"Left click to select brush\"", "red\"Right click to unpin brush\"");
        assertThat(TextPinsTest.name(group.display(player))).isEqualTo("white\"Group 1, page 1\"");
        assertThat(TextPinsTest.name(sprite.display(player))).isEqualTo("yellow\"Sprite Test\"");
        assertThat(TextPinsTest.lore(confirmed.display(player))).containsExactly("dark_gray\"Click twice to confirm\"");
        assertThat(ShownText.of(TextUtils.asComponent(Strings.Button.ClickAgainToConfirm.format()))).isEqualTo("red\"Click again to confirm\"");
        assertThat(TextPinsTest.lore(shift.display(player))).containsExactly("dark_gray\"Shift click to confirm\"");
        assertThat(TextPinsTest.name(EditorButtons.previousPage(0).build().display(player))).isEqualTo("blue\"Previous Page\"");
        assertThat(TextPinsTest.name(EditorButtons.nextPage(0).build().display(player))).isEqualTo("blue\"Next Page\"");
        assertThat(TextPinsTest.name(EditorButtons.back(null, 0).display(player))).isEqualTo("blue\"Go Back\"");
    }

    /**
     * Pins the default replies of an {@link AddonCommand} and of a chat prompt. The errors have the warning prefix, and
     * the question of the prompt has the prefix.
     */
    @Test
    void theDefaultRepliesKeepTheirColors() {
        var command = new PinnedCommand();

        assertThat(ShownText.of(TextUtils.asComponent(command.notPlayerMessage()))).isEqualTo(WARNING + "Only players can use this command!\"");
        assertThat(ShownText.of(TextUtils.asComponent(command.failedMessage()))).isEqualTo(WARNING + "The command failed. See the log!\"");
        assertThat(ShownText.of(TextUtils.asComponent(command.helpHeader("example")))).isEqualTo("gray\"Commands of \" white\"/example\" gray\":\"");
        assertThat(ShownText.of(TextUtils.asComponent(command.helpLine("example", "reload", null)))).isEqualTo("white\"/example reload\"");
        assertThat(ShownText.of(TextUtils.asComponent(command.helpLine("example", "reload", "Read the files again")))).isEqualTo("white\"/example reload \" gray\"- Read the files again\"");
        assertThat(command.aboutMessages()).extracting(message -> ShownText.of(TextUtils.asComponent(message))).containsExactly("white\"atlantis_pins \" gray\"version \" white\"unknown\" gray\".\"");
        assertThat(ShownText.of(TextUtils.asComponent(ChatPrompt.builder().build().message()))).isEqualTo(BRACKETS + " gray\" Type your answer in chat, or \" white\"cancel\" gray\":\"");
    }

    /**
     * Checks that the default texts of buttons and command replies come from the lang file of Atlantis, so that a
     * changed text changes them.
     */
    @Test
    void theDefaultTextsComeFromTheLangFile() {
        LangRegistry.set(Atlantis.ID, "button.click_twice_to_confirm", Message.of("<gray>Zweimal klicken"));
        LangRegistry.set(Atlantis.ID, "button.shift_click_to_confirm", Message.of("<gray>Mit Umschalt klicken"));
        LangRegistry.set(Atlantis.ID, "button.previous_page", Message.of("<blue>Zurück"));
        LangRegistry.set(Atlantis.ID, "button.next_page", Message.of("<blue>Weiter"));
        LangRegistry.set(Atlantis.ID, "button.go_back", Message.of("<blue>Zurückgehen"));
        LangRegistry.set(Atlantis.ID, "command.not_a_player", Message.of("Nur Spieler!"));
        LangRegistry.set(Atlantis.ID, "command.failed", Message.of("Fehler!"));
        LangRegistry.set(Atlantis.ID, "command.help_header", Message.of("<gray>Befehle von %command%:"));
        LangRegistry.set(Atlantis.ID, "command.help_line_with_description", Message.of("%command% %usage%: %description%"));
        LangRegistry.set(Atlantis.ID, "command.about_version", Message.of("%mod% %version%"));
        LangRegistry.set(Atlantis.ID, "format.unknown_version", Message.of("?"));

        var player = AddonTesting.player();
        var command = new PinnedCommand();
        var confirmed = ConfirmedButtons.confirmed(Button.builder().item(Items.BARRIER).name("Delete"), click -> {}).build();
        var shift = ConfirmedButtons.shiftConfirmed(Button.builder().item(Items.BARRIER).name("Delete"), click -> {}).build();
        var own = ConfirmedButtons.confirmed(Button.builder().item(Items.BARRIER).name("Delete"), "<gray>Own", "Again", click -> {}).build();

        assertThat(TextPinsTest.lore(confirmed.display(player))).containsExactly("gray\"Zweimal klicken\"");
        assertThat(TextPinsTest.lore(shift.display(player))).containsExactly("gray\"Mit Umschalt klicken\"");
        assertThat(TextPinsTest.lore(own.display(player))).containsExactly("gray\"Own\"");
        assertThat(EditorButtons.previousPage(0).build().name().get()).isEqualTo("<blue>Zurück");
        assertThat(EditorButtons.nextPage(0).build().name().get()).isEqualTo("<blue>Weiter");
        assertThat(EditorButtons.back(null, 0).name().get()).isEqualTo("<blue>Zurückgehen");
        assertThat(TextUtils.plain(command.notPlayerMessage())).isEqualTo("[Atlantis] Nur Spieler!");
        assertThat(TextUtils.plain(command.failedMessage())).isEqualTo("[Atlantis] Fehler!");
        assertThat(TextUtils.plain(command.helpHeader("example"))).isEqualTo("Befehle von /example:");
        assertThat(TextUtils.plain(command.helpLine("example", "reload", "Read again"))).isEqualTo("/example reload: Read again");
        assertThat(command.aboutMessages()).extracting(TextUtils::plain).containsExactly("atlantis_pins ?");
    }

    /**
     * Pins the disconnect message when a runtime level is removed.
     */
    @Test
    void theKickOfARemovedLevelIsPlain() {
        var kick = TextUtils.asComponent(Strings.Level.Removed.format());

        assertThat(ShownText.of(kick)).isEqualTo("none\"The level you were in was removed. Join again to continue at the spawn.\"");
    }

    /**
     * @param component a component with a hover text
     * @return the hover text
     */
    private static Component hover(Component component) {
        return Objects.requireNonNull(Objects.requireNonNull(component.getStyle().getHoverEvent()).getValue(HoverEvent.Action.SHOW_TEXT));
    }

    /**
     * @param stack a stack of a button
     * @return the name as a client shows it, on top of the color of the rarity of the item
     */
    private static String name(net.minecraft.world.item.ItemStack stack) {
        return ShownText.of(stack.getHoverName(), Style.EMPTY.withColor(stack.getRarity().color()));
    }

    /**
     * @param stack a stack of a button
     * @return each lore line as a client shows it
     */
    private static List<String> lore(net.minecraft.world.item.ItemStack stack) {
        var lines = new ArrayList<String>();
        for (var line : Objects.requireNonNull(stack.get(DataComponents.LORE)).lines()) {
            lines.add(ShownText.of(line, LORE));
        }

        return lines;
    }

    /**
     * Is a command that shows the default replies of {@link AddonCommand}.
     */
    private static final class PinnedCommand extends AddonCommand {

        /**
         * @return the name
         */
        @Override
        public String name() {
            return "pinned";
        }

        /**
         * Adds nothing.
         *
         * @param root the root node
         */
        @Override
        protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
        }

        /**
         * @return the ID of a mod that is not loaded
         */
        @Override
        protected String modId() {
            return "atlantis_pins";
        }

        /**
         * @return the default message, for this test
         */
        @Override
        protected Object notPlayerMessage() {
            return super.notPlayerMessage();
        }

        /**
         * @return the default message, for this test
         */
        @Override
        protected Object failedMessage() {
            return super.failedMessage();
        }

        /**
         * @param label the name of the command
         * @return the default message, for this test
         */
        @Override
        protected Object helpHeader(String label) {
            return super.helpHeader(label);
        }

        /**
         * @param label the name of the command
         * @param usage the sub-command
         * @param description the description, or {@code null}
         * @return the default message, for this test
         */
        @Override
        protected Object helpLine(String label, String usage, @Nullable Object description) {
            return super.helpLine(label, usage, description);
        }

        /**
         * @return the default messages, for this test
         */
        @Override
        protected List<Object> aboutMessages() {
            return super.aboutMessages();
        }
    }
}

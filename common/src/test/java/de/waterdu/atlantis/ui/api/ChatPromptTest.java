package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.lang.AtlantisLangTesting;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the answers, the validation, the end reasons and the sequences of {@link ChatPrompt}.
 */
class ChatPromptTest {

    private static final String PREFIX = "<black>[<gradient:#3079ff:#1abedc>Atlantis</gradient>]<gray> ";
    private static final String WARNING = "<black>[<gradient:#3079ff:#1abedc>Atlantis</gradient>]<red> ";
    private static final ChatPrompt NUMBER = ChatPrompt.builder()
            .message("ask")
            .validator(text -> text.chars().allMatch(Character::isDigit) ? null : "not a number")
            .timeout(Duration.ofSeconds(10))
            .build();

    private final UUID player = UUID.randomUUID();
    private final List<Object> messages = new ArrayList<>();
    private final List<String> answers = new ArrayList<>();
    private final List<ChatPrompt.EndReason> ends = new ArrayList<>();

    /**
     * Removes the prompts that a test left.
     */
    @AfterEach
    void clear() {
        ChatPrompt.clearForTesting();
    }

    /**
     * Checks that a valid answer goes to the callback, ends the prompt and is taken from chat.
     */
    @Test
    void aValidAnswerEndsThePrompt() {
        this.ask(NUMBER);

        assertThat(ChatPrompt.answer(this.player, " 42 ")).isTrue();

        assertThat(this.answers).containsExactly("42");
        assertThat(ChatPrompt.isWaiting(this.player)).isFalse();
        assertThat(ChatPrompt.answer(this.player, "7")).as("the next line is normal chat").isFalse();
        assertThat(this.messages).containsExactly("ask");
    }

    /**
     * Checks that an answer that is not valid sends the error, asks again and keeps the prompt.
     */
    @Test
    void anAnswerThatIsNotValidAsksAgain() {
        this.ask(NUMBER);

        assertThat(ChatPrompt.answer(this.player, "abc")).isTrue();
        assertThat(ChatPrompt.answer(this.player, "")).isTrue();

        assertThat(this.messages).extracting(String::valueOf).containsExactly("ask", "not a number", "ask", WARNING + "The answer cannot be empty!", "ask");
        assertThat(this.answers).isEmpty();
        assertThat(ChatPrompt.isWaiting(this.player)).isTrue();
    }

    /**
     * Checks that the cancel word ends the prompt with {@link ChatPrompt.EndReason#CANCELLED}.
     */
    @Test
    void theCancelWordCancels() {
        this.ask(NUMBER);

        assertThat(ChatPrompt.answer(this.player, "CANCEL")).isTrue();

        assertThat(this.ends).containsExactly(ChatPrompt.EndReason.CANCELLED);
        assertThat(this.messages).extracting(String::valueOf).containsExactly("ask", PREFIX + "Cancelled.");
        assertThat(this.answers).isEmpty();
    }

    /**
     * Checks that a message that the addon does not set comes from the lang file of Atlantis when it is sent, with the
     * cancel word of the prompt, and that a message of the addon wins, also {@code null} for no message.
     */
    @Test
    void theDefaultMessagesComeFromTheLangFileOfAtlantis() {
        AtlantisLangTesting.load();
        LangRegistry.set(Atlantis.ID, "prompt.ask", Message.of("Antworte, oder %cancel_word%:"));
        LangRegistry.set(Atlantis.ID, "prompt.cancelled", Message.of("Abgebrochen."));

        try {
            var prompt = ChatPrompt.builder().cancelWord("stopp").build();
            var silent = ChatPrompt.builder().message("ask").cancelledMessage(null).build();
            this.ask(prompt);
            ChatPrompt.answer(this.player, "stopp");
            this.ask(silent);
            ChatPrompt.answer(this.player, "cancel");

            assertThat(this.messages).extracting(TextUtils::plain).containsExactly("[Atlantis] Antworte, oder stopp:", "[Atlantis] Abgebrochen.", "ask");
            assertThat(this.ends).containsExactly(ChatPrompt.EndReason.CANCELLED, ChatPrompt.EndReason.CANCELLED);
        } finally {
            LangRegistry.remove(Atlantis.ID);
        }
    }

    /**
     * Checks that a new prompt ends the old one with {@link ChatPrompt.EndReason#REPLACED}, and that only the new one
     * gets the answer.
     */
    @Test
    void aNewPromptReplacesTheOld() {
        this.ask(NUMBER);
        var second = new ArrayList<String>();
        NUMBER.ask(this.player, this.messages::add, null, second::add, reason -> {});

        ChatPrompt.answer(this.player, "5");

        assertThat(this.ends).containsExactly(ChatPrompt.EndReason.REPLACED);
        assertThat(this.answers).isEmpty();
        assertThat(second).containsExactly("5");
    }

    /**
     * Checks that a prompt ends with {@link ChatPrompt.EndReason#TIMED_OUT} after its time, and not before.
     */
    @Test
    void aPromptTimesOut() {
        var before = System.nanoTime();
        this.ask(NUMBER);

        ChatPrompt.expire(before + Duration.ofSeconds(9).toNanos());
        assertThat(this.ends).isEmpty();

        ChatPrompt.expire(System.nanoTime() + Duration.ofSeconds(11).toNanos());
        assertThat(this.ends).containsExactly(ChatPrompt.EndReason.TIMED_OUT);
        assertThat(this.messages).extracting(String::valueOf).containsExactly("ask", WARNING + "The time to answer ran out!");
    }

    /**
     * Checks that a logout and a page end the prompt with their reasons, without a message.
     */
    @Test
    void aLogoutOrAPageEndsThePrompt() {
        this.ask(NUMBER);
        ChatPrompt.endWith(this.player, ChatPrompt.EndReason.LOGGED_OUT);
        this.ask(NUMBER);
        ChatPrompt.endWith(this.player, ChatPrompt.EndReason.PAGE_OPENED);

        assertThat(this.ends).containsExactly(ChatPrompt.EndReason.LOGGED_OUT, ChatPrompt.EndReason.PAGE_OPENED);
        assertThat(this.messages).containsExactly("ask", "ask");
    }

    /**
     * Checks that a sequence asks each prompt in order and gives all answers.
     */
    @Test
    void aSequenceAsksEachPrompt() {
        var name = ChatPrompt.builder().message("name").build();
        var all = new ArrayList<List<String>>();
        ChatPrompt.askFrom(this.player, this.messages::add, null, List.of(name, NUMBER), new ArrayList<>(), all::add, this.ends::add);

        ChatPrompt.answer(this.player, "Brock");
        ChatPrompt.answer(this.player, "x");
        ChatPrompt.answer(this.player, "3");

        assertThat(all).containsExactly(List.of("Brock", "3"));
        assertThat(this.messages).containsExactly("name", "ask", "not a number", "ask");
        assertThat(ChatPrompt.isWaiting(this.player)).isFalse();
    }

    /**
     * Checks that a prompt that keeps white space gives the text between double quotes with its spaces, keeps an
     * answer without quotes as it is, and still cancels and refuses an empty answer.
     */
    @Test
    void aPromptKeepsWhiteSpaceWhenAsked() {
        var kept = ChatPrompt.builder().message("ask").keepWhiteSpace().build();

        this.ask(kept);
        ChatPrompt.answer(this.player, "\"Hello \"");
        this.ask(kept);
        ChatPrompt.answer(this.player, " both ends ");
        this.ask(kept);
        ChatPrompt.answer(this.player, "\" \"");
        this.ask(kept);
        ChatPrompt.answer(this.player, "\"\"");
        ChatPrompt.answer(this.player, "  ");
        ChatPrompt.answer(this.player, " cancel ");

        assertThat(this.answers).containsExactly("Hello ", " both ends ", " ");
        assertThat(this.ends).containsExactly(ChatPrompt.EndReason.CANCELLED);
        assertThat(this.messages).extracting(String::valueOf).filteredOn((WARNING + "The answer cannot be empty!")::equals).hasSize(2);
        assertThat(ChatPrompt.answerOf("\"Hello \"", false)).as("the default strips and keeps the quotes").isEqualTo("\"Hello \"");
        assertThat(ChatPrompt.answerOf(" a ", false)).isEqualTo("a");
    }

    /**
     * Checks that a builder from a prompt keeps its settings, and that an added validator runs after the first.
     */
    @Test
    void aCopiedPromptAddsAValidator() {
        var shortNumber = NUMBER.toBuilder().andValidator(text -> text.length() > 2 ? "too long" : null).build();
        this.ask(shortNumber);

        ChatPrompt.answer(this.player, "abc");
        ChatPrompt.answer(this.player, "123");
        ChatPrompt.answer(this.player, "12");

        assertThat(this.messages).containsExactly("ask", "not a number", "ask", "too long", "ask");
        assertThat(this.answers).containsExactly("12");
    }

    /**
     * Checks that a reload of an addon ends only its prompts that end on a reload, and that
     * {@link ChatPrompt#cancelOwnedBy} ends every prompt of the addon, each with {@link ChatPrompt.EndReason#RELOADED}
     * and the reloaded message.
     */
    @Test
    void aReloadEndsThePromptsOfTheAddon() {
        var editor = ChatPrompt.builder().message("editor").endsOnReload().build();
        var plain = ChatPrompt.builder().message("plain").reloadedMessage("gone").build();
        var other = UUID.randomUUID();
        var third = UUID.randomUUID();
        editor.ask(this.player, this.messages::add, "example", this.answers::add, this.ends::add);
        plain.ask(other, this.messages::add, "example", this.answers::add, this.ends::add);
        editor.ask(third, this.messages::add, "another", this.answers::add, this.ends::add);

        assertThat(ChatPrompt.onRead("example", PlayerData.class)).as("a read of player data").isZero();
        assertThat(ChatPrompt.onRead("example", String.class)).isEqualTo(1);
        assertThat(ChatPrompt.isWaiting(this.player)).isFalse();
        assertThat(ChatPrompt.isWaiting(other)).as("a prompt that does not end on a reload").isTrue();
        assertThat(ChatPrompt.cancelOwnedBy("example")).isEqualTo(1);
        assertThat(ChatPrompt.isWaiting(other)).isFalse();
        assertThat(ChatPrompt.isWaiting(third)).as("a prompt of another addon").isTrue();
        assertThat(this.ends).containsExactly(ChatPrompt.EndReason.RELOADED, ChatPrompt.EndReason.RELOADED);
        assertThat(this.messages).extracting(String::valueOf).containsExactly("editor", "plain", "editor", PREFIX + "The configs were read again, so the prompt ended.", "gone");

        editor.toBuilder().message("copy").build().ask(this.player, this.messages::add, "example", this.answers::add, this.ends::add);
        assertThat(ChatPrompt.endOwnedBy("example", true)).as("a copy ends on a reload too").isEqualTo(1);
    }

    /**
     * Checks that a test can read the settings of a prompt, and the answer that it gives for a typed text, without a
     * player.
     */
    @Test
    void aTestReadsThePromptAndItsAnswers() {
        var plain = ChatPrompt.builder().message("ask").build();
        var kept = ChatPrompt.builder()
                .message(Tags.GRAY + "Put it in double quotes")
                .cancelWord("stop")
                .timeout(null)
                .keepWhiteSpace()
                .endsOnReload()
                .validator(text -> text.length() > 8 ? "too long" : null)
                .build();

        assertThat(plain.message()).isEqualTo("ask");
        assertThat(plain.keepsWhiteSpace()).isFalse();
        assertThat(plain.cancelWord()).isEqualTo("cancel");
        assertThat(plain.timeout()).isEqualTo(Duration.ofMinutes(5));
        assertThat(plain.endsOnReload()).isFalse();
        assertThat(kept.message()).isEqualTo("<gray>Put it in double quotes");
        assertThat(kept.keepsWhiteSpace()).isTrue();
        assertThat(kept.cancelWord()).isEqualTo("stop");
        assertThat(kept.timeout()).isNull();
        assertThat(kept.endsOnReload()).isTrue();

        assertThat(plain.answerTo("  Hello  ")).isEqualTo("Hello");
        assertThat(plain.answerTo("CANCEL")).isNull();
        assertThat(plain.answerTo("   ")).isNull();
        assertThat(kept.answerTo("\"Hi \"")).isEqualTo("Hi ");
        assertThat(kept.answerTo("\"\"")).as("quoted empty text is an empty answer").isNull();
        assertThat(kept.answerTo("Stop")).isNull();
        assertThat(kept.answerTo("cancel")).isEqualTo("cancel");
        assertThat(kept.answerTo("far too long")).as("refused by the validator").isNull();
    }

    /**
     * Asks the prompt with the lists of this test.
     *
     * @param prompt the prompt
     */
    private void ask(ChatPrompt prompt) {
        prompt.ask(this.player, this.messages::add, null, this.answers::add, this.ends::add);
    }
}

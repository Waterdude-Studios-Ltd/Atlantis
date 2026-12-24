package de.waterdu.atlantis.network.internal.decode;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.ChatFormatting;
import net.minecraft.core.RegistryAccess;
import net.minecraft.locale.Language;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Tests the size of serverbound texts in {@link UntrustedContent} with a language whose translations are texts, as
 * NeoForge keeps them for a lang file entry that is an array.
 */
@MinecraftBootstrapped
class UntrustedContentTest {

    private static final String PERCENT_AFTER = "atlantis.test.percent_after";

    private static final String PERCENT_BEFORE = "atlantis.test.percent_before";

    private static final String OTHER = "atlantis.test.other";

    private static final long BUDGET = 10_000L;

    private static final int BOMB_DEPTH = UntrustedContent.MAX_TRANSLATION_DEPTH - 1;

    private static final Map<String, String> STRINGS = Map.of(
        PERCENT_AFTER, "Speed +%1$s%",
        PERCENT_BEFORE, "100%%1$s",
        OTHER, "Other"
    );

    private static final Map<String, Component> COMPONENTS = Map.of(
        PERCENT_AFTER, Component.literal("Speed +").append(inserting(0)).append("%"),
        PERCENT_BEFORE, Component.literal("100%").append(inserting(0)),
        OTHER, MutableComponent.create(new OtherContents())
    );

    private static final UntrustedContent.Translations HOOKS = new UntrustedContent.Translations(COMPONENTS::get,
        contents -> contents instanceof InsertingContents inserting ? inserting.index() : -1);

    private @Nullable Language previous;

    /**
     * Injects a language that has the string forms of the test translations, as NeoForge makes them from a text: each
     * insertion of an argument becomes {@code %N$s}.
     */
    @BeforeEach
    void injectLanguage() {
        var base = Language.getInstance();
        this.previous = base;
        Language.inject(new Language() {

            /**
             * Gives the string form of a test translation, or the translation of the base language.
             *
             * @param key the translation key
             * @param defaultValue the value if there is no translation
             * @return the translation
             */
            @Override
            public String getOrDefault(String key, String defaultValue) {
                return STRINGS.getOrDefault(key, base.getOrDefault(key, defaultValue));
            }

            /**
             * Checks if a key has a translation.
             *
             * @param id the translation key
             * @return {@code true} if the key is a test translation or the base language has it
             */
            @Override
            public boolean has(String id) {
                return STRINGS.containsKey(id) || base.has(id);
            }

            /**
             * @return {@code false}
             */
            @Override
            public boolean isDefaultRightToLeft() {
                return false;
            }

            /**
             * Gives the visual order of the base language.
             *
             * @param text the text
             * @return the visual order
             */
            @Override
            public FormattedCharSequence getVisualOrder(FormattedText text) {
                return base.getVisualOrder(text);
            }
        });
    }

    /**
     * Puts the language of the test environment back.
     */
    @AfterEach
    void restoreLanguage() {
        if (this.previous != null) {
            Language.inject(this.previous);
        }
    }

    /**
     * Checks that a bomb is refused as the argument of a translation text whose string form has a literal
     * {@code %} after the argument, which makes the string form a format that vanilla refuses.
     */
    @Test
    void bombInATranslationTextWithAPercentAfterTheArgumentIsRefused() {
        assertRefused(Component.translatable(PERCENT_AFTER, bomb(BOMB_DEPTH)), HOOKS);
    }

    /**
     * Checks that a bomb is refused as the argument of a translation text whose string form has a literal
     * {@code %} before the argument, which makes the string form give {@code %} and no argument.
     */
    @Test
    void bombInATranslationTextWithAPercentBeforeTheArgumentIsRefused() {
        assertRefused(Component.translatable(PERCENT_BEFORE, bomb(BOMB_DEPTH)), HOOKS);
    }

    /**
     * Checks that a bomb is refused as the argument of a string translation that vanilla refuses as a format, also
     * when no hook gives the translation as a text: each argument counts once for each {@code %} of the string.
     */
    @Test
    void bombInARefusedFormatIsRefusedWithoutHooks() {
        assertRefused(Component.translatable(PERCENT_AFTER, bomb(BOMB_DEPTH)), UntrustedContent.Translations.NONE);
    }

    /**
     * Checks that a translation text that holds contents which the hooks cannot read is refused, because they can
     * show the arguments in a way that has no bound.
     */
    @Test
    void translationTextWithUnknownContentsIsRefused() {
        assertRefused(Component.translatable(OTHER, "x"), HOOKS);
    }

    /**
     * Checks that a small translation text passes, and that its size counts the visit of each part of the
     * translation text and of the argument that it inserts: one for the translatable text, one for the translation
     * text, five for {@code 100%}, one for the inserting part, and four for the styled argument {@code ab}.
     */
    @Test
    void translationTextCountsItsPartsAndArguments() {
        var content = new UntrustedContent(BUDGET, DecodeWork.unlimited(0), HOOKS);
        var decoded = content.readText(encode(Component.translatable(PERCENT_BEFORE, Component.literal("ab").withStyle(ChatFormatting.RED))));

        assertThat(content.size(decoded)).isEqualTo(12L);
    }

    /**
     * Checks that a keybind counts the visit of the text of its name: one for the keybind text, one for the literal
     * text of the name, and nine for {@code key.jump}.
     */
    @Test
    void keybindCountsTheTextOfItsName() {
        var content = new UntrustedContent(BUDGET, DecodeWork.unlimited(0), HOOKS);
        var decoded = content.readText(encode(Component.keybind("key.jump")));

        assertThat(content.size(decoded)).isEqualTo(11L);
    }

    /**
     * Encodes a text and reads it with the text rule and the hooks, and checks that the read fails at once because
     * the text expands past the budget.
     *
     * @param text the text to read
     * @param hooks the translation hooks
     */
    private static void assertRefused(Component text, UntrustedContent.Translations hooks) {
        var buffer = encode(text);

        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThatThrownBy(() -> new UntrustedContent(BUDGET, DecodeWork.unlimited(0), hooks).readText(buffer))
            .isInstanceOf(DecoderException.class)
            .hasMessageContaining("expand")
        );
    }

    /**
     * @param text the text to encode
     * @return a buffer that holds the text as {@link ComponentSerialization#STREAM_CODEC} writes it
     */
    private static RegistryFriendlyByteBuf encode(Component text) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        ComponentSerialization.STREAM_CODEC.encode(buffer, text);
        return buffer;
    }

    /**
     * Makes nested translatable texts whose fallback uses the argument twice, so that the text expands to
     * 2<sup>depth</sup> visits of an empty literal text.
     *
     * @param depth the number of nested translatable texts
     * @return the outermost text
     */
    private static Component bomb(int depth) {
        Component bomb = Component.literal("");
        for (var i = 0; i < depth; i++) {
            bomb = Component.translatableWithFallback("atlantis.test.bomb", "%1$s%1$s", bomb);
        }

        return bomb;
    }

    /**
     * @param index the index of the argument
     * @return a text whose contents insert the argument
     */
    private static MutableComponent inserting(int index) {
        return MutableComponent.create(new InsertingContents(index));
    }

    /**
     * Contents that insert an argument of the translatable text that is visited, as NeoForge's
     * {@code neoforge:inserting} contents do. Only the hooks of the test read them.
     *
     * @param index the index of the argument
     */
    private record InsertingContents(int index) implements ComponentContents {

        private static final Type<InsertingContents> TYPE = new Type<>(Codec.INT.fieldOf("index").xmap(InsertingContents::new, InsertingContents::index),
            "atlantis_test:inserting");

        /**
         * @return the type of the contents
         */
        @Override
        public Type<?> type() {
            return TYPE;
        }
    }

    /**
     * Contents of a type that the hooks do not know.
     */
    private record OtherContents() implements ComponentContents {

        private static final Type<OtherContents> TYPE = new Type<>(MapCodec.unit(OtherContents::new), "atlantis_test:other");

        /**
         * @return the type of the contents
         */
        @Override
        public Type<?> type() {
            return TYPE;
        }
    }
}

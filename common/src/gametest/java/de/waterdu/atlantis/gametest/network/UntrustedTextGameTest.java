package de.waterdu.atlantis.gametest.network;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.network.internal.RecordCodec;
import de.waterdu.atlantis.util.text.Text;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.locale.Language;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * Tests the size of serverbound texts in {@link RecordCodec} with translations that a lang file gives as arrays. On
 * NeoForge, such a translation is a text, and a translatable text shows that text and not its string form. On Fabric,
 * there are no such texts, and the string form is the translation.
 */
public final class UntrustedTextGameTest {

    private static final String PERCENT_AFTER = "atlantis_test.percent_after";

    private static final String PERCENT_BEFORE = "atlantis_test.percent_before";

    private static final Map<String, String> ARRAYS = Map.of(
        PERCENT_AFTER, "[\"Speed +\",{\"index\":0},\"%\"]",
        PERCENT_BEFORE, "[\"100%\",{\"index\":0}]"
    );

    private static final Map<String, String> STRINGS = Map.of(
        PERCENT_AFTER, "Speed +%1$s%",
        PERCENT_BEFORE, "100%%1$s"
    );

    /**
     * Prevents instantiation.
     */
    private UntrustedTextGameTest() {}

    /**
     * Checks that a bomb in the argument of a translation whose lang entry is an array with a literal {@code %} is
     * refused, on NeoForge also when the string form hides the use of the argument. On NeoForge it also checks that
     * the loader shows the argument and that its hooks give the translation text and the inserted argument.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void bombsInTranslationTextsAreRefused(GameTestHelper helper) {
        var components = new HashMap<String, Component>();
        ARRAYS.forEach((key, json) -> ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json))
            .result()
            .ifPresent(component -> components.put(key, component))
        );
        var texts = components.size() == ARRAYS.size();
        var previous = Language.getInstance();
        Language.inject(language(previous, components));
        try {
            ModLoaderDelegate loader = Mods.modLoader();
            var translation = loader.componentTranslation(PERCENT_BEFORE);

            helper.assertTrue(components.isEmpty() || texts, "only some lang entries parse as texts: " + components.keySet());
            helper.assertTrue(texts == (AtlantisGameTest.Loader.running() == AtlantisGameTest.Loader.NEOFORGE), "lang entries that parse as texts: " + components.keySet());
            helper.assertTrue(texts == (translation != null), "the loader hook gives " + translation + " with texts " + texts);
            if (translation != null) {
                var inserted = loader.insertedArgument(translation.getSiblings().getFirst().getContents());

                helper.assertValueEqual(inserted, 0, "inserted argument");
                helper.assertValueEqual(Component.translatable(PERCENT_BEFORE, "ab").getString(), "100%ab", "shown translation");
                assertRefused(helper, PERCENT_BEFORE);
            }

            assertRefused(helper, PERCENT_AFTER);
            var decoded = decode(helper, Component.translatable(PERCENT_BEFORE, Component.literal("ab")));
            helper.assertValueEqual(decoded.get(), texts ? "100%ab" : "100%1$s", "decoded translation");
        } finally {
            Language.inject(previous);
        }

        helper.succeed();
    }

    /**
     * Checks that a serverbound bomb in the argument of a translatable text with the key is refused because it
     * expands past the text budget.
     *
     * @param helper the helper of the running test
     * @param key the translation key
     */
    private static void assertRefused(GameTestHelper helper, String key) {
        Component bomb = Component.literal("");
        for (var i = 0; i < 8; i++) {
            bomb = Component.translatableWithFallback("atlantis_test.bomb", "%1$s%1$s%1$s%1$s", bomb);
        }

        try {
            var decoded = decode(helper, Component.translatable(key, bomb));
            helper.fail("a bomb in " + key + " was accepted with " + decoded.get().length() + " characters");
        } catch (DecoderException e) {
            helper.assertTrue(String.valueOf(e.getMessage()).contains("expand"), "a bomb in " + key + " failed with " + e.getMessage());
        }
    }

    /**
     * Encodes a text and decodes it as a serverbound value.
     *
     * @param helper the helper of the running test
     * @param text the text
     * @return the decoded text
     */
    private static Text decode(GameTestHelper helper, Component text) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        ComponentSerialization.STREAM_CODEC.encode(buffer, text);
        return RecordCodec.of(Title.class).decode(buffer, PacketFlow.SERVERBOUND).text();
    }

    /**
     * Makes a language with the test translations over the base language. Its {@code getComponent} overrides the
     * method that NeoForge adds to {@link Language}, and is not called on Fabric.
     *
     * @param base the language for the other keys
     * @param components the translations that are texts
     * @return the language
     */
    private static Language language(Language base, Map<String, Component> components) {
        return new Language() {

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

            /**
             * Gives a test translation that is a text.
             *
             * @param key the translation key
             * @return the text, or {@code null} if the translation is not a test translation that is a text
             */
            public @Nullable Component getComponent(String key) {
                return components.get(key);
            }
        };
    }

    /**
     * Holds a text.
     *
     * @param text the text
     */
    public record Title(Text text) {}
}

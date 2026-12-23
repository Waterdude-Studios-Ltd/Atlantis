package de.waterdu.atlantis.file;

import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.internal.RecordCodec;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.text.Text;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the size of the texts of a client in the files of an addon, with the Gson that configs and data use.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class SavedTextTest {

    /**
     * The levels that a text of a client can nest.
     */
    private static final int MAX_TEXT_DEPTH = 100;

    /**
     * Checks that the deepest text with many styled parts at its bottom makes a file of a small multiple of its message, and
     * that the file gives the same text.
     */
    @Test
    void aDeepTextWithManyPartsStaysSmall() {
        var text = Component.empty();
        for (var i = 0; i < 5_000; i++) {
            text.append(Component.literal("a").withStyle(style -> style.withColor(0xFFAA00)));
        }

        for (var i = 1; i < MAX_TEXT_DEPTH; i++) {
            text = Component.literal("b").append(text);
        }

        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        RecordCodec.of(Saved.class).encode(buffer, new Saved(Text.Compiled.of(text)));
        var size = buffer.readableBytes();
        var saved = RecordCodec.of(Saved.class).decode(buffer, PacketFlow.SERVERBOUND);
        var gson = AtlantisConfig.of("saved_text").gson();

        var json = gson.toJson(saved);

        assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThan(3 * size);
        assertThat(gson.fromJson(json, Saved.class).text().compile()).isEqualTo(saved.text().compile());
    }

    /**
     * A message whose text an addon saves.
     *
     * @param text the text
     */
    record Saved(Text text) implements AddonMessage {}
}

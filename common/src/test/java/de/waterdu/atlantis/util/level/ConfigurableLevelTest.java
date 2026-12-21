package de.waterdu.atlantis.util.level;

import com.google.gson.GsonBuilder;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.ResourceLocationException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link ConfigurableLevel}.
 */
@MinecraftBootstrapped
class ConfigurableLevelTest {

    /**
     * Checks that an empty level ID is refused with a clear error, as an ID that is not valid is, also from a config.
     */
    @Test
    void anEmptyIdIsRefused() {
        var gson = new GsonBuilder().registerTypeAdapter(ConfigurableLevel.class, new ConfigurableLevel.TypeAdapter()).create();

        assertThatThrownBy(() -> ConfigurableLevel.of("")).isInstanceOf(ResourceLocationException.class).hasMessageContaining("empty");
        assertThatThrownBy(() -> ConfigurableLevel.of("Not Valid")).isInstanceOf(ResourceLocationException.class);
        assertThatThrownBy(() -> gson.fromJson("\"\"", ConfigurableLevel.class)).isInstanceOf(ResourceLocationException.class);
        assertThat(gson.toJson(gson.fromJson("\"overworld\"", ConfigurableLevel.class))).isEqualTo("\"minecraft:overworld\"");
    }

    /**
     * Checks that an empty string matches no level.
     */
    @Test
    void anEmptyStringMatchesNoLevel() {
        assertThat(ConfigurableLevel.of("overworld").matches("")).isFalse();
    }
}

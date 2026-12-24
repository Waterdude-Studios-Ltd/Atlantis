package de.waterdu.atlantis.mojang;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link MojangProfile} reads the responses of the Mojang API.
 */
class MojangProfileTest {

    private static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    /**
     * Checks that a session server response gives the UUID, the name and the signed skin.
     */
    @Test
    void aSessionResponseHasTheSignedSkin() {
        var json = JsonParser.parseString("""
                {"id":"069a79f444e94726a5befca90e38aaf5","name":"Notch","properties":[
                {"name":"other","value":"x"},
                {"name":"textures","value":"dmFsdWU=","signature":"c2lnbmF0dXJl"}]}""");

        var profile = MojangProfile.parse(json);

        assertThat(profile).isNotNull();
        assertThat(profile.uuid()).isEqualTo(MojangProfileTest.NOTCH);
        assertThat(profile.name()).isEqualTo("Notch");
        assertThat(profile.skin().skin()).isEqualTo("dmFsdWU=");
        assertThat(profile.skin().signature()).isEqualTo("c2lnbmF0dXJl");
    }

    /**
     * Checks that a profile lookup response, which has no properties, gives an empty skin.
     */
    @Test
    void aLookupResponseHasNoSkin() {
        var profile = MojangProfile.parse(JsonParser.parseString("{\"id\":\"069a79f444e94726a5befca90e38aaf5\",\"name\":\"Notch\"}"));

        assertThat(profile).isNotNull();
        assertThat(profile.uuid()).isEqualTo(MojangProfileTest.NOTCH);
        assertThat(profile.skin().hasSkin()).isFalse();
    }

    /**
     * Checks that a texture property without a signature gives a skin without a signature.
     */
    @Test
    void anUnsignedTextureHasNoSignature() {
        var profile = MojangProfile.parse(JsonParser.parseString("""
                {"id":"069a79f444e94726a5befca90e38aaf5","name":"Notch","properties":[{"name":"textures","value":"dmFsdWU="}]}"""));

        assertThat(profile).isNotNull();
        assertThat(profile.skin().hasSkin()).isTrue();
        assertThat(profile.skin().hasSignature()).isFalse();
    }

    /**
     * Checks that a body without an ID or a name gives no profile.
     */
    @Test
    void anIncompleteBodyHasNoProfile() {
        assertThat(MojangProfile.parse(null)).isNull();
        assertThat(MojangProfile.parse(JsonParser.parseString("[]"))).isNull();
        assertThat(MojangProfile.parse(JsonParser.parseString("{\"name\":\"Notch\"}"))).isNull();
        assertThat(MojangProfile.parse(JsonParser.parseString("{\"id\":\"069a79f444e94726a5befca90e38aaf5\"}"))).isNull();
    }

    /**
     * Checks that the game profile has the skin as its {@code textures} property.
     */
    @Test
    void theGameProfileHasTheSkin() {
        var withSkin = new MojangProfile(MojangProfileTest.NOTCH, "Notch", new Skin("dmFsdWU=", "c2lnbmF0dXJl")).toGameProfile();
        var withoutSkin = new MojangProfile(MojangProfileTest.NOTCH, "Notch", new Skin()).toGameProfile();

        assertThat(withSkin.getId()).isEqualTo(MojangProfileTest.NOTCH);
        assertThat(withSkin.getName()).isEqualTo("Notch");
        assertThat(withSkin.getProperties().get("textures")).singleElement().satisfies(property -> {
            assertThat(property.value()).isEqualTo("dmFsdWU=");
            assertThat(property.signature()).isEqualTo("c2lnbmF0dXJl");
        });
        assertThat(withoutSkin.getProperties().containsKey("textures")).isFalse();
    }
}
